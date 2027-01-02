package app.aaps.plugins.source.libre3

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.ue.LogSource
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PermissionGroup
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.pump.ble.BleCentral
import app.aaps.core.interfaces.pump.bluetoothPermissionGroup
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.BgSourceGroup
import app.aaps.core.interfaces.source.CgmAttention
import app.aaps.core.interfaces.source.CgmDriver
import app.aaps.core.interfaces.source.CgmSecondSensorSwitch
import app.aaps.core.interfaces.source.CgmSensorState
import app.aaps.core.interfaces.source.PromotionRejectReason
import app.aaps.core.interfaces.source.PromotionResult
import app.aaps.core.interfaces.source.SwitchPreview
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.core.ui.compose.pump.BleReadyCheck
import app.aaps.plugins.source.libre3.compose.IcPluginLibre3
import app.aaps.plugins.source.libre3.compose.Libre3ComposeContent
import app.aaps.plugins.source.libre3.di.Libre3EmulatorHost
import app.aaps.plugins.source.libre3.keys.Libre3BooleanKey
import app.aaps.plugins.source.libre3.keys.Libre3IntKey
import app.aaps.plugins.source.libre3.ports.Libre3Phone
import app.aaps.plugins.source.libre3.staging.Libre3SwitchTexts
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.StateFlow

/**
 * BG source that reads a FreeStyle Libre 3, Libre 3 Plus or Libre Select sensor directly: NFC to start the sensor or
 * take it over, then one value every minute over Bluetooth. No other app is needed.
 *
 * A sensor is calibrated in the factory, so it takes no calibration (`CalibrationMode.AAPS`, the default).
 */
@SingleIn(AppScope::class)
@Inject
class Libre3SourcePlugin(
    rh: TextResolver,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    notificationManager: NotificationManager,
    bleReadyCheck: BleReadyCheck,
    bleCentral: BleCentral,
    phone: Libre3Phone,
    emulatorHost: Libre3EmulatorHost,
    private val manager: Libre3Manager
) : PluginBaseWithPreferences(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .composeContent { _ -> Libre3ComposeContent(rh.gs(Libre3Strings.libre3_name), bleReadyCheck, emulatorHost.emulator?.central ?: bleCentral, phone) }
        .icon(IcPluginLibre3)
        .pluginName(Libre3Strings.libre3_name)
        .preferencesVisibleInSimpleMode(false)
        .description(Libre3Strings.libre3_description),
    ownPreferences = Libre3BooleanKey.entries + Libre3IntKey.entries,
    aapsLogger = aapsLogger, rh = rh, preferences = preferences, notificationManager = notificationManager
), CgmDriver, CgmSecondSensorSwitch {

    override val logSources: List<LogSource> = listOf(Libre3LogSource)

    override val sourceGroup = BgSourceGroup.DIRECT

    /** AAPS reads the sensor itself, so urgent low exists (`_docs/ALARMS.md`, decision 20). */
    override val attention: StateFlow<CgmAttention?> get() = manager.attention

    override suspend fun onStart() {
        manager.setActive(true)
    }

    override suspend fun onStop() {
        manager.setActive(false)
    }

    /** The sensor is linked but gives no reading that can be used, or it reported a fault or its end. */
    override fun hasSensorError(): Boolean = manager.hasSensorError()

    /** The sensor age limits follow it (acceptance B7: the source reports it, core decides). 0 while no sensor is known. */
    override val sensorLifetimeHours: StateFlow<Int> get() = manager.sensorLifetimeHours

    /** The warm-up and a problem of the sensor, for the overview. Lazy, so building the plugin does not read the store. */
    override val sensorState: StateFlow<CgmSensorState> by lazy { manager.sensorState }

    override fun requiredPermissions(): List<PermissionGroup> = listOfNotNull(bluetoothPermissionGroup())

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "bg_source_settings",
        title = pluginDescription.pluginName!!,
        items = listOf(Libre3BooleanKey.AutoSwitch, Libre3IntKey.AutoSwitchHours),
        icon = pluginDescription.icon
    )

    /** A second sensor that soaked first: the calibration in AAPS fits only the finger-sticks from its switch on. */
    override val calibrationSessionStart: Long? get() = manager.calibrationSessionStart

    override suspend fun promoteStagingToProduction(allowEarly: Boolean): PromotionResult = manager.promote(allowEarly)

    override suspend fun previewSwitch(): SwitchPreview {
        val offer = manager.switchOffer()
        return if (offer != null) SwitchPreview.Offered(offer, Libre3SwitchTexts.confirmation(offer, rh))
        // No offer: also the early switch is refused, and its reason is the one that the user waits for
        else SwitchPreview.Refused(manager.switchRefusal(allowEarly = true) ?: PromotionRejectReason.STAGING_NOT_SETTLED)
    }

    override fun switchResultText(result: PromotionResult): String = rh.gs(Libre3SwitchTexts.result(result))
}
