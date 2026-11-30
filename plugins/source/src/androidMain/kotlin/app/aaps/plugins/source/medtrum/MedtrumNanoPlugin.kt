package app.aaps.plugins.source.medtrum

import android.Manifest
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PermissionGroup
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.source.AbstractBgSourcePlugin
import app.aaps.plugins.source.R
import app.aaps.plugins.source.compose.BgSourceComposeContent
import app.aaps.plugins.source.keys.MedtrumIntentKey
import app.aaps.plugins.source.keys.MedtrumStringKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(485)
@SingleIn(AppScope::class)
@Inject
class MedtrumNanoPlugin(
    rh: ResourceHelper,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    config: Config,
    private val context: Context,
    persistenceLayer: PersistenceLayer,
    rxBus: RxBus,
    notificationManager: NotificationManager,
) : AbstractBgSourcePlugin(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .composeContent { _ ->
            MedtrumReadingsComposeContent(
                title = rh.gs(R.string.medtrum),
            )
        }
        .icon(IcGenericCgm)
        .pluginName(TextRef.AndroidRes(R.string.medtrum))
        .preferencesVisibleInSimpleMode(false)
        .description(TextRef.AndroidRes(R.string.description_source_medtrum)),
    ownPreferences = MedtrumStringKey.entries + MedtrumIntentKey.entries,
    aapsLogger, rh, preferences, config, notificationManager
), BgSource {

    private var uiTick by mutableIntStateOf(0)

    private val bleManager = MedtrumBleManager(
        context = context,
        aapsLogger = aapsLogger,
        persistenceLayer = persistenceLayer,
        rxBus = rxBus,
        onStatusChanged = { uiTick++ },
    )

    override fun requiredPermissions(): List<PermissionGroup> = listOf(
        PermissionGroup(
            permissions = listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            ),
            rationaleTitle = TextRef.AndroidRes(R.string.medtrum_bt_permission_title),
            rationaleDescription = TextRef.AndroidRes(R.string.medtrum_bt_permission_description),
        )
    )

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "medtrum_settings",
        title = TextRef.AndroidRes(R.string.medtrum),
        summary = TextRef.AndroidRes(R.string.description_source_medtrum),
        items = MedtrumStringKey.entries + MedtrumIntentKey.entries,
        icon = pluginDescription.icon,
    )

    fun handlePreferenceAction(key: MedtrumIntentKey) {
        when (key) {
            MedtrumIntentKey.SaveAndConnect -> {
                val serialHex = preferences.get(MedtrumStringKey.SerialNumber).trim().uppercase()
                if (MedtrumPersistence.parseSerialNumber(serialHex) != null) {
                    preferences.put(MedtrumStringKey.SerialNumber, serialHex)
                    bleManager.start(serialHex)
                }
            }
            MedtrumIntentKey.Reconnect -> {
                bleManager.reconnect()
            }
            MedtrumIntentKey.StartSensor -> {
                bleManager.startNewSensor()
            }
            MedtrumIntentKey.Calibrate -> {
                val mgdl = preferences.get(MedtrumStringKey.CalibrationBg).trim().toIntOrNull()
                if (mgdl != null && mgdl in 20..600) {
                    bleManager.calibrate(mgdl)
                    preferences.put(MedtrumStringKey.CalibrationBg, "")
                }
            }
        }
        uiTick++
    }

    override suspend fun onStart() {
        super.onStart()
        val prefSerial = preferences.get(MedtrumStringKey.SerialNumber).trim().uppercase()
        val parsedPref = MedtrumPersistence.parseSerialNumber(prefSerial)
        val savedSerial = MedtrumPersistence.getSerialNumber(context)
        when {
            parsedPref != null -> bleManager.start(MedtrumPersistence.formatSerialHex(parsedPref))
            savedSerial > 0L -> bleManager.start(MedtrumPersistence.formatSerialHex(savedSerial))
        }
    }

    override suspend fun onStop() {
        super.onStop()
        bleManager.stop()
    }

    override fun hasSensorError(): Boolean = bleManager.authGaveUp || bleManager.deviceRejected
}

private class MedtrumReadingsComposeContent(
    private val title: String,
) : ComposablePluginContent {

    private val readingsContent = BgSourceComposeContent(title = title)

    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?
    ) {
        readingsContent.Render(setToolbarConfig, onNavigateBack, onSettings)
    }
}