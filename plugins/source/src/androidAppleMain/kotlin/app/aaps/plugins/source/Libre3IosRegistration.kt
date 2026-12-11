package app.aaps.plugins.source

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcPluginByoda

/**
 * The plugin list entry for Libre 3 on iPhone.
 *
 * ## Gate
 *
 * [PluginDescription.setDefault] is called with false. A fresh install does not select this
 * source. [PluginDescription.enforcements] stays empty, so nothing locks the switch, and
 * [PluginDescription.showInList] stays true, so the person can opt in. ADR G1 says nothing is
 * on by default on iOS until a real sensor has been proven, and this build has no such proof.
 *
 * [caution] is the description the person reads in the place they switch the plugin on.
 * `Libre3IosPlatform` is not built here. Bluetooth waits until the plugin actually starts.
 *
 * The icon is the same one the Android Libre 3 plugin uses.
 */
internal fun libre3IosPluginDescription(
    caution: TextRef,
    content: (PluginBase) -> Any,
): PluginDescription = PluginDescription()
    .mainType(PluginType.BGSOURCE)
    .composeContent(content)
    .icon(IcPluginByoda)
    .pluginName(SourceStrings.libre3_native)
    .preferencesVisibleInSimpleMode(false)
    .setDefault(false)
    .description(caution)
