package app.aaps.pump.omnipod.dashctl.ios.plugin

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.insulin.InsulinManager
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileRepository
import app.aaps.core.interfaces.pump.OmnipodDash
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcPluginOmnipod
import app.aaps.pump.omnipod.dashctl.DashStrings
import app.aaps.pump.omnipod.dashctl.ui.DashOverviewContent
import app.aaps.pump.omnipod.dashctl.ui.DashPodWizardModel
import app.aaps.pump.omnipod.dashctl.ui.DashPodWizardScreen
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import dev.zacsweers.metro.IntKey as MetroIntKey

/**
 * The Omnipod Dash pump plugin on iOS, the counterpart of Android `OmnipodDashPumpPlugin` and the
 * shape of `IosMedtrumPlugin`. It makes Omnipod Dash a pump the iPhone can choose in the config
 * builder. All of [Pump] goes to [IosDashDriverHost.pump] (the driver plus the answers Android gives
 * from its plugin). The plugin lifecycle is [DashFamilyIosPlugin], shared with the Omnipod 5 plugin.
 *
 * ## What it offers (phase 5, P3)
 *
 * The queue drives a running pod: bolus, temp basal, basal program, status, and the queue commands of
 * Android (silence alerts, resume, deactivate, alert settings, test beep, disable suspend alerts, time
 * change). `PumpSync` is written as Android writes it ([DashPumpSyncRecorder]), and the notices, the
 * status checker and the checks after each command are Android's ([DashPluginRules]).
 *
 * The pump screen ([DashOverviewContent], built when it is opened) shows the pod and has the buttons
 * of Android Dash; "Activate Pod" and "Deactivate Pod" open the wizard ([DashPodWizardScreen] over
 * [DashPodWizardModel]), which calls the pod through [IosDashDriverHost.wizardPod]. With no running
 * pod [isInitialized] is false, so the loop does not run on this pump, and the status checker writes
 * the zero temp basal of Android, so no basal is counted while no pod gives it. It is [OmnipodDash],
 * as Android, so the shared setup wizard lets the user pass its pump screen with no pod yet.
 *
 * ## Keys and buckets
 *
 * `@MetroIntKey(1080)` is the number of the Android `OmnipodDashPumpPlugin`, so both platforms order
 * Dash in the same place. They never meet: this file is in iosMain of `:pump:omnipod:dashctl`, which
 * the Android app does not use. `@PumpDriver`, as on Android and as `IosMedtrumPlugin`:
 * `IosAppStartup` merges this bucket only when `config.PUMPDRIVERS`.
 *
 * Only the master app offers this plugin, and there it drives the pod itself. The follower app
 * (AAPSClient) has no pump drivers.
 */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@PumpDriver
@MetroIntKey(1080)
@SingleIn(AppScope::class)
@Inject
class IosOmnipodDashPlugin(
    aapsLogger: AAPSLogger,
    rh: TextResolver,
    preferences: Preferences,
    commandQueue: CommandQueue,
    notificationManager: NotificationManager,
    host: IosDashDriverHost,
    // Providers: only the pump screen and the wizard need these, and only when they are opened.
    profileFunction: () -> ProfileFunction,
    profileRepository: () -> ProfileRepository,
    insulinManager: () -> InsulinManager,
    persistenceLayer: () -> PersistenceLayer,
    pumpSync: () -> PumpSync,
    rxBus: () -> RxBus,
    dateUtil: () -> DateUtil,
    concentrationHelper: () -> ConcentrationHelper,
) : DashFamilyIosPlugin(
    // The pump screen. Built when it is opened, so building the plugin builds no UI.
    pluginDescription = omnipodDashIosPluginDescription().composeContent { plugin -> dashFamilyOverview(plugin) },
    aapsLogger = aapsLogger,
    rh = rh,
    preferences = preferences,
    commandQueue = commandQueue,
    notificationManager = notificationManager,
    host = host,
    profileFunction = profileFunction,
    profileRepository = profileRepository,
    insulinManager = insulinManager,
    persistenceLayer = persistenceLayer,
    pumpSync = pumpSync,
    rxBus = rxBus,
    dateUtil = dateUtil,
    concentrationHelper = concentrationHelper,
    pluginName = OMNIPOD_DASH_IOS_PLUGIN_NAME,
    caution = DashStrings.omnipod_dash_ios_caution,
    source = Sources.OmnipodDash,
), OmnipodDash

/** The pump brand, so it is not translated (as Android `omnipod_dash_name`, which no locale changes). */
const val OMNIPOD_DASH_IOS_PLUGIN_NAME: String = "Omnipod Dash"

/**
 * What the plugin tells the rest of the app about itself: a pump named "Omnipod Dash", with the icon
 * and the description of Android Dash. The caution that the driver is new on the iPhone is on the
 * pump screen ([DashStrings.omnipod_dash_ios_caution]).
 *
 * A function, so a test can read it without building the plugin and the radio behind it.
 */
fun omnipodDashIosPluginDescription(): PluginDescription = PluginDescription()
    .mainType(PluginType.PUMP)
    .icon(IcPluginOmnipod)
    .pluginName(TextRef.Literal(OMNIPOD_DASH_IOS_PLUGIN_NAME))
    .description(DashStrings.omnipod_dash_pump_description)
