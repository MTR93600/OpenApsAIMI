package app.aaps.plugins.source.libre3.emulator

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.interfaces.pump.ble.AdapterState
import app.aaps.core.interfaces.pump.ble.EmulatedBleCentral
import app.aaps.core.interfaces.pump.emulator.PumpEmulators
import app.aaps.core.interfaces.source.emulator.CgmEmulatorControl
import app.aaps.core.interfaces.source.emulator.EmulatedCgmAlarm
import app.aaps.core.interfaces.source.emulator.EmulatedCgmRequest
import app.aaps.core.interfaces.source.emulator.EmulatedCgmState
import app.aaps.core.interfaces.source.emulator.EmulatedReading
import app.aaps.plugins.source.libre3.nfc.Libre3NfcUids
import app.aaps.plugins.source.libre3.ports.Libre3EmulatorFile
import app.aaps.plugins.source.libre3.session.Libre3PairingBlockFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.Clock

/**
 * An emulated FreeStyle Libre 3 sensor (`_docs/CGM_DRIVER_ACCEPTANCE.md`, section E). It stands in for the NFC field
 * ([EmulatedLibre3Tag]), the Bluetooth of the phone ([central], with [EmulatedLibre3Peripheral]) and the first pairing
 * scheme ([firstPair], [pairingBlocks]). `Libre3Manager`, `Libre3SensorLink`, `Libre3BleSession`, the NFC session and the
 * parsers above them are the real driver. A test drives it with [control].
 *
 * What it copies of a real sensor, from the LibreCRKit sources the driver is ported from (pin `a86b92f`):
 * - the NFC frames: the patch info, the activation of a new sensor and the take-over of a running one. Each gives a new
 *   PIN;
 * - the order of the pairing commands and their answers, the 2 byte place marker on what the phone writes and the
 *   counting byte on what the sensor sends;
 * - the short reconnect with the stored pairing key: `0x11`, the challenge, Phase 5 with the PIN, Phase 6 with the keys
 *   of the session;
 * - the data plane: ordinary AES-CCM with the session keys, the packet number after the encrypted bytes, a glucose
 *   message in two pieces of 15 and 20 bytes, a health message in one piece;
 * - one reading each minute after a warm-up of 60 minutes, and only health messages in the warm-up. A minute without a
 *   link is missing: the driver does not read the history of the sensor;
 * - a sensor that ended early says so in its health message (state and code 6) and sends no reading any more.
 *
 * A sensor problem that passes ([EmulatedCgmAlarm.SENSOR_PROBLEM]) gives readings with no value and a health message
 * each minute with an error code that the driver does not know. UNVERIFIED (E2): which code a real Libre 3 sends then is
 * not known. The driver's rule for a code it does not know (an alert from the second message in a row) is what it tests.
 *
 * UNVERIFIED (E2): what a real sensor would send is not checked with this emulator.
 * - The first pairing uses a plain P-256 key exchange with made-up certificates ([EmulatedLibre3FirstPair]), and the
 *   pairing messages use ordinary AES. The real scheme cannot be answered from the side of the sensor.
 * - The packet kind in the nonce of the data plane, the times between messages, the health message each 5 minutes, and
 *   that a new scan by the same phone keeps the pairing key.
 *
 * The first sensor is a new one, as from the box: a scan starts it, and it warms up for 60 minutes. A test that needs one
 * that runs already asks for it with [CgmEmulatorControl.setAgeOfLastReading].
 *
 * The sensor clock is the phone clock (E3). Each change of a sensor is saved in [file], and a new emulator reads it (E4).
 * So the sensor stays over an app restart, as a real one does. It wears on meanwhile. It never reaches Abbott or a real
 * sensor (E5): its serial number, NFC id and Bluetooth address are made up. The address is a locally administered one,
 * which no real device has from the factory.
 *
 * @param file where the sensors are saved, null to save nothing.
 * @param scope where the emulated Bluetooth runs. A test gives one with virtual time.
 */
