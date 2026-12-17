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
 * [PluginDescription.setDefault] receives [defaultSource]. The iPhone host passes false, so a
 * fresh install does not select this source. [PluginDescription.enforcements] stays empty, so
 * nothing locks the switch, and [PluginDescription.showInList] stays true, so the person can opt
 * in. ADR G1 says nothing is on by default on iOS until a real sensor has been proven, and this
 * build has no such proof.
 *
 * [caution] is the description the person reads in the place they switch the plugin on.
 * `Libre3IosPlatform` is not built here. Bluetooth waits for a start that has the pairing files.
 *
 * The icon is the same one the Android Libre 3 plugin uses.
 */
internal fun libre3IosPluginDescription(
    caution: TextRef,
    defaultSource: Boolean,
    content: (PluginBase) -> Any,
): PluginDescription = PluginDescription()
    .mainType(PluginType.BGSOURCE)
    .composeContent(content)
    .icon(IcPluginByoda)
    .pluginName(SourceStrings.libre3_native)
    .preferencesVisibleInSimpleMode(false)
    .setDefault(defaultSource)
    .description(caution)
