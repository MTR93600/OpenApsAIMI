package app.aaps.plugins.source.libre3.keys

import app.aaps.core.keys.interfaces.StringNonPreferenceKey

/**
 * The state of the Libre 3 driver in the AAPS preferences, not in a screen of settings.
 *
 * Exportable on purpose (decided 2027-01-01): a settings export holds the sensor in use, with its PIN and its pairing
 * key, so an import on another phone reconnects to the sensor without an NFC scan. The export file then holds these
 * secrets; AAPS encrypts it when a master password is set.
 */
enum class Libre3RuntimeKey(
    override val key: String,
    override val defaultValue: String
) : StringNonPreferenceKey {

    /** The sensor in use: its identity, PIN, pairing key, the receiver id of this phone and the marks of its readings. */
    SensorState("libre3_sensor_state_json", "{}"),

    /** The second sensor, in its pre-soak: the same as [SensorState], with no receiver id (that is the phone's). */
    StagingState("libre3_staging_state_json", "{}");

    override val exportable = true
}
