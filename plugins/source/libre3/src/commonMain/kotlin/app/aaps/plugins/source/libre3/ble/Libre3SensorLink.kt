package app.aaps.plugins.source.libre3.ble

import app.aaps.core.interfaces.pump.ble.AdapterState
import app.aaps.core.interfaces.pump.ble.BleCentral
import app.aaps.core.interfaces.pump.ble.BleException
import app.aaps.core.interfaces.pump.ble.BleLink
import app.aaps.core.interfaces.pump.ble.BleResult
import app.aaps.core.interfaces.pump.ble.BleUuid
import app.aaps.core.interfaces.pump.ble.ConnectOptions
import app.aaps.core.interfaces.pump.ble.DeviceId
import app.aaps.core.interfaces.pump.ble.ScanFilter
import app.aaps.plugins.source.libre3.Libre3Log
import app.aaps.plugins.source.libre3.Libre3LogMarkers.BG
import app.aaps.plugins.source.libre3.Libre3LogMarkers.RECONNECT
import app.aaps.plugins.source.libre3.Libre3LogMarkers.SCAN
import app.aaps.plugins.source.libre3.Libre3LogMarkers.SESSION
import app.aaps.plugins.source.libre3.Libre3LogMask
import app.aaps.plugins.source.libre3.crypto.Libre3DecryptedPacket
import app.aaps.plugins.source.libre3.crypto.Libre3RandomSource
import app.aaps.plugins.source.libre3.gatt.Libre3AdvertisementMatch
import app.aaps.plugins.source.libre3.gatt.Libre3BleLinkIo
import app.aaps.plugins.source.libre3.gatt.Libre3BluetoothUuids
import app.aaps.plugins.source.libre3.gatt.Libre3LinkIo
import app.aaps.plugins.source.libre3.identity.Libre3SessionStore
import app.aaps.plugins.source.libre3.parse.Libre3DataFrame
import app.aaps.plugins.source.libre3.parse.Libre3GlucoseParser
import app.aaps.plugins.source.libre3.parse.Libre3GlucoseReading
import app.aaps.plugins.source.libre3.parse.Libre3ParseException
import app.aaps.plugins.source.libre3.parse.Libre3PatchStatus
import app.aaps.plugins.source.libre3.parse.Libre3PatchStatusParser
import app.aaps.plugins.source.libre3.ports.Libre3Link
import app.aaps.plugins.source.libre3.reconnect.Libre3ReconnectPolicy
import app.aaps.plugins.source.libre3.reconnect.Libre3RecoveryAction
import app.aaps.plugins.source.libre3.reconnect.Libre3ScanBudget
import app.aaps.plugins.source.libre3.reconnect.Libre3StaleLink
import app.aaps.plugins.source.libre3.session.Libre3BleSession
import app.aaps.plugins.source.libre3.session.Libre3DisconnectPolicy
import app.aaps.plugins.source.libre3.session.Libre3FirstPairCrypto
import app.aaps.plugins.source.libre3.session.Libre3PairingBlockFactory
import app.aaps.plugins.source.libre3.session.Libre3RealFirstPairCrypto
import app.aaps.plugins.source.libre3.session.Libre3StartRefusal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Where the link is, for the status screen and the log. */
enum class Libre3LinkState { IDLE, WAITING, CONNECTING, STREAMING }

/**
 * What the link gives to the driver. Called on the link's coroutine, so it must not block.
 */
interface Libre3LinkListener {

    /** A glucose message that was decrypted and parsed. Whether it is a reading the loop may use is not decided here. */
    fun onGlucose(reading: Libre3GlucoseReading)

    /** A sensor health message that was decrypted and parsed. */
    fun onPatchStatus(status: Libre3PatchStatus)

    /**
     * The link stopped for good: the sensor refused it, or nothing may be tried. It starts again only after a new NFC
     * scan, with a new [Libre3SensorLink.connect].
     */
    fun onStopped(reason: String)
}

/**
 * The waits of a link, on a clock that also runs while the phone sleeps. The `delay` of a coroutine stands still in deep
 * sleep, so a link that died at night would not be made again until the phone woke up for another reason.
 */
fun interface Libre3LinkTimer {

    /** Returns after [ms]. */
    suspend fun await(ms: Long)
}

/**
 * The highest sensor age seen so far. A health message can repeat an older event-log counter. That must not replace the
 * sensor's current age, or the warm-up window would start over.
 */
internal fun newerSensorAge(seen: Int?, incoming: Int): Int =
    if (seen == null || incoming > seen) incoming else seen

