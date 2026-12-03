// Arquivo: plugins/source/src/androidMain/kotlin/app/aaps/plugins/source/keys/SibionicsStringKey.kt
package app.aaps.plugins.source.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.R

enum class SibionicsStringKey(
    override val key: String,
    override val defaultValue: String,
    private val titleResId: Int,
    override val isPassword: Boolean = false,
    override val isPin: Boolean = false,
    override val defaultedBySM: Boolean = false,
    override val showInApsMode: Boolean = false,
    override val showInNsClientMode: Boolean = false,
    override val showInPumpControlMode: Boolean = false,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = true,
    override val exportable: Boolean = true,
) : StringPreferenceKey {
    SensorId(
        key = "sibionics_native_sensor_id",
        defaultValue = "",
        titleResId = R.string.anytime_sensor_label,
    ),
    QrCode(
        key = "sibionics_native_qr_code",
        defaultValue = "",
        titleResId = R.string.anytime_qr_label,
        exportable = false,
    ),
    VariantId(
        key = "sibionics_native_variant_id",
        defaultValue = "SIBIONICS2",
        titleResId = R.string.anytime_sensor_label,
    );

    override val title: TextRef = TextRef.AndroidRes(titleResId)
    override val summary: TextRef? = null
}
