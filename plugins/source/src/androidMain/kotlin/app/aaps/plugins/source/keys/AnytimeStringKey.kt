package app.aaps.plugins.source.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.R

enum class AnytimeStringKey(
    override val key: String,
    override val defaultValue: String,
    private val titleResId: Int,
    private val summaryResId: Int? = null,
    override val isPassword: Boolean = false,
    override val isPin: Boolean = false,
    override val defaultedBySM: Boolean = false,
    override val showInApsMode: Boolean = false,
    override val showInNsClientMode: Boolean = false,
    override val showInPumpControlMode: Boolean = false,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = true,
    override val exportable: Boolean = false,
) : StringPreferenceKey {

    SensorId(
        key = "anytime_sensor_id",
        defaultValue = "",
        titleResId = R.string.anytime_sensor_label,
        exportable = true,
    ),
    QrCode(
        key = "anytime_qr_code",
        defaultValue = "",
        titleResId = R.string.anytime_qr_label,
        exportable = false,
    ),
    CalibrationBg(
        key = "anytime_calibration_bg",
        defaultValue = "",
        titleResId = R.string.anytime_calibrate_label,
        exportable = false,
    ),
    ;

    override val title: TextRef = TextRef.AndroidRes(titleResId)
    override val summary: TextRef? = summaryResId?.let { TextRef.AndroidRes(it) }
}