package app.aaps.plugins.libre3.parse

import app.aaps.plugins.libre3.gatt.Libre3BluetoothUuids

/**
 * Short names for the sensor's channels, for text a person reads.
 *
 * A log line that says `0898177A-EF89-11E9-81B4-2A2AE2DBCCE4` tells a reader nothing, and a driver
 * log is read when something has gone wrong. These names are for the log and for reports only;
 * nothing matches on them.
 */
object Libre3ChannelNames {

    private val names: Map<String, String> = mapOf(
        Libre3BluetoothUuids.GLUCOSE_DATA to "glucose",
        Libre3BluetoothUuids.PATCH_STATUS to "status",
        Libre3BluetoothUuids.PATCH_CONTROL to "control",
        Libre3BluetoothUuids.HISTORIC_DATA to "history",
        Libre3BluetoothUuids.EVENT_LOG to "events",
        Libre3BluetoothUuids.CLINICAL_DATA to "clinical",
        Libre3BluetoothUuids.FACTORY_DATA to "factory",
        Libre3BluetoothUuids.SEC_CERT_DATA to "pairing cert",
        Libre3BluetoothUuids.SEC_CHALLENGE_DATA to "pairing challenge",
        Libre3BluetoothUuids.SEC_COMMAND_RESPONSE to "pairing answer",
    ).mapKeys { it.key.uppercase() }

    /** The short name of [channel], or the channel itself when it is not one we know. */
    fun of(channel: String): String = names[channel.uppercase()] ?: channel
}
