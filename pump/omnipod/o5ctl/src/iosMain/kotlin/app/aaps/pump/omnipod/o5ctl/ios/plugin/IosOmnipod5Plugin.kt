package app.aaps.pump.omnipod.o5ctl.ios.plugin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.insulin.InsulinManager
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileRepository
import app.aaps.core.interfaces.pump.OmnipodDash
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcPluginOmnipod
import app.aaps.pump.omnipod.dashctl.ios.plugin.DashFamilyIosPlugin
import app.aaps.pump.omnipod.dashctl.ios.plugin.dashFamilyOverview
import app.aaps.pump.omnipod.dashctl.ui.DashExtraScreen
import app.aaps.pump.omnipod.o5ctl.O5Strings
import app.aaps.pump.omnipod.o5ctl.ui.O5CertificateBridge
import app.aaps.pump.omnipod.o5ctl.ui.O5CertificateFilePicker
import app.aaps.pump.omnipod.o5ctl.ui.O5CertificateImportPage
import app.aaps.pump.omnipod.o5ctl.ui.O5CertificateStoreScreen
import app.aaps.pump.omnipod.o5ctl.ui.O5CertificateWebView
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import dev.zacsweers.metro.IntKey as MetroIntKey

/**
 * The Omnipod 5 pump plugin on iOS. It makes Omnipod 5 a pump the iPhone can choose in the config
 * builder.
 *
 * It is the iOS Dash plugin ([DashFamilyIosPlugin]: the pump screen, the activation and
 * deactivation wizard, the settings, the status checker, the queue commands, `PumpSync` written as
 * Android Dash writes it) on the O5 driver host ([IosO5DriverHost]: O5 pump type, O5 pairing with a
 * certificate, signed insulin commands, AID setup, O5 bolus format). The pump screen has one more
 * management button, "Certificates" ([certificateScreen]): import a certificate by paste, from a
 * file or from the certificate web page, and see or remove the installed ones.
 *
 * ## Differences from milos/o5 `O5PumpPlugin`
 *
 * - The queue rules, notices, status checker and dose recovery are the ones of the iOS Dash plugin
 *   (owner decision Q3), not a port of `O5PumpPlugin`. The settings are the Dash settings, as
 *   upstream also offers the Dash keys.
 * - It is [OmnipodDash] (a marker, as the iOS Dash plugin), so the shared setup wizard lets the user
 *   pass its pump screen with no pod yet. Upstream `O5PumpPlugin` is not; on Android the user then
 *   chooses the pump in the config builder.
 * - No automatic time zone handling, as iOS Dash (`canHandleDST` false).
 * - The second pairing attempt after 3 s of upstream `pairNewPod` is not done: a failed part 1 is
 *   tried again from the wizard.
 *
 * `@MetroIntKey(1085)` is the number of the upstream Android `O5PumpPlugin`.
 *
 * Nothing here was tested with a real pod.
 */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@PumpDriver
@MetroIntKey(1085)
@SingleIn(AppScope::class)
@Inject
class IosOmnipod5Plugin(
    aapsLogger: AAPSLogger,
    rh: TextResolver,
    preferences: Preferences,
    commandQueue: CommandQueue,
    notificationManager: NotificationManager,
    private val o5Host: IosO5DriverHost,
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
    pluginDescription = omnipod5IosPluginDescription().composeContent { plugin -> dashFamilyOverview(plugin) },
    aapsLogger = aapsLogger,
    rh = rh,
    preferences = preferences,
    commandQueue = commandQueue,
    notificationManager = notificationManager,
    host = o5Host,
    profileFunction = profileFunction,
    profileRepository = profileRepository,
    insulinManager = insulinManager,
    persistenceLayer = persistenceLayer,
    pumpSync = pumpSync,
    rxBus = rxBus,
    dateUtil = dateUtil,
    concentrationHelper = concentrationHelper,
    pluginName = OMNIPOD_5_IOS_PLUGIN_NAME,
    caution = null, // tested with a real pod on 2026-12-05: the "not tested yet" banner is gone
    source = Sources.Omnipod5,
), OmnipodDash {

    override fun extraScreens(): List<DashExtraScreen> =
        listOf(DashExtraScreen(label = O5Strings.omnipod_5_certificates) { CertificateScreen() })

    /**
     * The certificate screen: the store screen, and the certificate web page in its place when the
     * user opens it. The file picker is the iOS Files app.
     */
    @Composable
    private fun CertificateScreen() {
        val model = remember { o5Host.newCredentialImportModel() }
        var showWebPage by remember { mutableStateOf(false) }
        if (showWebPage) {
            O5CertificateImportPage(
                url = O5CertificateBridge.START_URL,
                page = { url, onMessage, onError, modifier -> O5CertificateWebView(url, onMessage, onError, modifier) },
                onImportCredential = model::importFromWebMessage,
                onImported = { showWebPage = false },
                onFailed = { error -> aapsLogger.warn(LTag.PUMP, "O5 certificate web page failed: $error") },
            )
            return
        }
        val picker = remember {
            O5CertificateFilePicker(
                onText = { text -> model.importFromWebMessage(text) },
                onFailure = { model.importError(IllegalStateException(rh.gs(O5Strings.omnipod_5_certificate_file_not_read))) },
            )
        }
        O5CertificateStoreScreen(
            model = model,
            onPickFile = picker::show,
            onOpenWebPage = { showWebPage = true },
        )
    }

    /**
     * Reads the stored certificates first, so a pairing or a signed command after a restart finds
     * its certificate, then starts the plugin as the Dash plugin does.
     */
    override suspend fun onStart() {
        try {
            o5Host.loadCertificates()
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMP, "O5: the stored certificates could not be read", e)
        }
        super.onStart()
    }
}

/** The pump brand, so it is not translated (as upstream `omnipod_5_name`). */
const val OMNIPOD_5_IOS_PLUGIN_NAME: String = "Omnipod 5"

/**
 * What the plugin tells the rest of the app about itself: a pump named "Omnipod 5", with the Omnipod
 * icon and the upstream description.
 */
fun omnipod5IosPluginDescription(): PluginDescription = PluginDescription()
    .mainType(PluginType.PUMP)
    .icon(IcPluginOmnipod)
    .pluginName(TextRef.Literal(OMNIPOD_5_IOS_PLUGIN_NAME))
    .description(O5Strings.omnipod_5_pump_description)
