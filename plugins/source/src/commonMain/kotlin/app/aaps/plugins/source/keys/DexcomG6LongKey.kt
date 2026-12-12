package app.aaps.plugins.source.keys

import app.aaps.core.keys.interfaces.LongNonPreferenceKey

enum class DexcomG6LongKey(
    override val key: String,
    override val defaultValue: Long,
    override val exportable: Boolean = true,
) : LongNonPreferenceKey {

    /**
     * Phone time of the sensor start whose `SENSOR_CHANGE` this plugin last wrote, 0 when none.
     * It keeps the event to one per sensor session. Not exported: it describes this phone's
     * database.
     */
    SensorChangeLoggedAt("dexcom_g6_sensor_change_logged_at", 0L, exportable = false),
}
