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
import app.aaps.core.keys.BooleanNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.libre3.Libre3CgmDriver
import app.aaps.plugins.libre3.Libre3CgmDrivers
import app.aaps.plugins.libre3.Libre3GlucoseSample
import app.aaps.plugins.libre3.Libre3GlucoseWatcher
import app.aaps.plugins.libre3.Libre3LogMarkers
import app.aaps.plugins.libre3.Libre3WarmupState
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
 * [Libre3IosHost.sensorStore] also calls [Libre3IosHost.ensurePlatform]. It is used only after a
 * start that already opened the platform, to save the life counter.
 *
 * Android keeps its own plugin (`Libre3NativePlugin`, map key 447). This one is iPhone only,
 * map key 448, so the two graphs never share a key.
 *
 * NFC scan is [Libre3IosNfcAdapter], assigned by [Libre3IosHost]. A current-sensor scan resets
 * ingest and, while this plugin is on, connects. A pre-soak scan does not reset that ingest.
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
), StopsWithAaps {

    init {
        host.onResetIngest = { Libre3Ingest.reset() }
        host.onReconnect = { reconnectStoredSensor() }
        host.onReconnectStaging = {
            // attach opens Bluetooth. Missing pairing files must keep it closed.
            if (host.tablesBlockedReason() == null) startStagingIfStored()
        }
    }

    private val workLock = AapsLock()
    private var workScope: CoroutineScope? = null

    @Volatile
    private var stopped = true

    @Volatile
    private var warmupPhase = Libre3WarmupState.Phase.IDLE

    private var radioJob: Job? = null

    private val productionWatcher = object : Libre3GlucoseWatcher {
        override fun onWarmup(state: Libre3WarmupState) {
            warmupPhase = state.phase
            aapsLogger.info(
                LTag.BGSOURCE,
                "${Libre3LogMarkers.WARMUP}: phase=${state.phase} remainingMs=${state.remainingMs}",
            )
        }

        override fun onGlucose(sample: Libre3GlucoseSample) = acceptProductionGlucose(sample)

        override fun onSession(up: Boolean, reason: String?) {
            aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: up=$up reason=$reason")
        }

        override fun onError(message: String, fatal: Boolean) {
            aapsLogger.error(LTag.BGSOURCE, "${Libre3LogMarkers.ERROR}: fatal=$fatal $message")
        }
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
            aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: BLE not started, $blocked")
            return
        }
        workLock.withLock { stopped = false }
        host.markStarted()
        ioScope()
        val driver = Libre3CgmDrivers.realProduction()
        // Builds Libre3IosPlatform here, and not before. This is the Bluetooth prompt.
        host.attach(driver)
        driver.addWatcher(productionWatcher)
        warmupPhase = driver.warmupState().phase
        seedIngest()
        connectIfAllowed(driver, host.storedBleAddress(null))
        startStagingIfStored()
        watchRadio(driver)
        aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: plugin start")
    }

    override suspend fun onStop() {
        workLock.withLock { stopped = true }
        host.markStopped()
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
     * ⚠️ ASYNC IMPACT: called on the driver's BLE executor. The insert runs on [ioScope].
     */
    private fun acceptProductionGlucose(sample: Libre3GlucoseSample) {
        if (!host.isPluginStarted()) return
        if (Libre3Ingest.isWarmupBlockingIngest(warmupPhase)) {
            aapsLogger.debug(
                LTag.BGSOURCE,
                "${Libre3LogMarkers.BG}: ignored during warm-up ${sample.mgdl.toInt()}",
            )
            return
        }
        if (!Libre3Ingest.shouldAccept(sample)) {
            aapsLogger.debug(
                LTag.BGSOURCE,
                "${Libre3LogMarkers.BG}: repeated reading dropped ${sample.mgdl.toInt()} lifeCount=${sample.lifeCount}",
            )
            return
        }
        val glucoseValues = listOf(Libre3Ingest.mapToGv(sample))
        ioScope()?.launch {
            if (!host.isPluginStarted()) return@launch
            val result = persistenceLayer.insertCgmSourceData(
                Sources.Libre3Native,
                glucoseValues,
                emptyList(),
                sensorInsertionTime = null,
            )
            try {
                host.sensorStore(null).saveLastLifeCount(Libre3Ingest.lastAcceptedLifeCount())
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                aapsLogger.error(
                    LTag.BGSOURCE,
                    "${Libre3LogMarkers.BG}: could not save the life counter, ${t.message}",
                    t,
                )
            }
            aapsLogger.info(
                LTag.BGSOURCE,
                "${Libre3LogMarkers.BG}: insert done, inserted=${result.inserted.size} updated=${result.updated.size}",
            )
        }
    }

    private suspend fun seedIngest() {
        val now = Clock.System.now().toEpochMilliseconds()
        val recent = try {
            persistenceLayer
                .getBgReadingsDataFromTime(now - SEED_WINDOW_MS, ascending = true)
                .filter { it.sourceSensor == SourceSensor.LIBRE_3_NATIVE }
                .map { it.timestamp }
        } catch (t: Throwable) {
            aapsLogger.error(LTag.BGSOURCE, "${Libre3LogMarkers.BG}: could not read back stored readings, ${t.message}", t)
            emptyList()
        }
        Libre3Ingest.seed(host.sensorStore(null).loadLastLifeCount(), recent)
    }

    private fun startStagingIfStored() {
        val address = host.storedBleAddress(Libre3CgmDrivers.STAGING_NAMESPACE) ?: return
        val staging = Libre3CgmDrivers.staging()
        host.attach(staging)
        staging.addWatcher(stagingWatcher)
        connectIfAllowed(staging, address)
    }

    /**
     * A scan stored a new sensor while this plugin is on.
     *
     * The old life counter would refuse every reading of the new sensor. Reset first, then
     * connect. When the pairing files are missing there is no driver, and this does not build
     * the platform.
     */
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

    private companion object {
        /** Same window the Android plugin uses when it rebuilds the ingest gate after a restart. */
        const val SEED_WINDOW_MS = 6L * 60L * 60L * 1000L
    }
}
