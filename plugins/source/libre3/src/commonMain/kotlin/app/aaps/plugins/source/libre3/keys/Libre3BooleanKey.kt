package app.aaps.plugins.source.libre3.keys

import app.aaps.core.keys.PreferenceType
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.libre3.Libre3Strings

enum class Libre3BooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    override val title: TextRef,
    override val summary: TextRef? = null,
    override val exportable: Boolean = true
) : BooleanPreferenceKey {

    /**
     * Takes the second sensor into use by itself, [Libre3IntKey.AutoSwitchHours] after its NFC scan, when its readings
     * are recent; and at once when the sensor in use has failed, ended or refuses this phone. The switch button still
     * works. Off by default: the switch drops the sensor in use, and the rest of its life is lost. The key is the one of
     * the earlier version of the driver, so the choice of the user stays.
     */
    AutoSwitch("libre3_staging_auto_promote", false, Libre3Strings.libre3_auto_switch_title, Libre3Strings.libre3_auto_switch_summary);

    override val preferenceType = PreferenceType.SWITCH
}
