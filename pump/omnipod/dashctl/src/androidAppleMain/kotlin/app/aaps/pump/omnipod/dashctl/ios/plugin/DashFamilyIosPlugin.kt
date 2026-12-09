package app.aaps.pump.omnipod.dashctl.ios.plugin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.insulin.InsulinManager
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileRepository
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.pump.KeepScreenOnEffect
import app.aaps.core.data.ue.Sources
import app.aaps.pump.omnipod.dashctl.ui.DashExtraScreen
import app.aaps.pump.omnipod.dashctl.ui.DashOverviewContent
import app.aaps.pump.omnipod.dashctl.ui.DashPodWizardModel
import app.aaps.pump.omnipod.dashctl.ui.DashPodWizardScreen
import app.aaps.pump.omnipod.dashctl.ui.DashWizardAppHost
import app.aaps.pump.omnipod.dashctl.ui.DashWizardRequest
import app.aaps.pump.omnipod.dashctl.ui.dashSettingsScreen
import app.aaps.core.keys.interfaces.PreferenceItem
import kotlin.time.Clock
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpPluginBase
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.collectResilient
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.omnipod.dashctl.keys.DashAlertBooleanKey
import app.aaps.pump.omnipod.dashctl.keys.DashAlertIntKey
import app.aaps.pump.omnipod.dashctl.keys.DashBeepKey
import app.aaps.pump.omnipod.dashctl.keys.DashSoundKey
import app.aaps.pump.omnipod.dashctl.queue.command.CommandUpdateAlertConfiguration
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import platform.Foundation.NSNotificationCenter
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.darwin.NSObjectProtocol

/**
 * The iOS pump plugin of an Omnipod pod this module drives, built on one [DashFamilyDriverHost]: the
 * plugin lifecycle, the pump screen with its wizards, the settings, the status checker and the alert
 * settings sent to the pod. Everything about therapy is in the host. [IosOmnipodDashPlugin] describes
 * what it does; the Omnipod 5 plugin (`:pump:omnipod:o5ctl`) is the same plugin on an O5 host, with
 * its own name, caution, user entry source and extra screens (the certificates).
 */
