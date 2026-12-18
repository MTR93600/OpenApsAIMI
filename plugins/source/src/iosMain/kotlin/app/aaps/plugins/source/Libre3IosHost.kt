package app.aaps.plugins.source

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.ui.ios.IosShareSheet
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.source.SensorSlot
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.libre3.Libre3CgmDriver
import app.aaps.plugins.libre3.Libre3CgmDrivers
import app.aaps.plugins.libre3.Libre3CommLog
import app.aaps.plugins.libre3.Libre3FileLog
import app.aaps.plugins.libre3.Libre3IosPlatform
import app.aaps.plugins.libre3.Libre3LogMarkers
import app.aaps.plugins.libre3.Libre3Platform
import app.aaps.plugins.libre3.Libre3WarmupState
import app.aaps.plugins.libre3.libre3IosForgetPeripheralId
import app.aaps.plugins.libre3.libre3IosSensorStore
import app.aaps.plugins.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.libre3.identity.Libre3SensorStore
import app.aaps.plugins.libre3.libre3IosLoadIdentity
import app.aaps.plugins.libre3.sensorStore
import app.aaps.plugins.source.compose.Libre3IosStatusInput
import app.aaps.plugins.source.compose.Libre3IosStatusState
import app.aaps.plugins.source.compose.Libre3IosStatusUi
import app.aaps.plugins.source.compose.Libre3ScanNotice
import app.aaps.plugins.source.compose.Libre3SlotInput
import app.aaps.plugins.source.compose.Libre3SlotKind
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.concurrent.Volatile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the iPhone Libre 3 plugin needs from this phone.
 *
 * ## Bluetooth stays closed until a real start
 *
 * [ensurePlatform] is what builds `Libre3IosPlatform`. [attach] and [sensorStore] call it.
 * `Libre3IosPlugin.onStart` calls [attach] only when the pairing files are present. When they are
 * missing, that start returns before [attach], so Bluetooth stays closed. The dependency graph
 * constructs this host at startup and must not be the thing that asks. Opening the status screen
 * does not call [ensurePlatform] either: a stored serial is read with [libre3IosLoadIdentity].
 *
 * ## Not the default source
 *
 * [isDefaultBgSource] is false. [libre3IosPluginDescription] passes it to
 * `PluginDescription.setDefault`. The source is listed, and the person opts in with the switch.
 * This build has not been proven on a real Libre 3.
 */
