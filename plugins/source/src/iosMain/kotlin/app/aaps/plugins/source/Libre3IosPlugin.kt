package app.aaps.plugins.source

import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.ble.BleRadioPriority
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.maintenance.StopsWithAaps
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.CgmSensorAlertProvider
import app.aaps.core.interfaces.source.CgmSensorAlertState
import app.aaps.core.interfaces.source.CgmSensorLifecycle
import app.aaps.core.interfaces.source.CgmSensorStatusProvider
import app.aaps.core.interfaces.source.CgmStagingEvidence
import app.aaps.core.interfaces.source.CgmWarmupStatus
import app.aaps.core.interfaces.source.PromotionRejectReason
import app.aaps.core.interfaces.source.PromotionResult
import app.aaps.core.interfaces.source.SensorSlot
import app.aaps.core.interfaces.source.StagingState
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.libre3.Libre3CgmDriver
import app.aaps.plugins.libre3.Libre3CgmDrivers
import app.aaps.plugins.libre3.Libre3GlucoseSample
import app.aaps.plugins.libre3.Libre3GlucoseWatcher
import app.aaps.plugins.libre3.Libre3LogMarkers
import app.aaps.plugins.libre3.Libre3WarmupState
import app.aaps.plugins.libre3.libre3IosLoadIdentity
import app.aaps.plugins.libre3.libre3IosSensorStore
import app.aaps.plugins.libre3.parse.Libre3PatchStatus
import app.aaps.plugins.libre3.session.Libre3DisconnectPolicy
import app.aaps.plugins.libre3.warmup.Libre3WarmupClock
import app.aaps.plugins.source.compose.Libre3IosComposeContent
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Libre 3 BG source on iPhone.
 *
 * ## Gate
 *
 * The list entry is [libre3IosPluginDescription]. `setDefault(false)` is the gate: a fresh
 * install does not select this source. Nothing enforces the switch off, so the person can opt
 * in. ADR G1: this build has no proof on a real Libre 3, so it must not be on by default.
 * [libre3IosPluginDescription] passes [Libre3IosHost.isDefaultBgSource] to `setDefault`. The
 * description text says the same thing where the switch is.
 *
 * Bluetooth is a second gate. [onStart] calls [Libre3IosHost.attach] only when the pairing files
 * are present. [Libre3IosHost.attach] is what calls [Libre3IosHost.ensurePlatform]. When the files
 * are missing, [onStart] returns before that, so `Libre3IosPlatform` is not built. The constructor
 * does not build it either. While the plugin stays off, [onStart] does not run.
 * [Libre3IosHost.sensorStore] also calls [Libre3IosHost.ensurePlatform]. The life-counter mark and
 * the sensor-change serial are written through [libre3IosSensorStore], which does not open Bluetooth.
 *
 * Android keeps its own plugin (`Libre3NativePlugin`, map key 447). This one is iPhone only,
 * map key 448, so the two graphs never share a key.
 *
 * NFC scan is not implemented here. [Libre3IosNfc.hook] stays null until an adapter from
 * `Libre3NfcScanResult` is assigned. The status screen says so. A scan that stores a sensor while
 * this plugin is on starts a new epoch and connects immediately.
 *
 * ## Same sensor facts as Android
 *
 * Warm-up and the sensor's life are published for the dashboard, and the status screen reads the
 * same life. [sensorAlertState] is the state Android gives the central alarm check. A new sensor
 * writes one `SENSOR_CHANGE` therapy event. A reading or a session that belongs to the sensor
 * that was just replaced is dropped. A link that dies on its own is asked again after five minutes.
 *
 * This lot does not switch a pre-soak sensor onto the loop. The status screen still shows that
 * slot. [promoteStagingToProduction] refuses, and [stagingState] stays absent, so the dashboard
 * does not offer a switch.
 *
 * ⚠️ ASYNC IMPACT: [Libre3GlucoseWatcher] is called from the driver's BLE executor. [onGlucose]
 * only decides and then inserts on [ioScope]. It does not block the executor.
 */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(448)
