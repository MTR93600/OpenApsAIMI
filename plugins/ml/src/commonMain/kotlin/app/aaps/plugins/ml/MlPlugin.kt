// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Psychology
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.ml.compose.MlComposeContent
import app.aaps.plugins.ml.keys.MlBooleanKey
import app.aaps.plugins.ml.keys.MlLongKey
import app.aaps.plugins.ml.keys.MlStringKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * The AIMI ML plugin (docs/aimi-ml-plugin, spec 6). Off by default.
 * It records samples from the hosts that call [app.aaps.core.interfaces.aps.ml.MlSmbAdjuster]. Its
 * screen shows the collection progress of each host ([MlComposeContent]).
 *
 * With [MlBooleanKey.AimiInference] on, a VALUE model of the registry answers on the AIMI ticks
 * (spec 7). With [MlBooleanKey.SmbAdjustment] on, the RESIDUAL model the user turned on can change
 * the SMB of OpenAPS SMB a little (spec 6). A model in silent evaluation never changes a dose; only a
 * model the user turned on can.
 */
@Inject
@SingleIn(AppScope::class)
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(870)
class MlPlugin(
    aapsLogger: AAPSLogger,
    rh: TextResolver,
    preferences: Preferences,
    notificationManager: NotificationManager
) : PluginBaseWithPreferences(
    pluginDescription = PluginDescription()
        .mainType(PluginType.GENERAL)
        .icon(Icons.Default.Psychology)
        .pluginName(MlStrings.ml_plugin_name)
        .description(MlStrings.ml_plugin_description)
        .composeContent { MlComposeContent() },
    ownPreferences = MlBooleanKey.entries + MlStringKey.entries + MlLongKey.entries,
    aapsLogger = aapsLogger,
    rh = rh,
    preferences = preferences,
    notificationManager = notificationManager
) {

    /** True when the plugin is on and the user lets the AIMI model answer (spec 7 section 2.2). */
    fun isAimiInferenceOn(): Boolean = isEnabled() && preferences.get(MlBooleanKey.AimiInference)

    /** True when the plugin is on and the user lets the OpenAPS SMB model change the SMB (spec 6). */
    fun isSmbAdjustmentOn(): Boolean = isEnabled() && preferences.get(MlBooleanKey.SmbAdjustment)

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "aimi_ml_settings",
        title = MlStrings.ml_settings_title,
        items = listOf(MlBooleanKey.AimiInference, MlBooleanKey.AimiDirectTrial, MlBooleanKey.AimiTrialOutcomeStops, MlBooleanKey.SmbAdjustment),
    )
}
