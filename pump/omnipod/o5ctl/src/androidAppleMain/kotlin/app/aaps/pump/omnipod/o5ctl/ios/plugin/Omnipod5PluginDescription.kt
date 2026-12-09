package app.aaps.pump.omnipod.o5ctl.ios.plugin

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcPluginOmnipod
import app.aaps.pump.omnipod.o5ctl.O5Strings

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