class Libre3Emulator(
    private val file: Libre3EmulatorFile?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val random: Random = Random.Default,
) {

    /** One emulated sensor. Times are phone ms, minutes are sensor minutes. */
    internal class Sensor(
        val number: Int,
        /** When it was started, 0 while it is new. */
        var activatedAtMs: Long = 0L,
        /** The PIN of the last NFC scan. */
        var pin: ByteArray = ByteArray(4),
        /** The receiver id of the phone that holds it, 0 for none. */
        var receiverId: Int = 0,
        /** The pairing key of the phone that holds it, null when that phone did not pair yet. */
        var pairingKey: ByteArray? = null,
        /** From this minute on it has ended: no reading, only health messages that say so. */
        var failedFrom: Int? = null,
        /** Minutes with no value: start to end (null while it lasts). */
        val problems: MutableList<Pair<Int, Int?>> = mutableListOf(),
        /** The minutes whose reading it sent to a paired phone. */
        val offered: MutableSet<Int> = mutableSetOf(),
        /** True after it forgot the phone: it refuses the short reconnect until the next NFC scan. */
        var waitsForScan: Boolean = false,
        /**
         * True after the NFC scan that ended [waitsForScan]. The next session counts as a pairing: for a Libre 3, pairing
         * again is that scan plus a short reconnect with the key the phone kept.
         */
        var pairsOnNextSession: Boolean = false,
    ) {

        val activated: Boolean get() = activatedAtMs > 0L
        val serial: String get() = "0EMU" + number.toString().padStart(5, '0')
        val tagId: ByteArray get() = byteArrayOf(0xE0.toByte(), 0x07, 0xA5.toByte(), 0x00, 0x00, 0x00, (number shr 8).toByte(), number.toByte())
        val address: String get() = "02:4C:33:00:" + hex2(number shr 8) + ":" + hex2(number)

        private fun hex2(value: Int) = (value and 0xFF).toString(16).uppercase().padStart(2, '0')
    }

    /** What the sensor sends for one minute. */
    internal sealed interface Send {

        /** Nothing: no value in the warm-up, or it has ended. */
        data object Nothing : Send

        /** The message is lost on the way. */
        data object Lost : Send

        /** The link breaks before the message. */
        data object Break : Send

        class Reading(val plaintext: ByteArray) : Send
    }

    private val lock = AapsLock()
    private var count = 1
    private var sensor: Sensor = Sensor(count)

    /** The sensors taken off the body. Their readings were given out too. */
    private val retired = mutableListOf<Sensor>()

    /** Glucose set by a test from a time on: time to mg/dL, or null for the emulator's own curve again. */
    private val glucose = mutableMapOf<Long, Int?>()
    private var outOfRange = false
    private var loseNextReading = false
    private var breakNextReading = false
    private var sendNow = false
    private var dropOnce = false
    private var links = 0
    private var pairings = 0

    /** The Bluetooth of the phone, with the sensor on the body near it and nothing else. */
    val central = EmulatedBleCentral(scope = scope)

    /** For the Libre 3 screens: the emulator has a Bluetooth switch of its own, for the tests. */
    val bluetoothOn: Boolean get() = central.adapterState.value == AdapterState.ON

    /** The first pairing with this emulator. */
    val firstPair = EmulatedLibre3FirstPair()

    /** The block maker of the pairing messages with this emulator. */
    val pairingBlocks: Libre3PairingBlockFactory = EmulatedLibre3FirstPair.PAIRING_BLOCKS

    /** True when this emulator was read from [file]: the driver may still know its sensors. */
    var restored: Boolean = false
        private set

    init {
        restore()
        putOnAir()
    }

    // ---- What a test or the screen does ----

    /** The sensor on the body, in the NFC field of the phone. */
    fun tag(): EmulatedLibre3Tag = EmulatedLibre3Tag(this, lock.withLock { sensor.tagId })

    /** The serial number of the sensor on the body. */
    val serial: String get() = lock.withLock { sensor.serial }

    /** The minute of the sensor on the body now: its newest reading. */
    fun sensorMinute(): Int = lock.withLock { minuteOf(sensor) }

    /** The time of [minute] of the sensor on the body. */
    fun timeOfMinute(minute: Int): Long = lock.withLock { timeOf(sensor, minute) }

    /** The user takes the sensor off and puts a new one on, as from the box: a scan starts it. */
    fun newSensor(): Unit = lock.withLock {
        // One that was never started gave nothing out.
        if (sensor.activated) retired += sensor
        sensor = Sensor(++count)
        save()
        putOnAir()
    }

    val control: CgmEmulatorControl = object : CgmEmulatorControl {

        override fun readNow(): Boolean = lock.withLock { sendNow = true; true }

        override fun setAgeOfLastReading(ageMs: Long): Boolean = lock.withLock {
            // Only for a sensor no phone has started: a started one keeps its times. It then has run for 3 days, in
            // another app, and a scan takes it over.
            if (sensor.activated) return false
            val age = ageMs.coerceIn(0L, MINUTE_MS - 1000L)
            sensor.activatedAtMs = (clock() - age) / 1000 * 1000 - RUNNING_MINUTES * MINUTE_MS
            save()
            true
        }

        override fun setGlucose(mgdl: Int?): Boolean = lock.withLock { glucose[clock()] = mgdl; save(); true }

        override fun setOutOfRange(outOfRange: Boolean): Boolean = lock.withLock { this@Libre3Emulator.outOfRange = outOfRange; true }

        override fun setBluetoothOn(on: Boolean): Boolean {
            central.setAdapterState(if (on) AdapterState.ON else AdapterState.OFF)
            return true
        }

        // A Libre 3 sends each minute's reading by itself, and the driver asks for no history.
        override fun loseAnswer(request: EmulatedCgmRequest): Boolean = lock.withLock {
            if (request != EmulatedCgmRequest.READING) return false
            loseNextReading = true
            true
        }

        override fun breakLinkAt(request: EmulatedCgmRequest): Boolean = lock.withLock {
            if (request != EmulatedCgmRequest.READING) return false
            breakNextReading = true
            true
        }

        // The sensor drops the link and refuses the short reconnect until the next NFC scan. It keeps the pairing key:
        // a running Libre 3 that lost the phone reconnects after a new scan, with the key the phone kept (seen on a real
        // sensor with the Android driver). So the scan is what brings the link back.
        override fun forgetPhone(): Boolean = lock.withLock {
            sensor.waitsForScan = true
            dropOnce = true
            save()
            true
        }

        // A Libre 3 is calibrated in the factory and takes no calibration.
        override fun refuseCalibrations(refuse: Boolean): Boolean = false

        override fun raise(alarm: EmulatedCgmAlarm): Boolean = lock.withLock {
            val next = minuteOf(sensor) + 1
            when (alarm) {
                EmulatedCgmAlarm.SENSOR_PROBLEM -> sensor.problems += next to null
                EmulatedCgmAlarm.SENSOR_FAILED  -> sensor.failedFrom = next
            }
            save()
            true
        }

        override fun drop(alarm: EmulatedCgmAlarm): Boolean = lock.withLock {
            if (alarm == EmulatedCgmAlarm.SENSOR_FAILED) return false
            val open = sensor.problems.indexOfLast { it.second == null }
            if (open < 0) return false
            sensor.problems[open] = sensor.problems[open].first to minuteOf(sensor) + 1
            save()
            true
        }

        override fun state(): EmulatedCgmState = lock.withLock {
            EmulatedCgmState(
                readings = (retired + sensor).flatMap { givenOut(it) }.sortedBy { it.atMs },
                insertedAtMs = if (sensor.receiverId != 0) sensor.activatedAtMs else 0L,
                calibrations = emptyList(),
                links = links,
                pairings = pairings
            )
        }

        override fun saveState(): Boolean = lock.withLock { save() }
    }

    // ---- What the emulated parts ask ----

    internal fun sensorForTag(id: ByteArray): Sensor? = lock.withLock { sensor.takeIf { it.tagId.contentEquals(id) } }

    internal fun reachable(s: Sensor): Boolean = lock.withLock { !outOfRange && s === sensor && s.activated && minuteOf(s) < WEAR_MINUTES }

    internal fun minuteOf(s: Sensor): Int = ((clock() - s.activatedAtMs) / MINUTE_MS).toInt()

    internal fun timeOf(s: Sensor, minute: Int): Long = s.activatedAtMs + minute * MINUTE_MS

    internal fun randomBytes(size: Int): ByteArray = lock.withLock { random.nextBytes(size) }

    /** The pairing key for a short reconnect, or null when the sensor has none or waits for a new NFC scan. */
    internal fun pairingKeyOf(s: Sensor): ByteArray? = lock.withLock { if (s.waitsForScan) null else s.pairingKey?.copyOf() }

    internal fun pinOf(s: Sensor): ByteArray = lock.withLock { s.pin.copyOf() }

    /**
     * A session is up: a first pairing leaves its key with the sensor, for the short reconnect. The first session after
     * the scan that ended a forgotten phone also counts as a pairing.
     */
    internal fun sessionUp(s: Sensor, firstPairKey: ByteArray?) = lock.withLock {
        links++
        if (firstPairKey != null) {
            s.pairingKey = firstPairKey.copyOf()
            pairings++
            s.pairsOnNextSession = false
            save()
        } else if (s.pairsOnNextSession) {
            pairings++
            s.pairsOnNextSession = false
            save()
        }
    }

    /** True once after [CgmEmulatorControl.forgetPhone]: the link that is up is lost. */
    internal fun linkDropped(): Boolean = lock.withLock { dropOnce.also { dropOnce = false } }

    /** True once after [CgmEmulatorControl.readNow]: the minute is sent again. */
    internal fun takeSendNow(): Boolean = lock.withLock { sendNow.also { sendNow = false } }

    /** What [s] sends for [minute]. A reading it sends is given out. */
    internal fun readingFor(s: Sensor, minute: Int): Send = lock.withLock {
        if (minute < WARMUP_MINUTES || minute >= WEAR_MINUTES || s.failedFrom?.let { minute >= it } == true) return Send.Nothing
        if (breakNextReading) {
            breakNextReading = false
            return Send.Break
        }
        if (loseNextReading) {
            loseNextReading = false
            return Send.Lost
        }
        val value = valueAt(s, minute)
        if (value != null) s.offered += minute
        Send.Reading(EmulatedLibre3Format.glucose(minute, value ?: 0, good = value != null))
    }

    /** The health message of [s] at [minute]. */
    internal fun statusFor(s: Sensor, minute: Int): ByteArray = lock.withLock {
        EmulatedLibre3Format.patchStatus(minute, ended = ended(s, minute), problem = inProblem(s, minute))
    }

    /** True when [s] has ended or has a problem: it says so each minute, and the minute after a problem that it is over. */
    internal fun saysEachMinute(s: Sensor, minute: Int): Boolean = lock.withLock {
        ended(s, minute) || inProblem(s, minute) || s.problems.any { (_, to) -> to == minute }
    }

    private fun ended(s: Sensor, minute: Int): Boolean = s.failedFrom?.let { minute >= it } == true

    private fun inProblem(s: Sensor, minute: Int): Boolean = s.problems.any { (from, to) -> minute >= from && (to == null || minute < to) }

    /** The answer to `A1`: the 29 bytes of the patch info, in the layout of the captured frames. */
    internal fun patchInfo(s: Sensor): ByteArray = lock.withLock {
        byteArrayOf(0x00, 0xA5.toByte(), 0x00, 0x01, 0x00, 0x02, 0x00) +
            le16(GENERATION) + le16(WEAR_MINUTES) +
            byteArrayOf(0x01, 0x00, 0x00, 0x02) + // firmware 2.0.0.1
            byteArrayOf(PRODUCT, (WARMUP_MINUTES / 5).toByte(), if (s.activated) STATE_RUNNING else Libre3NfcUids.STATE_FRESH) +
            s.serial.encodeToByteArray() + byteArrayOf(0x00, 0x00)
    }

    /**
     * The answer to `A0` or `A8`: the sensor starts or changes its phone. A new PIN each time, and the pairing key of
     * another phone before is gone. The frame is `02 <command> 7A`, the time and the receiver id (both little endian),
     * the CRC.
     */
    internal fun activate(s: Sensor, frame: ByteArray): ByteArray = lock.withLock {
        val command = frame[1]
        if (frame.size != ACTIVATION_FRAME_SIZE) return REFUSED
        // A new sensor must be started, a running one taken over. The other way round the sensor refuses.
        if ((command == Libre3NfcUids.CMD_ACTIVATE) == s.activated) return REFUSED
        val timeSeconds = le32(frame, 3)
        if (command == Libre3NfcUids.CMD_ACTIVATE) s.activatedAtMs = timeSeconds * 1000L
        val receiverId = le32(frame, 7).toInt()
        // UNVERIFIED (E2): the sensor binds itself to the receiver. Another phone that takes it over cannot use the key of
        // the phone before. A new scan by the same phone keeps the key, as the driver expects (`Libre3SensorStore` keeps it
        // for the same serial): the short reconnect then goes on with the new PIN.
        if (receiverId != s.receiverId) s.pairingKey = null
        s.receiverId = receiverId
        if (s.waitsForScan) s.pairsOnNextSession = true
        s.waitsForScan = false
        s.pin = random.nextBytes(4)
        save()
        // A new sensor answers with no time; a running one with the time it was started.
        val reported = if (command == Libre3NfcUids.CMD_ACTIVATE) 0L else s.activatedAtMs / 1000L
        byteArrayOf(0x00, 0xA5.toByte(), 0x00) + addressLittleEndian(s.address) + s.pin + le32(reported) + byteArrayOf(0x00, 0x00)
    }

    // ---- Inside ----

    /** Only the sensor on the body can be reached over Bluetooth. */
    private fun putOnAir() {
        central.devices.map { it.device }.forEach(central::remove)
        central.add(EmulatedLibre3Peripheral(this, sensor, scope))
    }

    /** The value of [minute] of [s], or null when it has none. */
    private fun valueAt(s: Sensor, minute: Int): Int? {
        if (inProblem(s, minute)) return null
        val at = timeOf(s, minute)
        return glucose.keys.filter { it <= at }.maxOrNull()?.let { glucose[it] } ?: curve(at)
    }

    /** Every good reading the sensor sent to a paired phone. */
    private fun givenOut(s: Sensor): List<EmulatedReading> =
        s.offered.mapNotNull { m -> valueAt(s, m)?.let { EmulatedReading(timeOf(s, m), it) } }

    /** A slow wave between 90 and 170 mg/dL, the same for the same time. */
    private fun curve(atMs: Long): Int = (CURVE_MID + CURVE_SWING * sin(2 * PI * atMs / CURVE_PERIOD_MS)).roundToInt()

    /** False when it cannot be written. */
    private fun save(): Boolean {
        val file = file ?: return false
        val json = buildJsonObject {
            put("count", count)
            put("sensors", buildJsonArray { (retired + sensor).forEach { add(write(it)) } })
            put("glucose", buildJsonArray {
                glucose.entries.sortedBy { it.key }.forEach { (at, mgdl) -> add(buildJsonObject { put("at", at); put("mgdl", mgdl) }) }
            })
        }
        return runCatching { file.write(json.toString()) }.isSuccess
    }

    private fun write(s: Sensor): JsonObject = buildJsonObject {
        put("number", s.number)
        put("activatedAt", s.activatedAtMs)
        put("pin", s.pin.toHexString())
        put("receiverId", s.receiverId)
        put("pairingKey", s.pairingKey?.toHexString())
        put("failedFrom", s.failedFrom)
        put("problems", buildJsonArray { s.problems.forEach { (from, to) -> add(buildJsonObject { put("from", from); put("to", to) }) } })
        put("offered", JsonArray(s.offered.sorted().map { JsonPrimitive(it) }))
        put("waitsForScan", s.waitsForScan)
        put("pairsOnNextSession", s.pairsOnNextSession)
    }

    private fun read(o: JsonObject): Sensor = Sensor(
        number = o.getValue("number").jsonPrimitive.int,
        activatedAtMs = o.getValue("activatedAt").jsonPrimitive.long,
        pin = o.getValue("pin").jsonPrimitive.content.hexToByteArray(),
        receiverId = o.getValue("receiverId").jsonPrimitive.int,
        pairingKey = o["pairingKey"]?.takeIf { it != JsonNull }?.jsonPrimitive?.content?.hexToByteArray(),
        failedFrom = o["failedFrom"]?.jsonPrimitive?.intOrNull,
        problems = o.getValue("problems").jsonArray.map {
            val p = it.jsonObject
            p.getValue("from").jsonPrimitive.int to p["to"]?.jsonPrimitive?.intOrNull
        }.toMutableList(),
        offered = o.getValue("offered").jsonArray.map { it.jsonPrimitive.int }.toMutableSet(),
        waitsForScan = o["waitsForScan"]?.jsonPrimitive?.booleanOrNull ?: false,
        pairsOnNextSession = o["pairsOnNextSession"]?.jsonPrimitive?.booleanOrNull ?: false,
    )

    /**
     * Reads the saved sensors. The file stays, so each app start finds them. A file that cannot be read counts as none.
     * The links and pairings of before are not counted again: a restart test checks that nothing new is paired.
     */
    private fun restore() {
        val _ = runCatching {
            val o = Json.parseToJsonElement(file?.read() ?: return).jsonObject
            val sensors = o.getValue("sensors").jsonArray.map { read(it.jsonObject) }
            val values = o.getValue("glucose").jsonArray.associate {
                val g = it.jsonObject
                g.getValue("at").jsonPrimitive.long to g["mgdl"]?.jsonPrimitive?.intOrNull
            }
            // Only now, so a damaged file changes nothing.
            count = o.getValue("count").jsonPrimitive.int
            sensor = sensors.last()
            retired += sensors.dropLast(1)
            glucose += values
            restored = true
        }
    }

    private fun addressLittleEndian(address: String): ByteArray =
        address.split(":").map { it.toInt(16).toByte() }.reversed().toByteArray()

    private fun le16(value: Int): ByteArray = byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())

    private fun le32(value: Long): ByteArray = ByteArray(4) { ((value shr (8 * it)) and 0xFF).toByte() }

    private fun le32(data: ByteArray, offset: Int): Long = (0 until 4).fold(0L) { acc, i -> acc or ((data[offset + i].toLong() and 0xFF) shl (8 * i)) }

    companion object {

        val KEY = PumpEmulators.Key<Libre3Emulator>("libre3")

        const val MINUTE_MS = 60_000L
        const val WARMUP_MINUTES = 60

        /** 14 days. */
        const val WEAR_MINUTES = 20_160

        /** How long the sensor of a test has run, see [CgmEmulatorControl.setAgeOfLastReading]. */
        const val RUNNING_MINUTES = 3 * 24 * 60L

        internal const val GENERATION = 1
        internal const val PRODUCT: Byte = 0x04

        /** The NFC state of a sensor that runs. */
        internal const val STATE_RUNNING: Byte = 0x04
        internal const val ACTIVATION_FRAME_SIZE = 13

        /** The error flag and a code: the sensor refuses the command. */
        private val REFUSED get() = byteArrayOf(0x01, 0x0F)

        private const val CURVE_MID = 130
        private const val CURVE_SWING = 40
        private const val CURVE_PERIOD_MS = 4L * 3_600_000L
    }
}
