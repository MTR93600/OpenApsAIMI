package app.aaps.plugins.source.keys

import app.aaps.core.keys.UnitType
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.SourceStrings

enum class Libre3IntKey(
    override val key: String,
    override val defaultValue: Int,
    override val min: Int,
    override val max: Int,
    override val title: TextRef,
    override val dependency: BooleanPreferenceKey? = null,
    override val unitType: UnitType = UnitType.NONE,
    override val exportable: Boolean = true,
) : IntPreferenceKey {

    /**
     * Hours after the NFC activation before [Libre3BooleanKey.AutoPromote] switches the sensor.
     *
     * Provenance: ref `Libre3IntKey.AutoPromoteHours` at `a88a0e588c`.
     */
    AutoPromoteHours(
        key = "libre3_staging_auto_promote_hours",
        defaultValue = 10,
        min = 6,
        max = 24,
        title = SourceStrings.staging_auto_promote_hours_title,
        dependency = Libre3BooleanKey.AutoPromote,
        unitType = UnitType.HOURS,
    ),
    ;
}
