package app.aaps.plugins.source

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.ui.compose.icons.IcPluginByoda

/**
 * Order in the plugin list. BYODA is 440, ONE+ is 446, Libre 3 is 447.
 * This sits with the other Dexcom sources and does not take one of those keys.
 */
const val DEXCOM_G6_PLUGIN_ORDER: Int = 445

/**
 * The plugin description shared by Android and iPhone.
 *
 * [PluginDescription.defaultPlugin] stays false. The driver has not been checked on a real
 * transmitter, so a fresh install must not select it.
 */
fun dexcomG6Description(): PluginDescription = PluginDescription()
    .mainType(PluginType.BGSOURCE)
    .icon(IcPluginByoda)
    .pluginName(SourceStrings.dexcom_g6_native)
    .description(SourceStrings.description_source_dexcom_g6_native)
    .setDefault(false)
