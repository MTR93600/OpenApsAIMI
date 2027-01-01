package app.aaps.plugins.source.libre3

import app.aaps.core.data.model.GV
import app.aaps.core.data.ue.DriverLogSource
import app.aaps.core.interfaces.alerts.Alert
import app.aaps.core.interfaces.alerts.AlertAction
import app.aaps.core.interfaces.alerts.AlertLifetime
import app.aaps.core.interfaces.alerts.Alerts
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.source.CgmAttention
import app.aaps.core.interfaces.source.CgmSecondSensor
import app.aaps.core.interfaces.source.CgmSensorState
import app.aaps.core.interfaces.source.CgmWarmup
import app.aaps.core.interfaces.source.PromotionRejectReason
import app.aaps.core.interfaces.source.PromotionResult
import app.aaps.core.interfaces.source.SensorSlot
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.plugins.source.libre3.Libre3LogMarkers.BG
import app.aaps.plugins.source.libre3.Libre3LogMarkers.ERROR
import app.aaps.plugins.source.libre3.Libre3LogMarkers.NFC
import app.aaps.plugins.source.libre3.Libre3LogMarkers.SESSION
import app.aaps.plugins.source.libre3.alerts.Libre3AlertKind
import app.aaps.plugins.source.libre3.alerts.Libre3AlertRules
import app.aaps.plugins.source.libre3.ble.Libre3LinkListener
import app.aaps.plugins.source.libre3.ble.Libre3LinkState
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.identity.Libre3SensorStore
import app.aaps.plugins.source.libre3.identity.Libre3Stores
import app.aaps.plugins.source.libre3.keys.Libre3BooleanKey
import app.aaps.plugins.source.libre3.keys.Libre3IntKey
import app.aaps.plugins.source.libre3.nfc.Libre3NfcConsent
import app.aaps.plugins.source.libre3.nfc.Libre3NfcException
import app.aaps.plugins.source.libre3.nfc.Libre3NfcFailure
import app.aaps.plugins.source.libre3.nfc.Libre3NfcOutcome
import app.aaps.plugins.source.libre3.nfc.Libre3NfcScanResult
import app.aaps.plugins.source.libre3.nfc.Libre3NfcSession
import app.aaps.plugins.source.libre3.nfc.Libre3NfcTag
import app.aaps.plugins.source.libre3.parse.Libre3GlucoseReading
import app.aaps.plugins.source.libre3.parse.Libre3PatchStatus
import app.aaps.plugins.source.libre3.parse.Libre3SensorError
import app.aaps.plugins.source.libre3.ports.Libre3Link
import app.aaps.plugins.source.libre3.ports.Libre3LinkFactory
import app.aaps.plugins.source.libre3.staging.Libre3AutoSwitch
import app.aaps.plugins.source.libre3.staging.Libre3StagingRules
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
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
class Libre3Manager(
    private val dateUtil: DateUtil,
    private val persistenceLayer: PersistenceLayer,
    private val alerts: Alerts,
    private val preferences: Preferences,
    stores: Libre3Stores,
    private val linkFactory: Libre3LinkFactory,
    /** Where the driver runs. A test gives the dispatcher of its virtual time. */
    dispatcher: CoroutineDispatcher
) : Libre3LinkListener {

    @Inject
    constructor(
        dateUtil: DateUtil,
        persistenceLayer: PersistenceLayer,
        alerts: Alerts,
        preferences: Preferences,
        stores: Libre3Stores,
        linkFactory: Libre3LinkFactory
    ) : this(dateUtil, persistenceLayer, alerts, preferences, stores, linkFactory, Dispatchers.Default)

    /** The sensor in use. After a switch it holds the sensor that soaked in [stagingStore]. */
    private val store: Libre3SensorStore = stores.production

    /** The second sensor, in its pre-soak: its readings are counted, never stored. */
    private val stagingStore: Libre3SensorStore = stores.staging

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
        class StagingGlucose(val reading: Libre3GlucoseReading) : Event
        class StagingStatus(val status: Libre3PatchStatus) : Event
        class StagingStopped(val link: Libre3Link, val reason: String) : Event
    }

    private val events = Channel<Event>(Channel.UNLIMITED)

    @Volatile private var active = false

    /** The link of the stored sensor. Only changed under [mutex]. */
    private var link: Libre3Link? = null
    private var linkObserver: Job? = null

    /** The link of the second sensor. Only changed under [mutex]. */
    private var stagingLink: Libre3Link? = null

    /** What the link of the second sensor gives, into the same ordered events. */
    private val stagingListener = object : Libre3LinkListener {
        override fun onGlucose(reading: Libre3GlucoseReading) {
            events.trySend(Event.StagingGlucose(reading))
        }

        override fun onPatchStatus(status: Libre3PatchStatus) {
            events.trySend(Event.StagingStatus(status))
        }

        override fun onStopped(reason: String) {
            stagingLink?.let { events.trySend(Event.StagingStopped(it, reason)) }
        }
    }

    // Lazy, so building the DI graph does not read the disk.
    private val _stagingIdentity by lazy { MutableStateFlow(stagingStore.loadIdentity()) }

    /** The second sensor, or null when there is none. */
    val stagingIdentity: StateFlow<Libre3SensorIdentity?> by lazy { _stagingIdentity.asStateFlow() }

    /** The readings of the second sensor that the driver would have stored. Kept over a restart. */
    private val _stagingReadings by lazy { MutableStateFlow(stagingStore.loadSlotValidReadingCount()) }

    /** The last such reading of the second sensor, in this run, for the freshness rule of the switch. */
    private val _stagingLastReading = MutableStateFlow<GV?>(null)

    /** The readings of the second sensor in the last half hour, as (time, mg/dL), for the automatic switch. Under [mutex]. */
    private val stagingRecent = ArrayDeque<Pair<Long, Double>>()

    /** The last try of the automatic switch, so a reading each minute does not try each minute. Under [mutex]. */
    private var lastAutoSwitchTryMs = 0L

    /** The second sensor said that it has failed or ended. It cannot come back. Only changed under [mutex]. */
    private val _stagingFailed = MutableStateFlow(false)

    /** See [_stagingFailed]. */
    val stagingFailed: StateFlow<Boolean> = _stagingFailed.asStateFlow()
    private var stagingUnknownInARow = 0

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

    private val _lastReading = MutableStateFlow<GV?>(null)

    /** The last reading that was stored in this run, for the status screen, or null. */
    val lastReading: StateFlow<GV?> = _lastReading.asStateFlow()

    private val _lastStatus = MutableStateFlow<Libre3PatchStatus?>(null)

    /** The last health message of the sensor, or null. */
    val lastStatus: StateFlow<Libre3PatchStatus?> = _lastStatus.asStateFlow()

    /** Since when the link waits for a new NFC scan: the time the driver saw it stop, for the alert (A4). */
    private val _stoppedAt = MutableStateFlow<Long?>(null)

    /** What the health messages say, see [Libre3AlertRules.faultOf]. Only changed under [mutex]. */
    private val _fault = MutableStateFlow<Libre3AlertRules.SensorFault?>(null)
    private var unknownInARow = 0

    /** Raises and resolves the alerts. Only changed under [mutex]. */
    private var alertWatch: Job? = null

    /**
     * The alerts raised now, by key, with whether they carry the switch to the second sensor. Only used by [alertWatch],
     * and by [stopAlertWatch] after it stopped.
     */
    private var raised: Map<String, Pair<Libre3AlertRules.Wanted, Boolean>> = emptyMap()

    /**
     * The step on the "sensor error", "sensor ended" and "sensor stopped early" alerts while there is a second sensor to
     * switch to, as the Dexcom G7 driver has it. The sensor in use gives the loop nothing then, so the switch loses
     * nothing; it checks its rules again.
     */
    private val switchToSecondAction = AlertAction(Libre3Strings.libre3_alert_action_switch_to_second) {
        promote(allowEarly = true) !is PromotionResult.Rejected
    }

    /** No sensor, or a link that waits for a new NFC scan: only the user can fix that. */
    val attention: StateFlow<CgmAttention?> by lazy {
        combine(identity, stoppedReason, ::attentionOf).stateIn(scope, SharingStarted.Eagerly, attentionOf(identity.value, stoppedReason.value))
    }

    /** The life read over NFC, in hours, or 0 while no sensor is known (acceptance B6, B7). A Libre 3 has no grace period. */
    val sensorLifetimeHours: StateFlow<Int> by lazy {
        identity.map { lifetimeHours(it) }.stateIn(scope, SharingStarted.Eagerly, lifetimeHours(identity.value))
    }

    /**
     * The warm-up, a problem of the sensor and the second sensor, for the overview. Emits again when the warm-up ends, and
     * each minute while there is a second sensor, because its switch offer follows the age of its last reading.
     */
    val sensorState: StateFlow<CgmSensorState> by lazy {
        combine(identity, _problemSince, stagingIdentity, _stagingReadings, combine(_stagingLastReading, _stagingFailed, _fault, stoppedReason) { _, _, _, _ -> }) { sensor, problem, _, _, _ ->
            sensor to problem
        }
            .transformLatest { (sensor, problem) ->
                while (true) {
                    val now = dateUtil.now()
                    emit(sensorStateOf(sensor, problem, now))
                    val warmupEnd = sensor?.let { warmupEndMs(it) }?.takeIf { it > now }
                    val next = listOfNotNull(warmupEnd?.let { it - now }, MINUTE_MS.takeIf { _stagingIdentity.value != null }).minOrNull() ?: break
                    delay(next)
                }
            }
            .stateIn(scope, SharingStarted.Eagerly, sensorStateOf(identity.value, _problemSince.value, dateUtil.now()))
    }

    /** Since when the sensor in use feeds the loop, when it soaked as the second sensor first, or null. */
    val calibrationSessionStart: Long? get() = store.loadTakenIntoUse().takeIf { it > 0 }

    init {
        scope.launch { handleEvents() }
    }

    /**
     * Ends the driver for good: the links, the alerts and every job of the driver. The app never calls it, because the
     * driver lives as long as the app; a test calls it at its end, so no job of the driver waits on after it.
     */
    internal suspend fun close() {
        mutex.withLock {
            closeLink()
            closeStagingLink()
            stopAlertWatch()
        }
        scope.cancel()
    }

    /** True while the sensor is linked but gives no reading that can be used. */
    fun hasProblem(): Boolean = _problemSince.value != null

    /** A problem, or a fault or an end that the sensor reported. */
    fun hasSensorError(): Boolean = hasProblem() || _fault.value != null

    /** Called by the plugin. When active, the link runs and readings go to the database. */
    fun setActive(value: Boolean) {
        Libre3Log.i("$SESSION: active=$value")
        active = value
        scope.launch {
            mutex.withLock {
                if (active) {
                    startLink()
                    startStagingLink()
                    if (alertWatch?.isActive != true) alertWatch = watchAlerts()
                } else {
                    closeLink()
                    closeStagingLink()
                    stopAlertWatch()
                }
            }
        }
    }

    /**
     * Reads the sensor in the NFC field, and starts or takes it over when the user agreed ([consent]), into [slot]: the
     * sensor in use, or the second sensor for its pre-soak. A stored sensor gets a new link at once. Nothing is read while
     * Libre 3 is not the BG source, and one sensor is never stored in both slots.
     */
    suspend fun scan(tag: Libre3NfcTag, consent: Libre3NfcConsent?, slot: SensorSlot = SensorSlot.PRODUCTION): Libre3ScanOutcome = withContext(aapsIoDispatcher) {
        if (!active) {
            Libre3Log.i("$NFC: not the BG source, the tag is not read")
            return@withContext Libre3ScanOutcome.NotActive
        }
        val target = if (slot == SensorSlot.STAGING) stagingStore else store
        val other = if (slot == SensorSlot.STAGING) store else stagingStore
        // Two links to one sensor break both pairings: a sensor that the other slot holds is refused before anything is sent.
        val session = Libre3NfcSession({ target }, nowMs = dateUtil::now, veto = { serial -> other.loadIdentity()?.serialNumber == serial })
        val outcome = try {
            session.scan(tag, consent)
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
                    if (slot == SensorSlot.STAGING) {
                        closeStagingLink()
                        resetStaging()
                        stagingStore.saveSlotProgress(present = true, validReadingCount = 0)
                        _stagingIdentity.value = stagingStore.loadIdentity()
                        if (outcome.result.readyForBle && active) startStagingLink()
                    } else {
                        closeLink()
                        _identity.value = store.loadIdentity()
                        _stoppedReason.value = null
                        _stoppedAt.value = null
                        _problemSince.value = null
                        _lastStatus.value = null
                        _fault.value = null
                        unknownInARow = 0
                        if (outcome.result.readyForBle && active) startLink()
                    }
                }
                Libre3ScanOutcome.Stored(outcome.result)
            }
        }
    }

    /**
     * Forgets the sensor: the link ends and AAPS no longer reaches the sensor. Nothing is written to the sensor, so it
     * keeps running and its own app, or another phone, can scan it again. A new NFC scan in AAPS takes it back.
     */
    fun forgetSensor() {
        Libre3Log.i("$SESSION: the user forgets the sensor")
        scope.launch {
            mutex.withLock {
                closeLink()
                store.forgetPairing()
                _identity.value = store.loadIdentity()
                _stoppedReason.value = null
                _stoppedAt.value = null
                _fault.value = null
                unknownInARow = 0
                _lastStatus.value = null
                _lastReading.value = null
            }
        }
    }

    // ---- the second sensor (pre-soak) ----

    /** What the rules of the switch look at, now. */
    private fun stagingFacts(now: Long): Libre3StagingRules.Facts {
        val staging = _stagingIdentity.value
        return Libre3StagingRules.Facts(
            present = staging != null,
            failed = _stagingFailed.value,
            sensorInUseOut = sensorInUseOut(now),
            startMs = staging?.activatedAtMs ?: 0L,
            validReadings = _stagingReadings.value,
            lastReadingAtMs = _stagingLastReading.value?.timestamp
        )
    }

    /** The sensor in use gives the loop no reading any more: none, failed, ended, or it refuses this phone. */
    private fun sensorInUseOut(now: Long): Boolean {
        val identity = _identity.value ?: return true
        val end = Libre3AlertRules.endOfLifeMs(identity)
        return _fault.value != null || _stoppedReason.value != null || (end != null && now >= end)
    }

    /** What the overview shows of the second sensor, or null. */
    private fun secondSensorOf(now: Long): CgmSecondSensor? {
        val staging = _stagingIdentity.value ?: return null
        val facts = stagingFacts(now)
        val last = _stagingLastReading.value
        return CgmSecondSensor(
            phase = Libre3StagingRules.phase(facts),
            startedAtMs = staging.activatedAtMs.takeIf { it > 0 },
            readings = facts.validReadings,
            lastValueMgdl = last?.value,
            lastValueAtMs = last?.timestamp,
            switchedByUser = true,
            switchOffer = Libre3StagingRules.switchOffer(facts, now)
        )
    }

    /** Whether and how the user can switch now. It changes nothing: [promote] checks the rules again. */
    fun switchOffer(): CgmSecondSensor.SwitchOffer? = Libre3StagingRules.switchOffer(stagingFacts(dateUtil.now()), dateUtil.now())

    /** Why a switch would be refused now, early or not, or null. */
    fun switchRefusal(allowEarly: Boolean): PromotionRejectReason? =
        Libre3StagingRules.switchRefusal(stagingFacts(dateUtil.now()), dateUtil.now(), allowEarly)

    /**
     * Takes the second sensor into use: it feeds the loop from now on, and the sensor in use is dropped. The rules of
     * [Libre3StagingRules.switchRefusal] are checked again here, under the lock. Nothing is written to either sensor.
     *
     * The second sensor keeps its pairing, so its link starts again at once with the short reconnect. Its sensor change
     * is recorded at its start with its first stored reading, and the calibration in AAPS fits only the finger-sticks
     * from now on ([calibrationSessionStart]).
     */
    suspend fun promote(allowEarly: Boolean, byAuto: Boolean = false): PromotionResult = mutex.withLock {
        val now = dateUtil.now()
        Libre3StagingRules.switchRefusal(stagingFacts(now), now, allowEarly, byAuto)?.let {
            Libre3Log.i("$SESSION: switch to the second sensor refused, $it, early=$allowEarly auto=$byAuto")
            return@withLock PromotionResult.Rejected(it)
        }
        val staging = stagingStore.loadIdentity() ?: return@withLock PromotionResult.Rejected(PromotionRejectReason.STAGING_ABSENT)
        val keys = stagingStore.loadSessionKeys()
        Libre3Log.i("$SESSION: switch to the second sensor, early=$allowEarly auto=$byAuto readings=${_stagingReadings.value}")
        closeStagingLink()
        closeLink()
        if (!store.adopt(staging, keys)) {
            // Nothing was swapped: both sensors go on as they were.
            Libre3Log.e("$ERROR: the second sensor could not be written as the sensor in use")
            startLink()
            startStagingLink()
            return@withLock PromotionResult.OkFollowUpFailed(productionIdentityPresent = store.loadIdentity() != null)
        }
        try {
            store.saveTakenIntoUse(now)
            stagingStore.clearSlot()
            _identity.value = store.loadIdentity()
            _stoppedReason.value = null
            _stoppedAt.value = null
            _problemSince.value = null
            _lastStatus.value = null
            _lastReading.value = null
            _fault.value = null
            unknownInARow = 0
            resetStaging()
            _stagingIdentity.value = null
            if (active) startLink()
            if (byAuto) {
                alerts.raise(
                    Alert(
                        kind = Libre3AlertKind.SENSOR_SWITCHED,
                        key = Libre3AlertKind.SENSOR_SWITCHED.id,
                        severity = Libre3AlertKind.SENSOR_SWITCHED.severity,
                        title = Libre3AlertKind.SENSOR_SWITCHED.title,
                        text = Libre3Strings.libre3_alert_sensor_switched_text.withArgs(staging.serialNumber),
                        raisedAt = now,
                        lifetime = AlertLifetime.EVENT
                    )
                )
            }
            PromotionResult.Ok
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Libre3Log.e("$ERROR: the switch to the second sensor did not end well, ${e::class.simpleName}: ${e.message}", e)
            PromotionResult.OkFollowUpFailed(productionIdentityPresent = store.loadIdentity() != null)
        }
    }

    /** Gives the second sensor up: its link ends and it is forgotten. Nothing is written to the sensor. */
    fun forgetStaging() {
        Libre3Log.i("$SESSION: the user gives the second sensor up")
        scope.launch {
            mutex.withLock {
                closeStagingLink()
                stagingStore.clearSlot()
                resetStaging()
                _stagingIdentity.value = null
            }
        }
    }

    /** Under [mutex]. */
    private fun resetStaging() {
        _stagingReadings.value = 0
        _stagingLastReading.value = null
        _stagingFailed.value = false
        stagingUnknownInARow = 0
        stagingRecent.clear()
        lastAutoSwitchTryMs = 0L
    }

    /**
     * Under [mutex]. Takes the second sensor into use by itself, when the user turned the automatic switch on
     * ([Libre3BooleanKey.AutoSwitch]): at once when the sensor in use gives the loop nothing any more, else by
     * [Libre3AutoSwitch] after the set hours. The switch runs after this event, because it takes the lock itself, and it
     * checks every rule of the button again.
     */
    private fun maybeAutoSwitch() {
        if (!active || _stagingIdentity.value == null || !preferences.get(Libre3BooleanKey.AutoSwitch)) return
        val now = dateUtil.now()
        if (now - lastAutoSwitchTryMs < Libre3AutoSwitch.RETRY_INTERVAL_MS) return
        val out = sensorInUseOut(now)
        val decision = if (out) Libre3AutoSwitch.Decision.SWITCH
        else Libre3AutoSwitch.decide(
            enabled = true,
            delayHours = preferences.get(Libre3IntKey.AutoSwitchHours),
            startMs = _stagingIdentity.value?.activatedAtMs ?: 0L,
            readings = stagingRecent.toList(),
            nowMs = now
        )
        if (decision != Libre3AutoSwitch.Decision.SWITCH) return
        lastAutoSwitchTryMs = now
        Libre3Log.i("$SESSION: automatic switch to the second sensor, sensorInUseOut=$out")
        scope.launch {
            val result = promote(allowEarly = false, byAuto = true)
            if (result !is PromotionResult.Ok) Libre3Log.w("$SESSION: automatic switch not made, $result")
        }
    }

    /** Under [mutex]. */
    private fun startStagingLink() {
        if (stagingLink != null || _stagingIdentity.value == null) return
        val created = linkFactory.create(stagingStore, stagingListener)
        stagingLink = created
        created.connect()
    }

    /** Under [mutex]. Link level only: nothing is written to the sensor. */
    private suspend fun closeStagingLink() {
        val current = stagingLink ?: return
        stagingLink = null
        current.close()
    }

    /** Under [mutex]. A reading of the second sensor is counted when the driver would have stored it; it is never stored. */
    private fun handleStagingReading(reading: Libre3GlucoseReading) {
        if (!active) return
        val stored = stagingStore.loadIdentity() ?: return
        val now = dateUtil.now()
        val hasNumber = reading.dataQualityGood && reading.glucoseMgdl != null
        val wearMinutes = if (hasNumber) stagingStore.extendWearIfStillAlive(reading.lifeCount) else stored.wearDurationMinutes
        val identity = if (wearMinutes != stored.wearDurationMinutes) stored.copy(wearDurationMinutes = wearMinutes) else stored
        val value = Libre3Readings.glucoseValueOf(reading, identity, wearMinutes, now, stagingStore.loadLastLifeCount()) ?: return
        stagingStore.saveLastLifeCount(reading.lifeCount)
        stagingRecent.addLast(value.timestamp to value.value)
        while (stagingRecent.isNotEmpty() && stagingRecent.first().first < now - Libre3AutoSwitch.RECENT_WINDOW_MS) stagingRecent.removeFirst()
        val count = _stagingReadings.value + 1
        stagingStore.saveSlotProgress(present = true, validReadingCount = count)
        _stagingReadings.value = count
        _stagingLastReading.value = value
        Libre3Log.i("$SESSION: second sensor reading ${value.value} mg/dL life=${reading.lifeCount} count=$count, not stored")
    }

    /** Under [mutex]. */
    private fun handleStagingStatus(status: Libre3PatchStatus) {
        if (!active) return
        val raw = Libre3AlertRules.faultOf(status)
        val fault = if (raw == Libre3AlertRules.Fault.ERROR && status.sensorError == Libre3SensorError.UNKNOWN) {
            stagingUnknownInARow++
            raw.takeIf { stagingUnknownInARow >= Libre3AlertRules.UNKNOWN_ERRORS_TO_FAIL }
        } else {
            stagingUnknownInARow = 0
            raw
        }
        if (fault != null && !_stagingFailed.value) Libre3Log.w("$SESSION: the second sensor reports $fault, it cannot be taken into use")
        _stagingFailed.value = fault != null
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
        _stoppedAt.value = null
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
                        is Event.Status  -> handleStatus(event.status).also { maybeAutoSwitch() }
                        is Event.Stopped -> if (event.link === link) {
                            _stoppedReason.value = event.reason
                            _stoppedAt.value = dateUtil.now()
                            closeLink()
                            maybeAutoSwitch()
                        }

                        is Event.StagingGlucose -> handleStagingReading(event.reading).also { maybeAutoSwitch() }
                        is Event.StagingStatus  -> handleStagingStatus(event.status)
                        // The second sensor refused this phone: it needs a new scan, as the sensor in use would.
                        is Event.StagingStopped -> if (event.link === stagingLink) {
                            Libre3Log.w("$SESSION: the link to the second sensor stopped, ${event.reason}")
                            closeStagingLink()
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
        _lastReading.value = value
        store.saveLastLifeCount(reading.lifeCount)
        if (insertion != null) store.saveSensorChangeLoggedSerial(identity.serialNumber)
        Libre3Log.i("$BG: stored ${value.value} mg/dL at ${value.timestamp} life=${reading.lifeCount} sensorChange=${insertion != null}")
    }

    /** Under [mutex]. */
    private fun handleStatus(status: Libre3PatchStatus) {
        if (!active) return
        _lastStatus.value = status
        Libre3Log.i("$SESSION: sensor status life=${status.currentLifeCount} error=${status.sensorError} state=${status.patchState}")
        val identity = _identity.value ?: return
        val raw = Libre3AlertRules.faultOf(status)
        // A code this driver does not know counts only from the second message in a row.
        val fault = if (raw == Libre3AlertRules.Fault.ERROR && status.sensorError == Libre3SensorError.UNKNOWN) {
            unknownInARow++
            raw.takeIf { unknownInARow >= Libre3AlertRules.UNKNOWN_ERRORS_TO_FAIL }
        } else {
            unknownInARow = 0
            raw
        }
        val current = _fault.value
        _fault.value = when {
            fault == null            -> null
            current?.fault == fault  -> current // the same problem keeps the time it began
            else                     -> Libre3AlertRules.SensorFault(fault, Libre3AlertRules.timeOf(status, identity, dateUtil.now()))
        }
    }

    // ---- the alerts (acceptance, section A) ----

    /**
     * Raises and resolves the alerts. Checks again when the sensor, its health or the link changes, and when the clock
     * alone changes the result ([Libre3AlertRules.nextChangeMs]). The first pass raises again what the sensor still has,
     * with the times of the sensor (A4).
     */
    private fun watchAlerts(): Job = scope.launch {
        // The second sensor too: it puts the switch on the alerts of a sensor that gives nothing, and takes it off again.
        combine(identity, _fault, _stoppedAt, stagingIdentity, _stagingFailed) { sensor, fault, stoppedAt, _, _ -> Triple(sensor, fault, stoppedAt) }
            .collectLatest { (sensor, fault, stoppedAt) ->
                while (true) {
                    val now = dateUtil.now()
                    applyAlerts(Libre3AlertRules.wanted(sensor, fault, stoppedAt, now))
                    // The end of life comes with the clock, not with an event of the link.
                    if (sensorInUseOut(now)) mutex.withLock { maybeAutoSwitch() }
                    val next = Libre3AlertRules.nextChangeMs(sensor, now) ?: break
                    delay(next - now)
                }
            }
    }

    /** Raises what is new or changed, and resolves what is gone (A6). */
    private fun applyAlerts(wanted: List<Libre3AlertRules.Wanted>) {
        val canSwitch = _stagingIdentity.value != null && !_stagingFailed.value
        val next = wanted.associate { it.key to (it to (canSwitch && it.kind in SWITCHABLE)) }
        (raised.keys - next.keys).forEach { key ->
            Libre3Log.i("$SESSION: alert $key resolved")
            alerts.resolve(Libre3AlertKind.SOURCE, key)
        }
        next.values.filter { raised[it.first.key] != it }.forEach { (alert, withSwitch) ->
            Libre3Log.i("$SESSION: alert ${alert.key} raised since=${alert.raisedAt}")
            alerts.raise(
                Alert(
                    kind = alert.kind,
                    key = alert.key,
                    severity = alert.kind.severity,
                    title = alert.kind.title,
                    text = textOf(alert),
                    raisedAt = alert.raisedAt,
                    action = switchToSecondAction.takeIf { withSwitch },
                    // "Ends soon" is a message to read: the sensor never says that it has passed (A9).
                    lifetime = if (alert.kind == Libre3AlertKind.SENSOR_ENDING) AlertLifetime.EVENT else AlertLifetime.CONDITION
                )
            )
        }
        raised = next
    }

    private fun textOf(alert: Libre3AlertRules.Wanted): TextRef = when (alert.kind) {
        Libre3AlertKind.SENSOR_ENDING      -> Libre3Strings.libre3_alert_sensor_ending_text.withArgs(dateUtil.timeString(alert.endAtMs ?: alert.raisedAt))
        Libre3AlertKind.SENSOR_ENDED       -> Libre3Strings.libre3_alert_sensor_ended_text
        Libre3AlertKind.SENSOR_ENDED_EARLY -> Libre3Strings.libre3_alert_sensor_ended_early_text
        Libre3AlertKind.PAIRING_LOST       -> Libre3Strings.libre3_alert_pairing_lost_text
        else                               -> Libre3Strings.libre3_alert_sensor_error_text
    }

    /** Under [mutex]. A stopped driver resolves all its alerts: nobody else could end them (A6). */
    private suspend fun stopAlertWatch() {
        alertWatch?.cancelAndJoin()
        alertWatch = null
        raised = emptyMap()
        alerts.resolveAll(Libre3AlertKind.SOURCE)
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
        return CgmSensorState(warmup = warmup, problemSinceMs = problemSince.takeIf { warmup == null }, secondSensor = secondSensorOf(now))
    }

    private companion object {

        const val MINUTE_MS = 60_000L

        /** The alerts of a sensor in use that gives the loop nothing: they carry the switch to the second sensor. */
        val SWITCHABLE = setOf(Libre3AlertKind.SENSOR_ERROR, Libre3AlertKind.SENSOR_ENDED, Libre3AlertKind.SENSOR_ENDED_EARLY)
    }
}