/**
 * The Bluetooth link to one Libre 3 / 3 Plus sensor, over the [BleCentral] that all drivers share.
 *
 * [connect] starts a loop: find the sensor, connect, run the session (`Libre3BleSession`), read what the sensor sends,
 * and connect again after a lost link. Only a refusal by the sensor ends the loop; then [Libre3LinkListener.onStopped]
 * asks for a new NFC scan. The pairing data (address, PIN, key) comes from [store], which the NFC scan filled.
 *
 * Everything runs on one coroutine at a time. [connect] and [close] are called one at a time, by the driver. No command
 * is ever written to the sensor to end a link: see [Libre3DisconnectPolicy].
 *
 * @param store the pairing data of the sensor
 * @param pairingBlocks the block maker of the pairing messages
 */
class Libre3SensorLink(
    private val central: BleCentral,
    private val store: Libre3SessionStore,
    private val pairingBlocks: Libre3PairingBlockFactory,
    private val listener: Libre3LinkListener,
    private val timer: Libre3LinkTimer = Libre3LinkTimer { delay(it) },
    private val random: Libre3RandomSource = Libre3RandomSource.secure(),
    /** The crypto of a first pairing: the real scheme, or the one of the emulated sensor. */
    private val firstPair: Libre3FirstPairCrypto = Libre3RealFirstPairCrypto(),
    private val firstPairAvailable: () -> Boolean = { firstPair.isAvailable },
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val timeSource: TimeSource = TimeSource.Monotonic,
    dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
) : Libre3Link {

    private val _state = MutableStateFlow(Libre3LinkState.IDLE)
    override val state: StateFlow<Libre3LinkState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var loop: Job? = null

    /** Set by [close] at once. A closed link does not call the listener any more. */
    @Volatile private var closed = false

    /** Starts the loop for the sensor in [store]. A loop that runs already is ended first. */
    override fun connect() {
        if (closed) return
        val before = loop
        before?.cancel()
        loop = scope.launch {
            before?.join()
            keepLink()
        }
    }

    /** Ends the loop and the link. Link level only: nothing is written to the sensor. */
    override suspend fun close() {
        closed = true
        scope.cancel()
        // Also when the caller is cancelled meanwhile: a new link to the sensor must find this one closed.
        withContext(NonCancellable) { loop?.join() }
    }

    /** How an attempt ended. */
    private sealed interface Outcome {

        /** The session was up, and the link ended later. */
        data object LinkEnded : Outcome

        /** Nothing may be tried, or the sensor refused this phone too often. */
        data class Stop(val reason: String) : Outcome

        data class Failed(val reason: String, val handshakeReached: Boolean) : Outcome
    }

    private suspend fun keepLink() {
        var failedAttempts = 0
        try {
            while (true) {
                if (!bluetoothOn()) continue
                when (val outcome = oneAttempt()) {
                    Outcome.LinkEnded -> {
                        // The sensor is still on the arm and its key is still good, so try again, with a short wait.
                        failedAttempts = 1
                        Libre3Log.w("$RECONNECT: link lost, connect again")
                    }

                    is Outcome.Stop    -> {
                        Libre3Log.w("$SESSION: stopped, ${outcome.reason}")
                        if (!closed) listener.onStopped(outcome.reason)
                        return
                    }

                    is Outcome.Failed  -> {
                        failedAttempts++
                        val action = Libre3ReconnectPolicy.actionAfterFailure(failedAttempts, outcome.handshakeReached)
                        Libre3Log.w("$RECONNECT: attempt $failedAttempts failed, handshakeReached=${outcome.handshakeReached}, next $action, ${outcome.reason}")
                        if (action == Libre3RecoveryAction.ASK_FOR_NFC_SCAN) {
                            if (!closed) listener.onStopped(outcome.reason)
                            return
                        }
                    }
                }
                _state.value = Libre3LinkState.WAITING
                val wait = Libre3ReconnectPolicy.nextDelayMs(failedAttempts)
                Libre3Log.i("$RECONNECT: next try in ${wait}ms")
                timer.await(wait)
            }
        } finally {
            _state.value = Libre3LinkState.IDLE
        }
    }

    /** True when Bluetooth is on. Else waits until it is on, at most [BLUETOOTH_CHECK_MS], and gives false. */
    private suspend fun bluetoothOn(): Boolean {
        val bluetooth = central.adapterState.value
        if (bluetooth == AdapterState.ON) return true
        _state.value = Libre3LinkState.WAITING
        Libre3Log.w("$RECONNECT: Bluetooth is $bluetooth, wait until it is on")
        // A permission that is given again is not reported, so look again after some time.
        withTimeoutOrNull(BLUETOOTH_CHECK_MS.milliseconds) { central.adapterState.first { it == AdapterState.ON } }
        return false
    }

    /** One session: connect, pair, read until the link ends. The link is closed at the end, whatever happened. */
    private suspend fun oneAttempt(): Outcome = coroutineScope {
        var link: BleLink? = null
        var io: Libre3LinkIo? = null
        val session = Libre3BleSession(store, pairingBlocks, random, firstPair = firstPair)
        try {
            _state.value = Libre3LinkState.CONNECTING
            val result = session.open(firstPairAvailable()) { address ->
                findAndConnect(address)?.let { up ->
                    link = up
                    Libre3BleLinkIo(up, this).also { io = it }
                }
            }
            when (result) {
                is Libre3BleSession.Result.Refused -> Outcome.Stop(refusalMessage(result.refusal))
                is Libre3BleSession.Result.Failed  -> Outcome.Failed(result.reason, result.handshakeReached)
                is Libre3BleSession.Result.Up      -> {
                    _state.value = Libre3LinkState.STREAMING
                    read(session, io ?: return@coroutineScope Outcome.LinkEnded)
                    session.close(Libre3DisconnectPolicy.Reason.LINK_LOST)
                    Outcome.LinkEnded
                }
            }
        } finally {
            withContext(NonCancellable) { link?.close() }
            coroutineContext.cancelChildren()
        }
    }

    /**
     * Looks for the stored sensor on the air, then connects. The scan looks for the address only: a filter on the service
     * also matches nothing when the sensor has the service in its scan response, which a Libre 3 often does. A sensor
     * that was not seen is connected by its stored address.
     */
    private suspend fun findAndConnect(address: String): BleLink? {
        val stored = DeviceId(address)
        // Android gives no results to an app that starts too many scans in a short time, and says nothing about it.
        val mayScan = Libre3ScanBudget.tryAcquire(now())
        if (!mayScan) Libre3Log.i("$SCAN: too many searches in the last ${Libre3ScanBudget.WINDOW_MS / 1000}s, no search this time")
        val seen = if (!mayScan) null else try {
            withTimeoutOrNull(SCAN_TIMEOUT_MS.milliseconds) {
                central.scan(ScanFilter(orDevice = stored))
                    .first { it.device == stored || Libre3AdvertisementMatch.nameIsStoredAddress(it.name, address) }
            }
        } catch (e: BleException) {
            Libre3Log.w("$SCAN: the search could not run, ${e.failure}")
            null
        }
        val device = if (seen != null) {
            Libre3Log.i("$SCAN: sensor seen, rssi=${seen.rssi}, connecting")
            // A short pause between the end of the scan and the connect, as the driver always made.
            delay(SCAN_HANDOFF_MS.milliseconds)
            seen.device
        } else {
            Libre3Log.w("$SCAN: sensor not seen, connecting by the stored address")
            stored
        }
        Libre3Log.i("$SESSION: connect ${Libre3LogMask.mac(device.value)}")
        return when (val result = central.connect(device, CONNECT_OPTIONS)) {
            is BleResult.Ok     -> result.value
            is BleResult.Failed -> null.also { Libre3Log.w("$SESSION: connect failed, ${result.failure}") }
        }
    }

    /**
     * Reads what the sensor sends, for as long as the link holds. Each glucose message is put together from its two
     * pieces, decrypted and parsed, and only then given to the listener. A message that fails a check is dropped here.
     */
    private suspend fun read(session: Libre3BleSession, io: Libre3LinkIo) {
        val crypto = session.dataPlaneCrypto() ?: return
        val identity = store.loadIdentity() ?: return
        val staleLink = Libre3StaleLink(timeSource)
        val readingStarted = timeSource.markNow()
        var staleArmed = false
        var lastLifeCount: Int? = null
        var lifeCountAt: TimeMark? = null
        while (true) {
            // One stream for all seven channels. Glucose and sensor health come mixed, and the health channel is the
            // only one that speaks during the hour of warm-up, so a wait on glucose alone would look like a dead link.
            var event: Pair<String, ByteArray>? = null
            within(DATA_WAIT_MS) { event = io.awaitDataPlaneNotify(DATA_WAIT_MS) }
            val received = event
            if (received != null) {
                val (channel, piece) = received
                handle(session, crypto::decryptTryingAllKinds, channel, piece)?.let { lifeCount ->
                    val age = newerSensorAge(lastLifeCount, lifeCount)
                    if (age != lastLifeCount) {
                        lastLifeCount = age
                        lifeCountAt = timeSource.markNow()
                    }
                }
            } else if (!io.isUp) {
                Libre3Log.i("$SESSION: reading stopped, the link is gone")
                return
            }
            val arm = Libre3StaleLink.shouldArm(
                startTimeMs = identity.activatedAtMs,
                nowMs = now(),
                warmupMinutes = identity.warmupMinutes,
                lastLifeCount = lastLifeCount,
                lifeCountAgeMs = lifeCountAt?.elapsedNow()?.inWholeMilliseconds ?: 0L,
                readingAgeMs = readingStarted.elapsedNow().inWholeMilliseconds,
            )
            if (!arm) {
                staleArmed = false
            } else if (!staleArmed) {
                staleArmed = true
                staleLink.startStreaming()
            }
            if (received == null) {
                if (staleArmed && staleLink.shouldDrop()) {
                    Libre3Log.w("$RECONNECT: no data for ${Libre3StaleLink.LIMIT_MS / 60_000} min, the link is dead, connect again")
                    return
                }
                continue
            }
            if (staleArmed) staleLink.onPacket()
        }
    }

    /**
     * One piece of one channel. Only the glucose and the health channels are read: the others are switched on because
     * the sensor does not send without them, but nothing is made of what they say.
     *
     * @return the sensor's age in minutes from a whole message, else null
     */
    private fun handle(
        session: Libre3BleSession,
        decrypt: (payload: ByteArray, sequence: Int) -> Libre3DecryptedPacket,
        channel: String,
        piece: ByteArray
    ): Int? {
        val isGlucose = channel == Libre3BluetoothUuids.GLUCOSE_DATA
        if (!isGlucose && channel != Libre3BluetoothUuids.PATCH_STATUS) return null
        // Only the glucose channel sends in two pieces. The others are whole already.
        val whole = session.glucoseFrames.feed(piece, isGlucoseChannel = isGlucose) ?: return null
        return try {
            // The packet number comes from the message itself. Counting here would drift from the sensor after the first
            // missed packet, and each message after it would fail its own check.
            val frame = Libre3DataFrame.parse(whole)
            val plaintext = decrypt(frame.encrypted, frame.sequenceNumber).plaintext
            // The kind of record comes from the channel, never from the length of the plain text.
            if (isGlucose) {
                if (plaintext.size != Libre3GlucoseParser.PLAINTEXT_SIZE) return null
                val reading = Libre3GlucoseParser.parse(plaintext)
                if (!closed) listener.onGlucose(reading)
                reading.lifeCount
            } else {
                if (plaintext.size != Libre3PatchStatusParser.PLAINTEXT_SIZE) return null
                val status = Libre3PatchStatusParser.parse(plaintext)
                if (!closed) listener.onPatchStatus(status)
                // The current age, not the event-log counter.
                status.currentLifeCount
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Libre3ParseException) {
            Libre3Log.w("$BG: unreadable message dropped, ${e.message}")
            null
        } catch (e: Exception) {
            Libre3Log.w("$BG: message dropped, ${e::class.simpleName}")
            null
        }
    }

    /** Runs [block], for [ms] at most, also while the phone sleeps. The block is cancelled when the time is over first. */
    private suspend fun within(ms: Long, block: suspend () -> Unit): Boolean = coroutineScope {
        val work = async { block() }
        val limit = async { timer.await(ms) }
        val inTime = select {
            work.onAwait { true }
            limit.onAwait { false }
        }
        coroutineContext.cancelChildren()
        inTime
    }

    private fun refusalMessage(refusal: Libre3StartRefusal): String = when (refusal) {
        Libre3StartRefusal.NO_SENSOR_STORED         -> "no sensor has been scanned yet"
        Libre3StartRefusal.PIN_NOT_WRITTEN_YET      -> "the sensor was not stored yet"
        Libre3StartRefusal.FIRST_PAIR_NOT_AVAILABLE -> "a new sensor cannot be paired by this build"
    }

    companion object {

        /** How long the sensor is looked for before it is connected by its stored address. */
        const val SCAN_TIMEOUT_MS = 20_000L

        /** The pause between the end of the scan and the connect. */
        const val SCAN_HANDOFF_MS = 400L

        /** How long one wait for a sensor message lasts before the link is checked again. */
        const val DATA_WAIT_MS = 90_000L

        private const val BLUETOOTH_CHECK_MS = 60_000L

        private val CONNECT_OPTIONS = ConnectOptions(
            timeout = 30.seconds,
            services = listOf(BleUuid.of(Libre3BluetoothUuids.SERVICE), BleUuid.of(Libre3BluetoothUuids.SECURITY_SERVICE))
        )
    }
}
