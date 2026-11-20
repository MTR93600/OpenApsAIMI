// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Psychology
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.plugins.ml.compose.MlComposeContent
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * The AIMI ML plugin (docs/aimi-ml-plugin, spec 6). Off by default.
 * In this version it only records samples from the hosts that call [app.aaps.core.interfaces.aps.ml.MlSmbAdjuster];
 * it never changes a dose. Its screen shows the collection progress of each host ([MlComposeContent]).
 */
@Inject
@SingleIn(AppScope::class)
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(870)
class MlPlugin(
    aapsLogger: AAPSLogger,
    rh: TextResolver,
    notificationManager: NotificationManager
) : PluginBase(
    PluginDescription()
        .mainType(PluginType.GENERAL)
        .icon(Icons.Default.Psychology)
        .pluginName(MlStrings.ml_plugin_name)
        .description(MlStrings.ml_plugin_description)
        .composeContent { MlComposeContent() },
    aapsLogger, rh, notificationManager
)