abstract class DashFamilyIosPlugin(
    pluginDescription: PluginDescription,
    aapsLogger: AAPSLogger,
    override val rh: TextResolver,
    preferences: Preferences,
    commandQueue: CommandQueue,
    notificationManager: NotificationManager,
    private val host: DashFamilyDriverHost,
    private val profileFunction: () -> ProfileFunction,
    private val profileRepository: () -> ProfileRepository,
    private val insulinManager: () -> InsulinManager,
    private val persistenceLayer: () -> PersistenceLayer,
    private val pumpSync: () -> PumpSync,
    private val rxBus: () -> RxBus,
    private val dateUtil: () -> DateUtil,
    private val concentrationHelper: () -> ConcentrationHelper,
    /** The pump brand, not translated. */
    private val pluginName: String,
    /** The caution in the banner of the pump screen while no command runs; null shows none. */
    private val caution: TextRef?,
    /** The source of the profile and insulin switches of the wizard. */
    private val source: Sources,
) : PumpPluginBase(
    pluginDescription = pluginDescription,
    ownPreferences = DashBeepKey.entries + DashAlertBooleanKey.entries + DashAlertIntKey.entries + DashSoundKey.entries,
    aapsLogger = aapsLogger,
    rh = rh,
    preferences = preferences,
    commandQueue = commandQueue,
    notificationManager = notificationManager
), Pump by host.pump {

    /** More screens of the pump screen, each opened by a management button. None for Dash. */
    protected open fun extraScreens(): List<DashExtraScreen> = emptyList()


    /**
     * The settings screen of Android Dash: beeps, pod alerts and notification sounds, with the same
     * keys and defaults ([dashSettingsScreen]). A changed alert setting goes to the pod through the
     * queue ([onStart]); the beeps and sounds are read again for each command and notice.
     */
    override fun getPreferenceScreenContent(): PreferenceItem =
        dashSettingsScreen(title = TextRef.Literal(pluginName), icon = pluginDescription.icon)

    /** The pump screen: the pod, its buttons, and the wizards. */
    fun overviewContent(): DashOverviewContent = DashOverviewContent(
        stateManager = host.stateManager,
        commandQueue = commandQueue,
        rxBus = rxBus(),
        rh = rh,
        format = IosDashOverviewFormat(dateUtil(), concentrationHelper(), rh),
        caution = caution,
        title = pluginName,
        now = { Clock.System.now().toEpochMilliseconds() },
        wizard = { request, setToolbarConfig, onClose -> PodWizard(request, setToolbarConfig, onClose) },
        discardPod = { host.discardPodFromScreen() },
        history = { host.history.recentRecords() },
        extraScreens = extraScreens(),
    )

    /**
     * One wizard per opened screen. Its work runs on [IosDashDriverHost.wizardScope], not on the scope
     * of the screen, so leaving the screen cannot stop a part in the middle or skip the records after
     * it. The toolbar is the wizard's while it shows (no back arrow), and the iPhone does not lock
     * during the wizard ([KeepScreenOnEffect], shared with Android).
     */
    @Composable
    private fun PodWizard(request: DashWizardRequest, setToolbarConfig: (ToolbarConfig) -> Unit, onClose: () -> Unit) {
        KeepScreenOnEffect()
        val model = remember(request) {
            DashPodWizardModel(
                pod = host.wizardPod,
                host = DashWizardAppHost(
                    profileFunction = profileFunction(),
                    profileRepository = profileRepository(),
                    insulinManager = insulinManager(),
                    persistenceLayer = persistenceLayer(),
                    pumpSync = pumpSync(),
                    preferences = preferences,
                    rh = rh,
                    rxBus = rxBus(),
                    dateUtil = dateUtil(),
                    source = source
                ),
                rh = rh,
                aapsLogger = aapsLogger,
                scope = host.wizardScope
            )
        }
        LaunchedEffect(model) {
            model.prepare()
            when (request) {
                is DashWizardRequest.Activation -> model.startActivation(request.type)
                DashWizardRequest.Deactivation  -> model.startDeactivation()
            }
        }
        DashPodWizardScreen(model = model, onClose = onClose, setToolbarConfig = setToolbarConfig)
    }

    /** The status checker of Android, while the plugin runs. */
    private var statusScope: CoroutineScope? = null

    /** See [onStart]: iOS tells when the Keychain can be read again after a restart. */
    private var protectedDataObserver: NSObjectProtocol? = null

    /**
     * Opens the radio once the plugin really runs, as `IosMedtrumPlugin`, and as Android `onStart`:
     * the status checker every minute, first after one minute ([DashPluginRules.statusCheck]), and a
     * changed alert setting sends the alerts to the pod through the queue
     * ([CommandUpdateAlertConfiguration]).
     */
    override suspend fun onStart() {
        super.onStart()
        aapsLogger.debug(LTag.PUMP, "$pluginName iOS plugin onStart()")
        host.openRadio()
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        statusScope = scope
        // When iOS started the app before the first unlock, the Keychain could not be read and every
        // pod command is refused. Read it again as soon as iOS says it can be read (the status checker
        // and every command also try again).
        protectedDataObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIApplicationProtectedDataDidBecomeAvailable, `object` = null, queue = null
        ) { _ -> scope.launch { host.rules.podStateKnown() } }
        scope.launch {
            while (isActive) {
                delay(STATUS_CHECK_INTERVAL_MS)
                try {
                    host.rules.statusCheck()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The next run tries again, as the Android handler posts the next run whatever happened.
                    aapsLogger.error(LTag.PUMP, "Dash status checker failed", e)
                }
            }
        }
        merge(
            preferences.observe(DashAlertBooleanKey.ExpirationReminder).drop(1).map {},
            preferences.observe(DashAlertIntKey.ExpirationReminderHours).drop(1).map {},
            preferences.observe(DashAlertBooleanKey.ExpirationAlarm).drop(1).map {},
            preferences.observe(DashAlertIntKey.ExpirationAlarmHours).drop(1).map {},
            preferences.observe(DashAlertBooleanKey.LowReservoirAlert).drop(1).map {},
            preferences.observe(DashAlertIntKey.LowReservoirAlertUnits).drop(1).map {},
        ).collectResilient(scope, aapsLogger, LTag.PUMP) { commandQueue.customCommand(CommandUpdateAlertConfiguration()) }
    }

    override suspend fun onStop() {
        aapsLogger.debug(LTag.PUMP, "$pluginName iOS plugin onStop()")
        statusScope?.cancel()
        statusScope = null
        protectedDataObserver?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        protectedDataObserver = null
        host.shutdown()
        super.onStop()
    }

    private companion object {

        /** Android `STATUS_CHECK_INTERVAL_MS`. */
        const val STATUS_CHECK_INTERVAL_MS = 60_000L
    }
}


/** The pump screen of a [DashFamilyIosPlugin], for `PluginDescription.composeContent`. */
fun dashFamilyOverview(plugin: Any): DashOverviewContent = (plugin as DashFamilyIosPlugin).overviewContent()
