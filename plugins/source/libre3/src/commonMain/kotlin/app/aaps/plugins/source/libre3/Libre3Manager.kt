package app.aaps.plugins.source.libre3

import app.aaps.core.data.ue.DriverLogSource
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.source.CgmAttention
import app.aaps.core.interfaces.source.CgmSensorState
import app.aaps.core.interfaces.source.CgmWarmup
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plugins.source.libre3.Libre3LogMarkers.BG
import app.aaps.plugins.source.libre3.Libre3LogMarkers.ERROR
import app.aaps.plugins.source.libre3.Libre3LogMarkers.NFC
import app.aaps.plugins.source.libre3.Libre3LogMarkers.SESSION
import app.aaps.plugins.source.libre3.ble.Libre3LinkListener
import app.aaps.plugins.source.libre3.ble.Libre3LinkState
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.identity.Libre3SensorStore
import app.aaps.plugins.source.libre3.nfc.Libre3NfcConsent
import app.aaps.plugins.source.libre3.nfc.Libre3NfcException
import app.aaps.plugins.source.libre3.nfc.Libre3NfcFailure
import app.aaps.plugins.source.libre3.nfc.Libre3NfcOutcome
import app.aaps.plugins.source.libre3.nfc.Libre3NfcScanResult
import app.aaps.plugins.source.libre3.nfc.Libre3NfcSession
import app.aaps.plugins.source.libre3.nfc.Libre3NfcTag
import app.aaps.plugins.source.libre3.parse.Libre3GlucoseReading
import app.aaps.plugins.source.libre3.parse.Libre3PatchStatus
import app.aaps.plugins.source.libre3.ports.Libre3Link
import app.aaps.plugins.source.libre3.ports.Libre3LinkFactory
import app.aaps.plugins.source.libre3.warmup.Libre3WarmupClock
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/** The name of this source in the user log. */
internal val Libre3LogSource = DriverLogSource("Libre3")

/** What a scan of a sensor gave, for the screen. */
sealed interface Libre3ScanOutcome {

    /** Libre 3 is not the BG source: nothing was read. */
    data object NotActive : Libre3ScanOutcome

    /** Only read, nothing written: the user has to agree first. See [Libre3NfcOutcome.NeedsConsent]. */
    class NeedsConsent(val serialNumber: String, val activate: Boolean, val tagId: ByteArray) : Libre3ScanOutcome

    /** The sensor was started or taken over. The link starts when [Libre3NfcScanResult.readyForBle] is true. */
    class Stored(val result: Libre3NfcScanResult) : Libre3ScanOutcome

    /** The scan failed, with a reason the screen translates. */
    class Failed(val failure: Libre3NfcFailure) : Libre3ScanOutcome
}

