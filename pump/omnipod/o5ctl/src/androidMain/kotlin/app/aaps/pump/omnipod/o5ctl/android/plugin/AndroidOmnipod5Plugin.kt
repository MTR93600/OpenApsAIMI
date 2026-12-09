package app.aaps.pump.omnipod.o5ctl.android.plugin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.insulin.InsulinManager
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileRepository
import app.aaps.core.interfaces.pump.OmnipodDash
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.TextRefIdRegistry
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.omnipod.dashctl.DASH_STRINGS_OWNER
import app.aaps.pump.omnipod.dashctl.DashStringIds
import app.aaps.pump.omnipod.dashctl.ios.plugin.DashFamilyIosPlugin
import app.aaps.pump.omnipod.dashctl.ios.plugin.dashFamilyOverview
import app.aaps.pump.omnipod.dashctl.ui.DashExtraScreen
import app.aaps.pump.omnipod.o5ctl.O5StringIds
import app.aaps.pump.omnipod.o5ctl.O5Strings
import app.aaps.pump.omnipod.o5ctl.O5_STRINGS_OWNER
import app.aaps.pump.omnipod.o5ctl.ios.plugin.IosO5DriverHost
import app.aaps.pump.omnipod.o5ctl.ios.plugin.OMNIPOD_5_IOS_PLUGIN_NAME
import app.aaps.pump.omnipod.o5ctl.ios.plugin.omnipod5IosPluginDescription
import app.aaps.pump.omnipod.o5ctl.ui.AndroidO5CertificateWebView
import app.aaps.pump.omnipod.o5ctl.ui.O5CertificateBridge
import app.aaps.pump.omnipod.o5ctl.ui.O5CertificateImportPage
import app.aaps.pump.omnipod.o5ctl.ui.O5CertificateStoreScreen
import app.aaps.pump.omnipod.o5ctl.ui.rememberO5CertificateFilePicker
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import dev.zacsweers.metro.IntKey as MetroIntKey

/**
 * The Omnipod 5 pump plugin on Android. It makes Omnipod 5 a pump the user can choose in the config
 * builder.
 *
 * It is the same plugin as on the iPhone (`IosOmnipod5Plugin`): the shared Dash family plugin
 * ([DashFamilyIosPlugin]: the pump screen, the activation and deactivation wizard, the settings, the
 * status checker, the queue commands, `PumpSync`) on the shared O5 driver host ([IosO5DriverHost]: O5
 * pump type, O5 pairing with a certificate, signed insulin commands, AID setup, O5 bolus format). Only
 * the platform parts differ: the radio (`BluetoothGatt`, see `AndroidO5Platform`), the stores (the
 * Android Keystore), the certificate web page (a `WebView`) and the file picker (the system picker).
 *
 * On Android it lives beside the old Omnipod Dash driver (`:pump:omnipod:dash`), which stays the Dash
 * plugin there. They share the Dash settings keys (beeps, alerts, sounds), as upstream milos/o5 does;
 * only one pump is active at a time. The pod state of Omnipod 5 is its own (an encrypted file), never
 * the one of the Dash driver.
 *
 * It is [OmnipodDash] (a marker), as on the iPhone: the setup wizard then lets the user pass the pump
 * screen with no pod yet. The marker is read nowhere else.
 *
 * `@MetroIntKey(1085)` is the number of the upstream Android `O5PumpPlugin`, as on the iPhone.
 *
 * Nothing here was tested with a real pod on Android: the pump screen shows a caution until it is.
 */
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@PumpDriver
@MetroIntKey(1085)
@SingleIn(AppScope::class)
@Inject
class AndroidOmnipod5Plugin(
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
    caution = O5Strings.omnipod_5_android_caution,
    source = Sources.Omnipod5,
), OmnipodDash {

    init {
        // The Android ids of the texts of the two modules, so the screens show texts and not their
        // names. The iPhone registers the values instead (`registerDashStrings`, `registerO5Strings`,
        // done by the host). Neither module is in `StringOwnerModules`: the desktop does not link them.
        TextRefIdRegistry.register(DASH_STRINGS_OWNER) { name -> DashStringIds.idOf(name) }
        TextRefIdRegistry.register(O5_STRINGS_OWNER) { name -> O5StringIds.idOf(name) }
    }

    override fun extraScreens(): List<DashExtraScreen> =
        listOf(DashExtraScreen(label = O5Strings.omnipod_5_certificates) { CertificateScreen() })

    /**
     * The certificate screen: the store screen, and the certificate web page in its place when the
     * user opens it. The file picker is the system document picker.
     */
    @Composable
    private fun CertificateScreen() {
        val model = remember { o5Host.newCredentialImportModel() }
        var showWebPage by remember { mutableStateOf(false) }
        if (showWebPage) {
            O5CertificateImportPage(
                url = O5CertificateBridge.START_URL,
                page = { url, onMessage, onError, modifier -> AndroidO5CertificateWebView(url, onMessage, onError, modifier) },
                onImportCredential = model::importFromWebMessage,
                onImported = { showWebPage = false },
                onFailed = { error -> aapsLogger.warn(LTag.PUMP, "O5 certificate web page failed: $error") },
            )
            return
        }
        val pickFile = rememberO5CertificateFilePicker(
            onText = { text -> model.importFromWebMessage(text) },
            onFailure = { model.importError(IllegalStateException(rh.gs(O5Strings.omnipod_5_certificate_file_not_read))) },
        )
        O5CertificateStoreScreen(
            model = model,
            onPickFile = pickFile,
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