@SingleIn(AppScope::class)
@Inject
class Libre3IosHost(
    private val aapsLogger: AAPSLogger,
) {

    /**
     * False on purpose. A fresh install must not select Libre 3. See [libre3IosPluginDescription].
     */
    val isDefaultBgSource: Boolean = false

    /** Replaces the plugin description, in the place the person switches the source on. */
    val platformNote: TextRef = SourceStrings.libre3_ios_caution

    /**
     * Tests replace this so they never construct [Libre3IosPlatform]. The default is the real
     * platform, and it runs only from [ensurePlatform].
     */
    internal var platformFactory: () -> Libre3Platform = { Libre3IosPlatform() }

    /** Tests replace this. The screen reads [Libre3IosNfc.hook] unless a test says otherwise. */
    internal var nfcHook: () -> Libre3NfcScanHook? = { Libre3IosNfc.hook }

    /**
     * Which slot the next scan writes. The screen collects this. Production until the person
     * picks pre-soak. The NFC session reads it when the tag is scanned.
     */
    private val scanSlotFlow = MutableStateFlow(SensorSlot.PRODUCTION)
    val scanSlot: StateFlow<SensorSlot> = scanSlotFlow.asStateFlow()

    /** The person picked a slot. A previous scan notice belongs to the slot that was left. */
    fun chooseScanSlot(slot: SensorSlot) {
        if (slot == scanSlotFlow.value) return
        scanSlotFlow.value = slot
        scanNoticeFlow.value = null
    }

    init {
        // Built with the graph, before any screen. The adapter does not open Bluetooth.
        Libre3IosNfc.hook = Libre3IosNfcAdapter(slot = { scanSlotFlow.value })
    }

    /**
     * Drops the old ingest marks after a scan stored a sensor while the plugin is on.
     *
     * The plugin sets this. Empty until then.
     */
    internal var onResetIngest: () -> Unit = {}

    /**
     * Connects the sensor that a scan just stored, while the plugin is on.
     *
     * The plugin sets this. Empty until then. It must not build the platform when the pairing
     * files are missing.
     */
    internal var onReconnect: () -> Unit = {}

    /**
     * Switches the pre-soak sensor to the one that feeds the loop.
     *
     * The plugin sets this, because the swap is the plugin's: it owns the watchers, the epoch and
     * the store. Empty until then, so a screen opened before the plugin starts does nothing.
     */
    internal var onPromote: () -> Unit = {}

    /** The promote button of the status screen. */
    fun promoteStagingSensor() = onPromote()

    /**
     * Connects the pre-soak sensor a scan just stored, while the plugin is on.
     *
     * Must not reset the ingest of the sensor that feeds the loop.
     */
    internal var onReconnectStaging: () -> Unit = {}

    private val gate = Libre3LazyPlatform { platformFactory() }

    /** True after [ensurePlatform] has run. Reading this does not open Bluetooth. */
    val platformBuilt: Boolean get() = gate.isBuilt

    @Volatile
    private var started = false

    /** The plugin calls this at the start of [Libre3IosPlugin.onStart], and not before. */
    fun markStarted() {
        started = true
    }

    /** The plugin calls this at the start of [Libre3IosPlugin.onStop]. */
    fun markStopped() {
        started = false
    }

    fun isPluginStarted(): Boolean = started

    /**
     * The platform, created on the first call.
     *
     * ⚠️ This opens Bluetooth. [attach] and [sensorStore] are the callers. The plugin calls
     * [attach] from its start path only when the pairing files are present.
     */
    fun ensurePlatform(): Libre3Platform = gate.getOrCreate()

    /**
     * The store of one slot. Calls [ensurePlatform] on first use.
     *
     * Used after a start that already opened the platform, to save the life counter. Do not call
     * it when the pairing files are missing.
     */
    fun sensorStore(namespace: String?): Libre3SensorStore = ensurePlatform().sensorStore(namespace)

    /**
     * The stored Bluetooth address of one slot, or null when no sensor is stored.
     *
     * Does not call [ensurePlatform].
     */
    fun storedBleAddress(namespace: String?): String? = loadIdentity(namespace)?.bleAddress

    private val scanNoticeFlow = MutableStateFlow<Libre3ScanNotice?>(null)

    /** The latest scan result, or null when nobody has scanned in this process. */
    val scanNotice: StateFlow<Libre3ScanNotice?> = scanNoticeFlow.asStateFlow()

    /**
     * Asks the plugged-in reader to scan, if there is one and it says it can.
     *
     * Does nothing when [Libre3IosNfc.hook] is null. Does not build the platform: a reader that
     * needs the store asks for it itself, from the scan, not from here.
     *
     * ⚠️ ASYNC IMPACT: [Libre3NfcScanHook.startScan] is called on the main thread and [onFinished]
     * runs on the main thread. [onResetIngest], [onReconnect] and [onReconnectStaging] therefore
     * run on the main thread. They must not block. A connect from there only queues work on the driver.
     */
    fun startNfcScan() {
        val hook = nfcHook()
        val availability = Libre3IosStatusState.nfc(hook)
        if (hook == null || !availability.available) {
            // The button is drawn from the same answer, but that answer can change between the draw
            // and the tap, and a reader can refuse at the moment it is asked. Returning in silence
            // read as a dead button. Android says why, so this says why too.
            scanNoticeFlow.value = Libre3ScanNotice.Failed(
                availability.reason ?: SourceStrings.libre3_ios_nfc_unavailable,
            )
            return
        }
        val slot = scanSlotFlow.value
        hook.startScan { outcome ->
            val stored = outcome as? Libre3NfcScanOutcome.Stored
            val same = stored != null && slot == SensorSlot.STAGING && sameAsProduction(stored.serial)
            val aside = libre3ScanAside(
                slot = slot,
                pluginStarted = isPluginStarted(),
                stored = stored != null,
                sameAsProduction = same,
            )
            when (slot) {
                SensorSlot.PRODUCTION -> Libre3IosScanFollowUp.onStoredSensor(
                    pluginStarted = isPluginStarted(),
                    outcome = outcome,
                    resetIngest = onResetIngest,
                    reconnect = onReconnect,
                )
                SensorSlot.STAGING -> Libre3IosScanFollowUp.onStoredStaging(
                    pluginStarted = isPluginStarted(),
                    outcome = outcome,
                    sameAsProduction = same,
                    reconnectStaging = onReconnectStaging,
                )
            }
            scanNoticeFlow.value = if (aside != null) {
                Libre3IosStatusState.noticeForAside(aside)
            } else {
                Libre3IosStatusState.noticeFor(outcome)
            }
        }
    }

    /**
     * The Connect / Disconnect button of the status screen, the same rule Android uses.
     *
     * Returns what the tap did, so the screen can say why nothing happened when the plugin is off.
     */
    internal fun sessionButtonClick(): Libre3SessionButtonAction {
        val driver = Libre3CgmDrivers.productionOrNull()
            ?: return Libre3SessionButtonAction.REFUSED_PLUGIN_STOPPED
        return libre3SessionButtonClick(
            sessionUp = driver.isSessionUp(),
            pluginStopped = !started,
            currentDriver = { Libre3CgmDrivers.productionOrNull() ?: driver },
            connect = { onReconnect() },
        )
    }

    /**
     * Forgets the sensor of the current slot: the link, the stored slot and the ingest marks.
     *
     * iPhone has one thing more to drop than Android. A stored CoreBluetooth peripheral id is what
     * this phone connects by once a sensor is known, and it is kept outside the slot. Left behind,
     * it would point the next pairing of this address at the peripheral of the sensor just
     * forgotten.
     */
    fun forgetSensor() {
        val namespace = if (scanSlotFlow.value == SensorSlot.STAGING) Libre3CgmDrivers.STAGING_NAMESPACE else null
        val driver = if (namespace == null) Libre3CgmDrivers.productionOrNull() else Libre3CgmDrivers.stagingOrNull()
        val address = storedBleAddress(namespace)
        val store = libre3IosSensorStore(namespace)
        if (driver != null) {
            forgetSensor(driver, store)
        } else {
            // No driver was ever built, so there is no link to hang up. The slot still has to go.
            store.clear()
            Libre3Ingest.reset()
        }
        address?.let { libre3IosForgetPeripheralId(it) }
        aapsLogger.info(LTag.BGSOURCE, "${Libre3LogMarkers.SESSION}: the sensor of this slot was forgotten")
    }

    /** Why Bluetooth must not start, or null when the pairing files are present. */
    fun tablesBlockedReason(): String? = Libre3CgmDrivers.realDriverBlockedReason()

    /**
     * The status screen, right now.
     *
     * Does not call [ensurePlatform]. A driver that was never built stays absent, and the serial
     * comes from [libre3IosLoadIdentity].
     */
    fun readStatus(nowMs: Long): Libre3IosStatusUi {
        val productionDriver = Libre3CgmDrivers.productionOrNull()
        val productionWarmup = productionDriver?.warmupState() ?: Libre3WarmupState(Libre3WarmupState.Phase.IDLE)
        val productionIdentity = loadIdentity(null)
        val stagingDriver = Libre3CgmDrivers.stagingOrNull()
        val stagingIdentity = loadIdentity(Libre3CgmDrivers.STAGING_NAMESPACE)
        val staging = if (stagingDriver == null && stagingIdentity == null) {
            null
        } else {
            slotInput(
                kind = Libre3SlotKind.STAGING,
                warmup = stagingDriver?.warmupState() ?: Libre3WarmupState(Libre3WarmupState.Phase.IDLE),
                sessionUp = stagingDriver?.isSessionUp() == true,
                identity = stagingIdentity,
            )
        }
        return Libre3IosStatusState.assemble(
            Libre3IosStatusInput(
                pluginStarted = started,
                production = slotInput(
                    kind = Libre3SlotKind.PRODUCTION,
                    warmup = productionWarmup,
                    sessionUp = productionDriver?.isSessionUp() == true,
                    identity = productionIdentity,
                ),
                staging = staging,
                tablesBlockedReason = tablesBlockedReason(),
                nfcHook = nfcHook(),
                logLines = Libre3CommLog.shared.lines(nowMs),
                nowMs = nowMs,
            ),
        )
    }

    /**
     * The driver log, oldest first, already scrubbed.
     *
     * Reads the tail of the live file on [Dispatchers.Default]. The memory buffer is the fallback
     * when that file is empty. Both use [Libre3IosStatusState.formatLogLine]'s clock shape.
     */
    suspend fun readLogLines(nowMs: Long): List<String> = withContext(Dispatchers.Default) {
        collectLogLines(nowMs)
    }

    /**
     * Opens the share sheet with the same lines the screen shows.
     *
     * The read runs on [Dispatchers.Default]. The sheet itself is shown on the main thread.
     */
    suspend fun shareDriverLog(nowMs: Long) {
        val text = withContext(Dispatchers.Default) {
            collectLogLines(nowMs).joinToString("\n").takeLast(Libre3FileLog.MAX_SHARED_CHARACTERS)
        }
        if (text.isEmpty()) return
        withContext(Dispatchers.Main) {
            val shown = IosShareSheet.presentText(text)
            if (!shown) {
                aapsLogger.error(LTag.BGSOURCE, "${Libre3LogMarkers.ERROR}: no screen to share the Libre 3 log from")
            }
        }
    }

    private fun collectLogLines(nowMs: Long): List<String> {
        val stored = Libre3FileLog.lines()
        if (stored.isNotEmpty()) return stored
        return Libre3CommLog.shared.lines(nowMs).map(Libre3IosStatusState::formatLogLine)
    }

    /** Gives [driver] this phone. Builds the platform on first use. */
    fun attach(driver: Libre3CgmDriver) {
        driver.attach(ensurePlatform())
    }

    /** Serial or address of the sensor that feeds the loop. Read after the scan has stored the pre-soak. */
    private fun sameAsProduction(serial: String): Boolean {
        val production = loadIdentity(null) ?: return false
        val staged = loadIdentity(Libre3CgmDrivers.STAGING_NAMESPACE)
        return libre3SameSensor(production.serialNumber, production.bleAddress, serial, staged?.bleAddress)
    }

    private fun loadIdentity(namespace: String?): Libre3SensorIdentity? = try {
        libre3IosLoadIdentity(namespace)
    } catch (t: Throwable) {
        aapsLogger.error(
            LTag.BGSOURCE,
            "${Libre3LogMarkers.SESSION}: could not read the sensor store, ${t.message}",
            t,
        )
        null
    }

    private fun slotInput(
        kind: Libre3SlotKind,
        warmup: Libre3WarmupState,
        sessionUp: Boolean,
        identity: Libre3SensorIdentity?,
    ) = Libre3SlotInput(
        kind = kind,
        phase = warmup.phase,
        sessionUp = sessionUp,
        serial = identity?.serialNumber,
        mac = identity?.bleAddress,
        message = warmup.message,
        remainingMs = warmup.remainingMs,
        endsAtEpochMs = warmup.endsAtEpochMs,
        activatedAtMs = identity?.activatedAtMs ?: 0L,
        wearDurationMinutes = identity?.wearDurationMinutes,
    )
}
