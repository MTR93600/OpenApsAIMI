package app.aaps.plugins.source.keys

import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.core.keys.interfaces.StringValidator
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.SourceStrings

/**
 * The transmitter id the person types. It is not exported: it belongs to the transmitter on this
 * phone, and another phone must be paired on its own.
 */
enum class DexcomG6StringKey(
    override val key: String,
    override val defaultValue: String,
    override val title: TextRef,
    override val summary: TextRef? = null,
    override val isPassword: Boolean = false,
    override val isPin: Boolean = false,
    override val exportable: Boolean = false,
    override val validator: StringValidator = StringValidator.NONE,
) : StringPreferenceKey {

    TransmitterId(
        key = "dexcom_g6_transmitter_id",
        defaultValue = "",
        title = SourceStrings.dexcom_g6_transmitter_id,
        summary = SourceStrings.dexcom_g6_transmitter_id_summary,
        validator = StringValidator.regex("^[0-9A-Za-z]{6}$", "Enter 6 letters or digits"),
    ),
}
