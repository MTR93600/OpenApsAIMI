package app.aaps.plugins.source.libre3.emulator

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.interfaces.pump.ble.EmulatedBleCentral
import app.aaps.plugins.source.libre3.nfc.Libre3NfcUids
import app.aaps.plugins.source.libre3.session.Libre3PairingBlockFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.Clock

/**
 * An emulated FreeStyle Libre 3 sensor (`_docs/CGM_DRIVER_ACCEPTANCE.md`, section E). It stands in for the NFC field
 * ([EmulatedLibre3Tag]), the Bluetooth of the phone ([central], with [EmulatedLibre3Peripheral]) and the first pairing
 * scheme ([firstPair], [pairingBlocks]). `Libre3Manager`, `Libre3SensorLink`, `Libre3BleSession`, the NFC session and the
 * parsers above them are the real driver.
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
 * - one reading each minute after a warm-up of 60 minutes, and only health messages in the warm-up.
 *
 * UNVERIFIED (E2): what a real sensor would send is not checked with this emulator.
 * - The first pairing uses a plain P-256 key exchange with made-up certificates ([EmulatedLibre3FirstPair]), and the
 *   pairing messages use ordinary AES. The real scheme cannot be answered from the side of the sensor.
 * - The packet kind in the nonce of the data plane, the times between messages and the health message each 5 minutes.
 *
 * The sensor clock is the phone clock (E3). It never reaches Abbott or a real sensor (E5): its serial number, NFC id
 * and Bluetooth address are made up. The address is a locally administered one, which no real device has from the
 * factory.
 *
 * @param scope where the emulated Bluetooth runs. A test gives one with virtual time.
 */