/**
 * The Libre 3 driver behind the plugin: the stored sensor, its link, and what of its readings reaches the database.
 *
 * Only while Libre 3 is the BG source ([setActive]) the link runs, readings are stored and a scan is done. What the link
 * gives is handled one event at a time, in its order. An error in a step is logged, and the app and the loop go on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@SingleIn(AppScope::class)
@Inject
class Libre3Manager(
    private val dateUtil: DateUtil,
    private val persistenceLayer: PersistenceLayer,
    private val store: Libre3SensorStore,
    private val linkFactory: Libre3LinkFactory,
    private val nfc: Libre3NfcSession,
    dispatcher: CoroutineDispatcher = Dispatchers.Default
) : Libre3LinkListener {

    /**
     * The last guard: an error that a job did not catch is logged, and the app keeps running. Without this handler such
     * an error would end the app, and with it the loop.
     */
    private val scope = CoroutineScope(
        dispatcher + SupervisorJob() + CoroutineExceptionHandler { _, e -> Libre3Log.e("$ERROR: uncaught error in the Libre 3 driver: ${e.message}", e) }
    )
    private val mutex = Mutex()

    /** What the link gave, handled in its order by [handleEvents]. */
    private sealed interface Event {
        class Glucose(val reading: Libre3GlucoseReading) : Event
        class Status(val status: Libre3PatchStatus) : Event
        class Stopped(val link: Libre3Link, val reason: String) : Event
    }

    private val events = Channel<Event>(Channel.UNLIMITED)

    @Volatile private var active = false

    /** The link of the stored sensor. Only changed under [mutex]. */
    private var link: Libre3Link? = null
    private var linkObserver: Job? = null

    // Lazy, so building the DI graph does not read the disk.
    private val _identity by lazy { MutableStateFlow(store.loadIdentity()) }

    /** The stored sensor, or null when none was scanned. */
    val identity: StateFlow<Libre3SensorIdentity?> by lazy { _identity.asStateFlow() }

    private val _linkState = MutableStateFlow(Libre3LinkState.IDLE)
    val linkState: StateFlow<Libre3LinkState> = _linkState.asStateFlow()

    private val _stoppedReason = MutableStateFlow<String?>(null)

    /** Why the link stopped for good and waits for a new NFC scan, or null. */
    val stoppedReason: StateFlow<String?> = _stoppedReason.asStateFlow()

    private val _problemSince = MutableStateFlow<Long?>(null)

    private val _lastStatus = MutableStateFlow<Libre3PatchStatus?>(null)

    /** The last health message of the sensor, or null. */
    val lastStatus: StateFlow<Libre3PatchStatus?> = _lastStatus.asStateFlow()

    /** No sensor, or a link that waits for a new NFC scan: only the user can fix that. */
    val attention: StateFlow<CgmAttention?> by lazy {
        combine(identity, stoppedReason, ::attentionOf).stateIn(scope, SharingStarted.Eagerly, attentionOf(identity.value, stoppedReason.value))
    }

    /** The life read over NFC, in hours, or 0 while no sensor is known (acceptance B6, B7). A Libre 3 has no grace period. */
    val sensorLifetimeHours: StateFlow<Int> by lazy {
        identity.map { lifetimeHours(it) }.stateIn(scope, SharingStarted.Eagerly, lifetimeHours(identity.value))
    }

    /** The warm-up and a problem of the sensor, for the overview. Emits again when the warm-up ends. */
    val sensorState: StateFlow<CgmSensorState> by lazy {
        combine(identity, _problemSince) { sensor, problem -> sensor to problem }
            .transformLatest { (sensor, problem) ->
                while (true) {
                    val now = dateUtil.now()
                    emit(sensorStateOf(sensor, problem, now))
                    val warmupEnd = sensor?.let { warmupEndMs(it) }?.takeIf { it > now } ?: break
                    delay(warmupEnd - now)
                }
            }
            .stateIn(scope, SharingStarted.Eagerly, sensorStateOf(identity.value, _problemSince.value, dateUtil.now()))
    }

    init {
        scope.launch { handleEvents() }
    }

    /** True while the sensor is linked but gives no reading that can be used. */
    fun hasProblem(): Boolean = _problemSince.value != null

    /** Called by the plugin. When active, the link runs and readings go to the database. */
    fun setActive(value: Boolean) {
        Libre3Log.i("$SESSION: active=$value")
        active = value
        scope.launch {
            mutex.withLock {
                if (active) startLink() else closeLink()
            }
        }
    }

    /**
     * Reads the sensor in the NFC field, and starts or takes it over when the user agreed ([consent]). A stored sensor
     * gets a new link at once. Nothing is read while Libre 3 is not the BG source.
     */
    suspend fun scan(tag: Libre3NfcTag, consent: Libre3NfcConsent?): Libre3ScanOutcome = withContext(aapsIoDispatcher) {
        if (!active) {
            Libre3Log.i("$NFC: not the BG source, the tag is not read")
            return@withContext Libre3ScanOutcome.NotActive
        }
        val outcome = try {
            nfc.scan(tag, consent)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Libre3NfcException) {
            Libre3Log.e("$ERROR: NFC scan failed, ${e.message}")
            return@withContext Libre3ScanOutcome.Failed(e.failure)
        } catch (e: Exception) {
            Libre3Log.e("$ERROR: NFC scan failed, ${e::class.simpleName}", e)
            return@withContext Libre3ScanOutcome.Failed(Libre3NfcFailure.LINK_LOST)
        }
        when (outcome) {
            is Libre3NfcOutcome.NeedsConsent -> Libre3ScanOutcome.NeedsConsent(outcome.serialNumber, outcome.activate, outcome.tagId)
            is Libre3NfcOutcome.Stored       -> {
                mutex.withLock {
                    // The old link talks to the sensor with keys it does not have any more: a new link for the new pairing.
                    closeLink()
                    _identity.value = store.loadIdentity()
                    _stoppedReason.value = null
                    _problemSince.value = null
                    _lastStatus.value = null
                    if (outcome.result.readyForBle && active) startLink()
                }
                Libre3ScanOutcome.Stored(outcome.result)
            }
        }
    }

    // ---- the link ----

    override fun onGlucose(reading: Libre3GlucoseReading) {
        events.trySend(Event.Glucose(reading))
    }

    override fun onPatchStatus(status: Libre3PatchStatus) {
        events.trySend(Event.Status(status))
    }

    override fun onStopped(reason: String) {
        link?.let { events.trySend(Event.Stopped(it, reason)) }
    }

    /** Under [mutex]. */
    private fun startLink() {
        if (link != null) return
        if (_identity.value == null) {
            Libre3Log.i("$SESSION: no sensor stored, no link")
            return
        }
        _stoppedReason.value = null
        val created = linkFactory.create(store, this)
        link = created
        linkObserver = scope.launch { created.state.collect { _linkState.value = it } }
        created.connect()
    }

    /** Under [mutex]. Link level only: nothing is written to the sensor. */
    private suspend fun closeLink() {
        val current = link ?: return
        link = null
        current.close()
        linkObserver?.cancel()
        linkObserver = null
        _linkState.value = Libre3LinkState.IDLE
        _problemSince.value = null
    }

    private suspend fun handleEvents() {
        for (event in events) {
            try {
                mutex.withLock {
                    when (event) {
                        is Event.Glucose -> handleReading(event.reading)
                        is Event.Status  -> handleStatus(event.status)
                        is Event.Stopped -> if (event.link === link) {
                            _stoppedReason.value = event.reason
                            closeLink()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One failed step must not stop the next reading.
                Libre3Log.e("$ERROR: a driver event failed, ${e::class.simpleName}: ${e.message}", e)
            }
        }
    }

    /** Under [mutex]. */
    private suspend fun handleReading(reading: Libre3GlucoseReading) {
        if (!active) return
        val stored = store.loadIdentity() ?: return
        val now = dateUtil.now()
        // A sensor that still sends good readings is alive, whatever the stored end says: one bad NFC read of the wear
        // time must not end the stream in silence.
        val hasNumber = reading.dataQualityGood && reading.glucoseMgdl != null
        val wearMinutes = if (hasNumber) store.extendWearIfStillAlive(reading.lifeCount) else stored.wearDurationMinutes
        val identity = if (wearMinutes != stored.wearDurationMinutes) stored.copy(wearDurationMinutes = wearMinutes) else stored
        if (identity != _identity.value) _identity.value = identity
        val lastLifeCount = store.loadLastLifeCount()
        val repeated = lastLifeCount >= 0 && reading.lifeCount <= lastLifeCount
        val value = Libre3Readings.glucoseValueOf(reading, identity, wearMinutes, now, lastLifeCount)
        val warmingUp = Libre3WarmupClock(reading.lifeCount, identity.warmupMinutes, wearMinutes.takeIf { it > 0 }).isWarmingUp
        if (value == null) {
            // A reading that is not one, from a sensor past its warm-up, is a problem the overview shows at once.
            if (!repeated && !warmingUp && _problemSince.value == null) _problemSince.value = now
            Libre3Log.i(
                "$BG: not stored, life=${reading.lifeCount} raw=${reading.uncappedGlucoseMgdl} quality=${reading.dataQualityGood} " +
                    "condition=${reading.sensorCondition} repeated=$repeated warmingUp=$warmingUp"
            )
            return
        }
        _problemSince.value = null
        val insertion = if (store.loadSensorChangeLoggedSerial() != identity.serialNumber) Libre3Readings.sensorInsertionTime(identity, now) else null
        try {
            persistenceLayer.insertCgmSourceData(Libre3LogSource, listOf(value), emptyList(), insertion)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not stored: the restart mark stays where it is, so the reading is not lost for a later try.
            Libre3Log.e("$ERROR: the reading could not be stored, ${e::class.simpleName}: ${e.message}", e)
            return
        }
        // The marks move only after the reading reached the database.
        store.saveLastLifeCount(reading.lifeCount)
        if (insertion != null) store.saveSensorChangeLoggedSerial(identity.serialNumber)
        Libre3Log.i("$BG: stored ${value.value} mg/dL at ${value.timestamp} life=${reading.lifeCount} sensorChange=${insertion != null}")
    }

    /** Under [mutex]. What the health messages mean for the alerts comes with them. */
    private fun handleStatus(status: Libre3PatchStatus) {
        if (!active) return
        _lastStatus.value = status
        Libre3Log.i("$SESSION: sensor status life=${status.currentLifeCount} error=${status.sensorError} state=${status.patchState}")
    }

    private fun attentionOf(identity: Libre3SensorIdentity?, stoppedReason: String?): CgmAttention? =
        if (identity == null || stoppedReason != null) CgmAttention.NOT_PAIRED else null

    private fun lifetimeHours(identity: Libre3SensorIdentity?): Int =
        identity?.wearDurationMinutes?.takeIf { it > 0 }?.let { (it + 59) / 60 } ?: 0

    private fun warmupEndMs(identity: Libre3SensorIdentity): Long? =
        identity.activatedAtMs.takeIf { it > 0 }?.let { it + identity.warmupMinutes * MINUTE_MS }

    private fun sensorStateOf(identity: Libre3SensorIdentity?, problemSince: Long?, now: Long): CgmSensorState {
        val warmupEnd = identity?.let { warmupEndMs(it) }?.takeIf { it > now }
        val warmup = warmupEnd?.let { CgmWarmup(endsAtMs = it, totalMs = identity.warmupMinutes * MINUTE_MS, saidBySensor = true) }
        return CgmSensorState(warmup = warmup, problemSinceMs = problemSince.takeIf { warmup == null })
    }

    private companion object {

        const val MINUTE_MS = 60_000L
    }
}