@SingleIn(AppScope::class)
@Inject
class Libre3IosPlugin(
    rh: TextResolver,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    config: Config,
    notificationManager: NotificationManager,
    private val host: Libre3IosHost,
    private val persistenceLayer: PersistenceLayer,
    private val bleRadioPriority: BleRadioPriority,
) : AbstractBgSourcePlugin(
    pluginDescription = libre3IosPluginDescription(host.platformNote, host.isDefaultBgSource) { _ ->
        Libre3IosComposeContent(
            title = rh.gs(SourceStrings.libre3_native),
            host = host,
        )
    },
    aapsLogger = aapsLogger,
    rh = rh,
    preferences = preferences,
    config = config,
    notificationManager = notificationManager,
), StopsWithAaps, CgmSensorStatusProvider, CgmSensorAlertProvider {

    private val workLock = AapsLock()
    private var workScope: CoroutineScope? = null

    @Volatile
    private var stopped = true

    @Volatile
    private var warmupPhase = Libre3WarmupState.Phase.IDLE

    private var radioJob: Job? = null

    /** The last resort that asks again after the link dies. One at a time. */
    private var reconnectWatchdog: Job? = null

    /**
     * Ties a reading to the sensor that was in use when the driver delivered it.
     * See [Libre3IngestEpoch].
     */
    private val epoch = Libre3IngestEpoch()

    private val sensorAlerts = Libre3SensorAlerts()
    private val sensorAlertsLock = AapsLock()

    private val _warmupStatus = MutableStateFlow<CgmWarmupStatus?>(null)
    override val warmupStatus: StateFlow<CgmWarmupStatus?> = _warmupStatus.asStateFlow()

    private val _lifecycle = MutableStateFlow<CgmSensorLifecycle?>(null)
    override val lifecycle: StateFlow<CgmSensorLifecycle?> = _lifecycle.asStateFlow()

    /** No pre-soak is offered on the dashboard. The Libre 3 screen draws that slot itself. */
    private val _stagingWarmup = MutableStateFlow<CgmWarmupStatus?>(null)
    override val stagingWarmupStatus: StateFlow<CgmWarmupStatus?> = _stagingWarmup.asStateFlow()

    private val _stagingLifecycle = MutableStateFlow<CgmSensorLifecycle?>(null)
    override val stagingLifecycle: StateFlow<CgmSensorLifecycle?> = _stagingLifecycle.asStateFlow()

    private val _stagingState = MutableStateFlow(StagingState.ABSENT)
    override val stagingState: StateFlow<StagingState> = _stagingState.asStateFlow()

    private val _stagingEvidence = MutableStateFlow<CgmStagingEvidence?>(null)
    override val stagingEvidence: StateFlow<CgmStagingEvidence?> = _stagingEvidence.asStateFlow()

    /** A Libre 3 pre-soak has no settle countdown. Same as the Android plugin. */
    override val stagingSettleRemainingMs: StateFlow<Long?> = MutableStateFlow<Long?>(null).asStateFlow()

    /**
     * The watcher of one production sensor. A new object is made each time the sensor changes,
     * and that object is what a late reading carries.
     */
    private inner class ProductionWatcher : Libre3GlucoseWatcher {
        override fun onWarmup(state: Libre3WarmupState) {
            if (!epoch.stillCurrent(this)) return
            handleProductionWarmup(state)
        }

        override fun onGlucose(sample: Libre3GlucoseSample) = acceptProductionGlucose(sample, this)

        override fun onSession(up: Boolean, reason: String?) {
            if (!epoch.stillCurrent(this)) return
            handleProductionSession(up, reason)
        }

        override fun onError(message: String, fatal: Boolean) {
            if (!epoch.stillCurrent(this)) return
            aapsLogger.error(LTag.BGSOURCE, "${Libre3LogMarkers.ERROR}: fatal=$fatal $message")
        }

        override fun onPatchStatus(status: Libre3PatchStatus) {
            if (!epoch.stillCurrent(this)) return
            sensorAlertsLock.withLock { sensorAlerts.onStatus(status) }
        }
    }

    @Volatile
    private var productionWatcher: Libre3GlucoseWatcher = ProductionWatcher()

    init {
        epoch.adopt(productionWatcher)
        host.onResetIngest = { beginNewSensorEpoch() }
        host.onReconnect = { onStoredSensorWhileRunning() }
    }

    /**
     * The pre-soak slot. Readings are logged and never inserted. A pre-soak must not feed the loop.
     */
    private val stagingWatcher = object : Libre3GlucoseWatcher {
        override fun onWarmup(state: Libre3WarmupState) = Unit

        override fun onGlucose(sample: Libre3GlucoseSample) {
            aapsLogger.debug(LTag.BGSOURCE, "${Libre3LogMarkers.PRESOAK}: reading kept off the loop")
        }

        override fun onSession(up: Boolean, reason: String?) {
            aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.PRESOAK}: up=$up reason=$reason")
        }

        override fun onError(message: String, fatal: Boolean) {
            aapsLogger.error(LTag.BGSOURCE, "${Libre3LogMarkers.PRESOAK}: fatal=$fatal $message")
        }
    }

    override suspend fun onStart() {
        super.onStart()
        if (preferences.get(BooleanNonKey.AapsStoppedByUser)) {
            aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: plugin start skipped, AAPS is stopped by the user")
            return
        }
        val blocked = host.tablesBlockedReason()
        if (blocked != null) {
            // The plugin is on, so the screen can show the banner. Bluetooth stays closed:
            // attach is what builds Libre3IosPlatform, and this return is before that.
            workLock.withLock { stopped = false }
            host.markStarted()
            refreshProductionLifecycle()
            aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: BLE not started, $blocked")
            return
        }
        workLock.withLock { stopped = false }
        host.markStarted()
        refreshProductionLifecycle()
        ioScope()
        val driver = Libre3CgmDrivers.realProduction()
        // Builds Libre3IosPlatform here, and not before. This is the Bluetooth prompt.
        host.attach(driver)
        driver.addWatcher(productionWatcher)
        val state = driver.warmupState()
        warmupPhase = state.phase
        _warmupStatus.value = Libre3WarmupMapper.toCgmWarmupStatus(state)
        seedIngest()
        connectIfAllowed(driver, host.storedBleAddress(null))
        startStagingIfStored()
        watchRadio(driver)
        aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: plugin start")
    }

    override suspend fun onStop() {
        workLock.withLock { stopped = true }
        host.markStopped()
        stopStep("watchdog cancel") { cancelReconnectWatchdog() }
        stopStep("radio lease watcher cancel") {
            radioJob?.cancel()
            radioJob = null
        }
        Libre3CgmDrivers.releaseStagingInstance()?.let { presoak ->
            stopStep("pre-soak removeWatcher") { presoak.removeWatcher(stagingWatcher) }
            stopStep("pre-soak shutdown") { presoak.shutdown() }
        }
        Libre3CgmDrivers.productionOrNull()?.let { production ->
            stopStep("production removeWatcher") { production.removeWatcher(productionWatcher) }
            stopStep("production shutdown") { production.shutdown() }
        }
        stopStep("work cancel") { cancelWork() }
        aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: plugin stop")
        super.onStop()
    }

    override suspend fun onAapsStop() = onStop()

    override suspend fun onAapsResume() = onStart()

    /**
     * There is no pre-soak switch on iPhone in this lot. The dashboard only shows the button when
     * [stagingState] is ready, and it stays absent.
     */
    override suspend fun promoteStagingToProduction(allowEarly: Boolean): PromotionResult =
        PromotionResult.Rejected(PromotionRejectReason.STAGING_ABSENT)

    /**
     * The sensor state for the central alarm check. Same inputs as the Android plugin.
     * Cheap, and it changes nothing the loop reads.
     */
    override fun sensorAlertState(nowMs: Long, expiringLeadMs: Long): CgmSensorAlertState {
        val identity = runCatching { libre3IosLoadIdentity(null) }.getOrNull()
        val expiresAtMs = identity?.let { Libre3Staging.endOfLifeMs(it.activatedAtMs, it.wearDurationMinutes) }
        return sensorAlertsLock.withLock {
            sensorAlerts.state(
                stopped = stopped,
                sensorStored = identity != null,
                phase = warmupPhase,
                expiresAtMs = expiresAtMs,
                nowMs = nowMs,
                expiringLeadMs = expiringLeadMs,
            )
        }
    }

    /**
     * ⚠️ ASYNC IMPACT: called on the driver's BLE executor. The insert runs on [ioScope].
     */
    private fun acceptProductionGlucose(sample: Libre3GlucoseSample, owner: Libre3GlucoseWatcher) {
        if (!host.isPluginStarted()) return
        if (Libre3Ingest.isWarmupBlockingIngest(warmupPhase)) {
            aapsLogger.debug(
                LTag.BGSOURCE,
                "${Libre3LogMarkers.BG}: ignored during warm-up ${sample.mgdl.toInt()}",
            )
            return
        }
        when (epoch.decide(owner, sample)) {
            Libre3IngestEpoch.Decision.RETIRED  -> {
                aapsLogger.info(
                    LTag.BGSOURCE,
                    "${Libre3LogMarkers.BG}: reading of the retired sensor dropped lifeCount=${sample.lifeCount}",
                )
                return
            }
            Libre3IngestEpoch.Decision.REPEATED -> {
                aapsLogger.debug(
                    LTag.BGSOURCE,
                    "${Libre3LogMarkers.BG}: repeated reading dropped ${sample.mgdl.toInt()} lifeCount=${sample.lifeCount}",
                )
                return
            }
            Libre3IngestEpoch.Decision.ACCEPTED -> Unit
        }
        logSensorChangeOnce(
            Libre3WarmupClock.activationTimeFromReading(sample.timestampMs, sample.lifeCount),
            owner,
        )
        refreshProductionLifecycle()
        sensorAlertsLock.withLock { sensorAlerts.onReading(nowMs()) }
        val glucoseValues = listOf(Libre3Ingest.mapToGv(sample))
        ioScope()?.launch {
            if (!epoch.stillCurrent(owner)) {
                aapsLogger.info(
                    LTag.BGSOURCE,
                    "${Libre3LogMarkers.BG}: insert dropped, the sensor was replaced while it was queued",
                )
                return@launch
            }
            val result = persistenceLayer.insertCgmSourceData(
                Sources.Libre3Native,
                glucoseValues,
                emptyList(),
                sensorInsertionTime = null,
            )
            epoch.ifCurrent(owner) {
                try {
                    libre3IosSensorStore(null).saveLastLifeCount(Libre3Ingest.lastAcceptedLifeCount())
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    aapsLogger.error(
                        LTag.BGSOURCE,
                        "${Libre3LogMarkers.BG}: could not save the life counter, ${t.message}",
                        t,
                    )
                }
            }
            aapsLogger.info(
                LTag.BGSOURCE,
                "${Libre3LogMarkers.BG}: insert done, inserted=${result.inserted.size} updated=${result.updated.size}",
            )
        }
    }

    private fun handleProductionWarmup(state: Libre3WarmupState) {
        warmupPhase = state.phase
        _warmupStatus.value = Libre3WarmupMapper.toCgmWarmupStatus(state)
        sensorAlertsLock.withLock { sensorAlerts.onWarmup(state.phase, nowMs()) }
        aapsLogger.info(
            LTag.BGSOURCE,
            "${Libre3LogMarkers.WARMUP}: phase=${state.phase} remainingMs=${state.remainingMs}",
        )
    }

    private fun handleProductionSession(up: Boolean, reason: String?) {
        aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: up=$up reason=$reason")
        val linkLost = reason == Libre3DisconnectPolicy.Reason.LINK_LOST.name
        when (Libre3LostLinkWatch.onSession(up, linkLost)) {
            Libre3LostLinkWatch.Order.ARM    -> armReconnectWatchdog()
            Libre3LostLinkWatch.Order.CANCEL -> cancelReconnectWatchdog()
        }
        sensorAlertsLock.withLock { sensorAlerts.onSession(up, linkLost, nowMs()) }
    }

    /**
     * Asks for a connection again when the session has been down for [Libre3LostLinkWatch.WAIT_MS].
     *
     * One watch at a time. It does nothing when the driver has already brought the session back.
     *
     * ⚠️ ASYNC IMPACT: the wait runs on [ioScope]. [connectIfAllowed] only queues work on the driver.
     */
    private fun armReconnectWatchdog() {
        reconnectWatchdog?.cancel()
        reconnectWatchdog = ioScope()?.launch {
            delay(Libre3LostLinkWatch.WAIT_MS)
            val driver = Libre3CgmDrivers.productionOrNull() ?: return@launch
            val address = host.storedBleAddress(null)
            if (!Libre3LostLinkWatch.shouldAskAgain(driver.isSessionUp(), address != null)) return@launch
            aapsLogger.info(
                LTag.BGSOURCE,
                "${Libre3LogMarkers.SESSION}: session still down after ${Libre3LostLinkWatch.WAIT_MS / 60_000} min, asking again",
            )
            connectIfAllowed(driver, address)
        }
    }

    private fun cancelReconnectWatchdog() {
        reconnectWatchdog?.cancel()
        reconnectWatchdog = null
    }

    /**
     * Writes the `SENSOR_CHANGE` therapy event of the running sensor, once per sensor.
     *
     * [Libre3SensorChange] keeps it unique per serial. The setting is checked first, so turning it
     * on later still writes the event. The database also refuses a second event at the same moment.
     */
    private fun logSensorChangeOnce(activatedAtMs: Long, owner: Libre3GlucoseWatcher = productionWatcher) {
        if (activatedAtMs <= 0L) return
        if (!preferences.get(BooleanKey.BgSourceCreateSensorChange)) return
        ioScope()?.launch {
            if (!epoch.stillCurrent(owner)) {
                aapsLogger.info(
                    LTag.BGSOURCE,
                    "${Libre3LogMarkers.SESSION}: sensor change dropped, it belongs to the sensor that was replaced",
                )
                return@launch
            }
            val store = try {
                libre3IosSensorStore(null)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                aapsLogger.error(
                    LTag.BGSOURCE,
                    "${Libre3LogMarkers.SESSION}: sensor change not written, the store could not be read, ${t.message}",
                    t,
                )
                return@launch
            }
            val serial = Libre3SensorChange.serialToLog(
                loggedSerial = store.loadSensorChangeLoggedSerial(),
                serialNumber = store.loadIdentity()?.serialNumber,
                activatedAtMs = activatedAtMs,
                nowMs = nowMs(),
            ) ?: return@launch
            val result = persistenceLayer.insertCgmSourceData(
                Sources.Libre3Native,
                emptyList(),
                emptyList(),
                sensorInsertionTime = activatedAtMs,
            )
            store.saveSensorChangeLoggedSerial(serial)
            aapsLogger.info(
                LTag.BGSOURCE,
                "${Libre3LogMarkers.SESSION}: sensor change written activatedAtMs=$activatedAtMs " +
                    "inserted=${result.sensorInsertionsInserted.size}",
            )
        }
    }

    /**
     * Says a different sensor now feeds the loop.
     *
     * The repeat guard, the disk mark and the watcher are swapped together. A reading already on
     * its way from the old sensor is refused. Does not open Bluetooth.
     *
     * ⚠️ ASYNC IMPACT: [Libre3IngestEpoch.rotate] holds its lock across the disk write.
     */
    private fun beginNewSensorEpoch() {
        val next = ProductionWatcher()
        val retired = epoch.rotate(next) { clearIngestMark() }
        productionWatcher = next
        (retired as? Libre3GlucoseWatcher)?.let { old ->
            runCatching { Libre3CgmDrivers.productionOrNull()?.removeWatcher(old) }
            runCatching { Libre3CgmDrivers.stagingOrNull()?.removeWatcher(old) }
        }
        sensorAlertsLock.withLock { sensorAlerts.onNewSensor() }
        warmupPhase = Libre3WarmupState.Phase.IDLE
        _warmupStatus.value = null
        refreshProductionLifecycle()
        aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: new sensor, ingest starts counting again")
    }

    private fun clearIngestMark() {
        try {
            libre3IosSensorStore(null).saveLastLifeCount(NO_LIFE_COUNT)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            aapsLogger.error(
                LTag.BGSOURCE,
                "${Libre3LogMarkers.BG}: could not clear the life counter, ${t.message}",
                t,
            )
        }
    }

    /** The age and the end of the sensor that feeds the loop. */
    private fun refreshProductionLifecycle() {
        val identity = runCatching { libre3IosLoadIdentity(null) }.getOrNull()
        _lifecycle.value = Libre3Staging.computeLifecycle(
            slot = SensorSlot.PRODUCTION,
            activatedAtMs = identity?.activatedAtMs ?: 0L,
            wearMinutes = identity?.wearDurationMinutes,
            nowMs = nowMs(),
        )
    }

    private suspend fun seedIngest() {
        val now = nowMs()
        val recent = try {
            persistenceLayer
                .getBgReadingsDataFromTime(now - SEED_WINDOW_MS, ascending = true)
                .filter { it.sourceSensor == SourceSensor.LIBRE_3_NATIVE }
                .map { it.timestamp }
        } catch (t: Throwable) {
            aapsLogger.error(LTag.BGSOURCE, "${Libre3LogMarkers.BG}: could not read back stored readings, ${t.message}", t)
            emptyList()
        }
        Libre3Ingest.seed(loadLastLifeCount(), recent)
        sensorAlertsLock.withLock { sensorAlerts.restoreLastReading(recent.maxOrNull()) }
    }

    private fun loadLastLifeCount(): Int = try {
        libre3IosSensorStore(null).loadLastLifeCount()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        aapsLogger.error(LTag.BGSOURCE, "${Libre3LogMarkers.BG}: could not read the life counter, ${t.message}", t)
        NO_LIFE_COUNT
    }

    private fun startStagingIfStored() {
        val address = host.storedBleAddress(Libre3CgmDrivers.STAGING_NAMESPACE) ?: return
        val staging = Libre3CgmDrivers.staging()
        host.attach(staging)
        staging.addWatcher(stagingWatcher)
        connectIfAllowed(staging, address)
    }

    /**
     * A scan stored a sensor while this plugin is on.
     *
     * The epoch has already dropped the old marks. Register the new watcher, write the sensor
     * change, then connect. When the pairing files are missing there is no driver, and this does
     * not build the platform.
     */
    private fun onStoredSensorWhileRunning() {
        Libre3CgmDrivers.productionOrNull()?.addWatcher(productionWatcher)
        val activatedAtMs = runCatching { libre3IosLoadIdentity(null)?.activatedAtMs }.getOrNull() ?: 0L
        logSensorChangeOnce(activatedAtMs)
        reconnectStoredSensor()
    }

    private fun reconnectStoredSensor() {
        val driver = Libre3CgmDrivers.productionOrNull() ?: return
        connectIfAllowed(driver, host.storedBleAddress(null))
    }

    private fun connectIfAllowed(driver: Libre3CgmDriver, address: String?) {
        val blocked = host.tablesBlockedReason()
        if (!Libre3IosStartPolicy.mayConnect(host.isPluginStarted(), blocked, address != null)) {
            if (blocked != null) {
                aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: BLE not started, $blocked")
            }
            return
        }
        aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: BLE connect requested")
        driver.connect(checkNotNull(address))
    }

    /**
     * Gives the radio up while a pump setup holds it, and asks again when the lease ends and the
     * session is down.
     *
     * ⚠️ ASYNC IMPACT: [BleRadioPriority.owner] is collected on [ioScope]. [Libre3CgmDriver.setRadioBackOff]
     * does not wait, and [Libre3CgmDriver.connect] queues its work on the driver executor.
     */
    private fun watchRadio(driver: Libre3CgmDriver) {
        radioJob?.cancel()
        radioJob = ioScope()?.launch {
            var wasLentOut = false
            bleRadioPriority.owner.collect { owner ->
                val lentOut = owner != null
                driver.setRadioBackOff(lentOut)
                Libre3CgmDrivers.stagingOrNull()?.setRadioBackOff(lentOut)
                if (Libre3IosStartPolicy.reconnectAfterLease(wasLentOut, lentOut, driver.isSessionUp())) {
                    connectIfAllowed(driver, host.storedBleAddress(null))
                }
                wasLentOut = lentOut
            }
        }
    }

    private fun ioScope(): CoroutineScope? = workLock.withLock {
        if (stopped) null
        else workScope ?: CoroutineScope(
            SupervisorJob() + aapsIoDispatcher + CoroutineExceptionHandler { _, t ->
                aapsLogger.error(LTag.BGSOURCE, "${Libre3LogMarkers.ERROR}: background work failed, ${t.message}", t)
            },
        ).also { workScope = it }
    }

    private fun cancelWork() {
        workLock.withLock {
            workScope?.cancel()
            workScope = null
        }
    }

    private inline fun stopStep(name: String, step: () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            aapsLogger.error(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: plugin stop, $name failed: ${t.message}", t)
        }
    }

    private fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()

    private companion object {
        /** Same window the Android plugin uses when it rebuilds the ingest gate after a restart. */
        const val SEED_WINDOW_MS = 6L * 60L * 60L * 1000L

        /** What the stored ingest mark holds when no reading of this sensor was accepted yet. */
        const val NO_LIFE_COUNT = -1
    }
}