class Libre3Emulator(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val random: Random = Random.Default,
) {

    /** One emulated sensor. Times are phone ms. */
    internal class Sensor(
        val serial: String,
        val tagId: ByteArray,
        val address: String,
        /** When it was started, 0 while it is new. */
        var activatedAtMs: Long = 0L,
        /** The PIN of the last NFC scan. */
        var pin: ByteArray = ByteArray(4),
        /** The receiver id of the phone that holds it. */
        var receiverId: Int = 0,
        /** The pairing key of the phone that holds it, null when that phone did not pair yet. */
        var pairingKey: ByteArray? = null,
    ) {

        val activated: Boolean get() = activatedAtMs > 0L
    }

    private val lock = AapsLock()
    private var count = 0
    private var sensor: Sensor = newSensorNumber(++count)

    /** Glucose set by a test, or null for the emulator's own curve. */
    private var glucose: Int? = null
    private var outOfRange = false

    /** The Bluetooth of the phone, with the sensor on the body near it and nothing else. */
    val central = EmulatedBleCentral(scope = scope)

    /** The first pairing with this emulator. */
    val firstPair = EmulatedLibre3FirstPair()

    /** The block maker of the pairing messages with this emulator. */
    val pairingBlocks: Libre3PairingBlockFactory = EmulatedLibre3FirstPair.PAIRING_BLOCKS

    init {
        putOnAir(sensor)
    }

    // ---- What a test or the screen does ----

    /** The sensor on the body, in the NFC field of the phone. */
    fun tag(): EmulatedLibre3Tag = EmulatedLibre3Tag(this, lock.withLock { sensor.tagId.copyOf() })

    /** The serial number of the sensor on the body. */
    val serial: String get() = lock.withLock { sensor.serial }

    /** Takes the sensor off and puts a new one on, as from the box: a scan starts it. */
    fun newSensor() {
        val old = lock.withLock { sensor }
        central.remove(deviceOf(old))
        val next = lock.withLock { newSensorNumber(++count).also { sensor = it } }
        putOnAir(next)
    }

    /** From now on the sensor measures [mgdl], or the emulator's own curve again when null. */
    fun setGlucose(mgdl: Int?) = lock.withLock { glucose = mgdl }

    /** The sensor goes out of range of the phone, or comes back. A link that is up is lost. */
    fun setOutOfRange(value: Boolean) = lock.withLock { outOfRange = value }

    // ---- What the emulated parts ask ----

    internal fun now(): Long = clock()

    internal fun sensorForTag(id: ByteArray): Sensor? = lock.withLock { sensor.takeIf { it.tagId.contentEquals(id) } }

    internal fun sensorForAddress(address: String): Sensor? = lock.withLock { sensor.takeIf { it.address == address } }

    internal fun reachable(s: Sensor): Boolean = lock.withLock { !outOfRange && s === sensor && s.activated && minuteOf(s) < WEAR_MINUTES }

    internal fun minuteOf(s: Sensor): Int = ((clock() - s.activatedAtMs) / MINUTE_MS).toInt()

    internal fun randomBytes(size: Int): ByteArray = random.nextBytes(size)

    /** The pairing key of the sensor, as the last scan left it. */
    internal fun pairingKeyOf(s: Sensor): ByteArray? = lock.withLock { s.pairingKey?.copyOf() }

    internal fun pinOf(s: Sensor): ByteArray = lock.withLock { s.pin.copyOf() }

    /** A phone finished a first pairing: the sensor keeps its key for the short reconnect. */
    internal fun paired(s: Sensor, key: ByteArray) = lock.withLock { s.pairingKey = key.copyOf() }

    /** The glucose the sensor measures at [atMs]. */
    internal fun glucoseAt(atMs: Long): Int = lock.withLock {
        glucose ?: (CURVE_MID + CURVE_SWING * sin(2 * PI * atMs / CURVE_PERIOD_MS)).roundToInt()
    }

    /** The answer to `A1`: the 29 bytes of the patch info, in the layout of the captured frames. */
    internal fun patchInfo(s: Sensor): ByteArray = lock.withLock {
        val serial = s.serial.encodeToByteArray()
        byteArrayOf(0x00, 0xA5.toByte(), 0x00, 0x01, 0x00, 0x02, 0x00) +
            le16(GENERATION) + le16(WEAR_MINUTES) +
            byteArrayOf(0x01, 0x00, 0x00, 0x02) + // firmware 2.0.0.1
            byteArrayOf(PRODUCT, (WARMUP_MINUTES / 5).toByte(), if (s.activated) STATE_RUNNING else Libre3NfcUids.STATE_FRESH) +
            serial + byteArrayOf(0x00, 0x00)
    }

    /**
     * The answer to `A0` or `A8`: the sensor starts or changes its phone. A new PIN each time, and the pairing key of
     * another phone before is gone. The frame is `02 <command> 7A`, the time and the receiver id (both little endian), the CRC.
     */
    internal fun activate(s: Sensor, frame: ByteArray): ByteArray = lock.withLock {
        val command = frame[1]
        if (frame.size != ACTIVATION_FRAME_SIZE) return byteArrayOf(0x01, 0x0F)
        // A new sensor must be started, a running one taken over. The other way round the sensor refuses.
        if ((command == Libre3NfcUids.CMD_ACTIVATE) == s.activated) return byteArrayOf(0x01, 0x0F)
        val timeSeconds = le32(frame, 3)
        if (command == Libre3NfcUids.CMD_ACTIVATE) s.activatedAtMs = timeSeconds * 1000L
        val receiverId = le32(frame, 7).toInt()
        // UNVERIFIED (E2): the sensor binds itself to the receiver. Another phone that takes it over cannot use the key of
        // the phone before. A new scan by the same phone keeps the key, as the driver expects (`Libre3SensorStore` keeps it
        // for the same serial): the short reconnect then goes on with the new PIN.
        if (receiverId != s.receiverId) s.pairingKey = null
        s.receiverId = receiverId
        s.pin = random.nextBytes(4)
        // A new sensor answers with no time; a running one with the time it was started.
        val reported = if (command == Libre3NfcUids.CMD_ACTIVATE) 0L else s.activatedAtMs / 1000L
        byteArrayOf(0x00, 0xA5.toByte(), 0x00) + addressLittleEndian(s.address) + s.pin + le32(reported) + byteArrayOf(0x00, 0x00)
    }

    // ---- Inside ----

    private fun newSensorNumber(number: Int): Sensor = Sensor(
        serial = "0EMU" + number.toString().padStart(5, '0'),
        tagId = byteArrayOf(0xE0.toByte(), 0x07, 0xA5.toByte(), 0x00, 0x00, 0x00, 0x00, number.toByte()),
        address = "02:4C:33:00:00:" + (number and 0xFF).toString(16).uppercase().padStart(2, '0'),
    )

    private fun putOnAir(s: Sensor) = central.add(EmulatedLibre3Peripheral(this, s, scope))

    private fun deviceOf(s: Sensor) = central.devices.first { it.device.value == s.address }.device

    private fun addressLittleEndian(address: String): ByteArray =
        address.split(":").map { it.toInt(16).toByte() }.reversed().toByteArray()

    private fun le16(value: Int): ByteArray = byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())

    private fun le32(value: Long): ByteArray = ByteArray(4) { ((value shr (8 * it)) and 0xFF).toByte() }

    private fun le32(data: ByteArray, offset: Int): Long = (0 until 4).fold(0L) { acc, i -> acc or ((data[offset + i].toLong() and 0xFF) shl (8 * i)) }

    internal companion object {

        const val MINUTE_MS = 60_000L
        const val WARMUP_MINUTES = 60

        /** 14 days. */
        const val WEAR_MINUTES = 20_160
        const val GENERATION = 1
        const val PRODUCT: Byte = 0x04

        /** The NFC state of a sensor that runs. */
        const val STATE_RUNNING: Byte = 0x04
        const val ACTIVATION_FRAME_SIZE = 13

        const val CURVE_MID = 130
        const val CURVE_SWING = 40
        const val CURVE_PERIOD_MS = 4L * 3_600_000L
    }
}
