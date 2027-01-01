package app.aaps.plugins.source.libre3.keys

import app.aaps.core.keys.UnitType
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.libre3.Libre3Strings

enum class Libre3IntKey(
    override val key: String,
    override val defaultValue: Int,
    override val min: Int,
    override val max: Int,
    override val title: TextRef,
    override val summary: TextRef?,
    override val unitType: UnitType = UnitType.NONE,
    override val dependency: BooleanPreferenceKey? = null,
) : IntPreferenceKey {

    /** Hours after the NFC scan of the second sensor before [Libre3BooleanKey.AutoSwitch] takes it into use. */
    AutoSwitchHours(
        key = "libre3_staging_auto_promote_hours",
        defaultValue = 10,
        min = 6,
        max = 24,
        title = Libre3Strings.libre3_auto_switch_hours_title,
        summary = Libre3Strings.libre3_auto_switch_hours_summary,
        unitType = UnitType.HOURS,
        dependency = Libre3BooleanKey.AutoSwitch
    )
}
