package app.aaps.plugins.source

import app.aaps.core.interfaces.source.SensorSlot

/**
 * What to do after one NFC scan.
 *
 * A stored current sensor resets ingest even while the plugin is off, and connects only while
 * it is on. A pre-soak scan does not reset that ingest. One call, so a later epoch guard is
 * not run twice.
 */
object Libre3IosScanFollowUp {

    /**
     * A production scan resets ingest even while the plugin is off, so the next start accepts
     * the new sensor. Bluetooth starts only while the plugin is on.
     */
    fun onStoredSensor(
        pluginStarted: Boolean,
        outcome: Libre3NfcScanOutcome,
        resetIngest: () -> Unit,
        reconnect: () -> Unit,
    ) {
        if (outcome !is Libre3NfcScanOutcome.Stored) return
        resetIngest()
        if (pluginStarted) reconnect()
    }

    /**
     * A pre-soak scan must not reset the sensor that feeds the loop. It connects only while
     * the plugin is on.
     */
    fun onStoredStaging(
        pluginStarted: Boolean,
        outcome: Libre3NfcScanOutcome,
        sameAsProduction: Boolean,
        reconnectStaging: () -> Unit,
    ) {
        if (!pluginStarted || sameAsProduction || outcome !is Libre3NfcScanOutcome.Stored) return
        reconnectStaging()
    }
}

/** What the screen says instead of a plain success. Null means the usual stored or failed line. */
enum class Libre3ScanAside {
    /** Production scan, plugin off. The sensor is saved. */
    SENSOR_SAVED,

    /** Pre-soak scan, plugin off. */
    PLUGIN_STOPPED,

    /** Pre-soak scan of the sensor that already feeds the loop. */
    STAGING_IS_PRODUCTION,
}

/**
 * Android shows a sentence when the scan is stored but the sensor is not started, and when a
 * pre-soak is the sensor that already feeds the loop. A stopped plugin is checked first.
 */
fun libre3ScanAside(
    slot: SensorSlot,
    pluginStarted: Boolean,
    stored: Boolean,
    sameAsProduction: Boolean,
): Libre3ScanAside? {
    if (!stored) return null
    if (slot == SensorSlot.STAGING && !pluginStarted) return Libre3ScanAside.PLUGIN_STOPPED
    if (slot == SensorSlot.STAGING && sameAsProduction) return Libre3ScanAside.STAGING_IS_PRODUCTION
    if (slot == SensorSlot.PRODUCTION && !pluginStarted) return Libre3ScanAside.SENSOR_SAVED
    return null
}

/** Serial or Bluetooth address, the same pair Android uses after the scan. */
fun libre3SameSensor(storedSerial: String?, storedMac: String?, serial: String?, mac: String?): Boolean =
    sameText(storedSerial, serial) || sameText(storedMac, mac)

/**
 * True when [serial] is the sensor already stored in the other slot.
 *
 * Compared the same way as Android: the text must be present on both sides, and case does not
 * matter. An empty other slot does not block the scan.
 */
fun libre3HeldByOtherSlot(serial: String, otherSerial: String?): Boolean =
    libre3SameSensor(otherSerial, null, serial, null)

private fun sameText(stored: String?, other: String?): Boolean {
    val left = stored?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val right = other?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return left.equals(right, ignoreCase = true)
}

/**
 * When the iPhone host may open a Bluetooth session, and when a lease ending should ask again.
 *
 * A missing pairing table, a missing sensor, or a plugin that is not started all refuse.
 * Refusing is the safe answer: a connect that cannot pair would look like a silent sensor.
 */
object Libre3IosStartPolicy {

    /**
     * @param tablesBlockedReason the text from `Libre3CgmDrivers.realDriverBlockedReason`, or null
     *   when the pairing files are present.
     */
    fun mayConnect(pluginStarted: Boolean, tablesBlockedReason: String?, hasStoredSensor: Boolean): Boolean =
        pluginStarted && tablesBlockedReason == null && hasStoredSensor

    /**
     * True only when a radio lease has just ended and the session is down.
     *
     * The first value of the lease flow is the state as it already is. Reacting to that would ask
     * for a second session at start. A lease that is still held does not ask either.
     */
    fun reconnectAfterLease(wasLentOut: Boolean, lentOutNow: Boolean, sessionUp: Boolean): Boolean =
        wasLentOut && !lentOutNow && !sessionUp
}
