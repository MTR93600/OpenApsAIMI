package app.aaps.plugins.source

/**
 * What to do after one NFC scan.
 *
 * A stored sensor while the plugin is already on must drop the old ingest marks and connect now.
 * Waiting for the next plugin start would keep refusing the new sensor's life counter. A scan
 * while the plugin is off only stores the sensor. The next start connects it.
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
        reconnectStaging: () -> Unit,
    ) {
        if (!pluginStarted || outcome !is Libre3NfcScanOutcome.Stored) return
        reconnectStaging()
    }
}

/**
 * True when [serial] is the sensor already stored in the other slot.
 *
 * Compared the same way as Android: the text must be present on both sides, and case does not
 * matter. An empty other slot does not block the scan.
 */
fun libre3HeldByOtherSlot(serial: String, otherSerial: String?): Boolean {
    val left = serial.trim()
    val right = otherSerial?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (left.isEmpty()) return false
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
