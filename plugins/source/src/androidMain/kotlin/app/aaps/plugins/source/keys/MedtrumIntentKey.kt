package app.aaps.plugins.source.keys

import app.aaps.core.keys.PreferenceType
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.IntentPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.R

enum class MedtrumIntentKey(
    override val key: String,
    private val titleResId: Int,
    private val summaryResId: Int? = null,
    override val preferenceType: PreferenceType = PreferenceType.CLICK,
    override val defaultedBySM: Boolean = false,
    override val showInApsMode: Boolean = true,
    override val showInNsClientMode: Boolean = true,
    override val showInPumpControlMode: Boolean = true,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = false,
    override val exportable: Boolean = false,
) : IntentPreferenceKey {

    Status(
        key = "medtrum_status_action",
        titleResId = R.string.medtrum,
        summaryResId = R.string.description_source_medtrum,
    ),
    SaveAndConnect(
        key = "medtrum_save_connect_action",
        titleResId = R.string.medtrum_save_connect,
    ),
    Reconnect(
        key = "medtrum_reconnect_action",
        titleResId = R.string.medtrum_reconnect,
    ),
    StartSensor(
        key = "medtrum_start_sensor_action",
        titleResId = R.string.medtrum_start_sensor,
    ),
    Calibrate(
        key = "medtrum_calibrate_action",
        titleResId = R.string.medtrum_send_calibration,
    ),
    ;

    override val title: TextRef = TextRef.AndroidRes(titleResId)
    override val summary: TextRef? = summaryResId?.let { TextRef.AndroidRes(it) }
}
