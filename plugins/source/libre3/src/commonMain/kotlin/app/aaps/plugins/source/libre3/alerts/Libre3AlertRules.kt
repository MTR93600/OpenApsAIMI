package app.aaps.plugins.source.libre3.alerts

import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.parse.Libre3PatchStatus
import app.aaps.plugins.source.libre3.parse.Libre3SensorError

/**
 * Which Libre 3 alerts are raised now (`_docs/CGM_DRIVER_ACCEPTANCE.md`, section A). Pure, so each rule has a test.
 *
 * - A fault code of the sensor is [Libre3AlertKind.SENSOR_ERROR]. A code this driver does not know counts only from the
 *   second health message in a row that has it, so one odd message does not ring the urgent alarm. A transmission
 *   problem often passes by itself and is no fault.
 * - An end that the sensor reports is [Libre3AlertKind.SENSOR_ENDED] when its life is over, else
 *   [Libre3AlertKind.SENSOR_ENDED_EARLY].
 * - The end of the life read over NFC is [Libre3AlertKind.SENSOR_ENDED]. A Libre 3 has no grace period.
 *   [Libre3AlertKind.SENSOR_ENDING] comes [ENDING_LEAD_MS] before it.
 * - A link that the sensor refuses is [Libre3AlertKind.PAIRING_LOST].
 *
 * Each [Wanted.raisedAt] comes from the sensor (its start, its life, the time of its message) or from the time the driver
 * first saw the problem, never from the time of the call (A4).
 */
internal object Libre3AlertRules {

    /** How long before the end of life "sensor ends soon" comes. */
    const val ENDING_LEAD_MS = 12L * 60 * 60_000L

    /** How many health messages in a row with a code this driver does not know make a fault. */
    const val UNKNOWN_ERRORS_TO_FAIL = 2

    private const val MINUTE_MS = 60_000L

    /** One alert that should be raised now. */
    data class Wanted(val kind: Libre3AlertKind, val raisedAt: Long, val endAtMs: Long? = null) {

        /** One alert of each kind at a time, for the one sensor in use. */
        val key: String get() = kind.id
    }

    /** What the health messages of the sensor say. */
    enum class Fault { ERROR, ENDED }

    /** A [fault], and the time it began. */
    data class SensorFault(val fault: Fault, val sinceMs: Long)

    /** What one health message says, before the rule for unknown codes. Null when it says nothing is wrong. */
    fun faultOf(status: Libre3PatchStatus): Fault? = when {
        status.sensorError == Libre3SensorError.INSERTION_FAILURE -> Fault.ERROR
        status.sensorError == Libre3SensorError.EXPIRED ||
            status.sensorError == Libre3SensorError.TERMINATED ||
            status.patchState.isTerminated ||
            status.patchState.isExpiredOrError                    -> Fault.ENDED

        status.sensorError == Libre3SensorError.UNKNOWN           -> Fault.ERROR
        else                                                      -> null
    }

    /** The time of [status] on the sensor's clock, or [seenAtMs] when the start of the sensor is not known. */
    fun timeOf(status: Libre3PatchStatus, identity: Libre3SensorIdentity, seenAtMs: Long): Long =
        identity.activatedAtMs.takeIf { it > 0 }?.let { it + status.currentLifeCount * MINUTE_MS } ?: seenAtMs

    /** The end of the life read over NFC, or null when the start or the life is not known. */
    fun endOfLifeMs(identity: Libre3SensorIdentity): Long? =
        if (identity.activatedAtMs > 0 && identity.wearDurationMinutes > 0) identity.activatedAtMs + identity.wearDurationMinutes * MINUTE_MS else null

    /**
     * @param fault what the health messages say, or null
     * @param pairingLostSinceMs since when the link waits for a new NFC scan, or null
     */
    fun wanted(identity: Libre3SensorIdentity?, fault: SensorFault?, pairingLostSinceMs: Long?, nowMs: Long): List<Wanted> {
        // No sensor: the driver shows that the user has to pair (CgmAttention), there is nothing to alert about.
        identity ?: return emptyList()
        val wanted = mutableListOf<Wanted>()
        pairingLostSinceMs?.let { wanted += Wanted(Libre3AlertKind.PAIRING_LOST, it) }
        val end = endOfLifeMs(identity)
        val lifeOver = end != null && nowMs >= end
        when (fault?.fault) {
            Fault.ERROR -> wanted += Wanted(Libre3AlertKind.SENSOR_ERROR, fault.sinceMs)
            Fault.ENDED -> wanted +=
                if (end != null && (lifeOver || fault.sinceMs >= end)) Wanted(Libre3AlertKind.SENSOR_ENDED, end, end)
                else Wanted(Libre3AlertKind.SENSOR_ENDED_EARLY, fault.sinceMs)

            null        -> Unit
        }
        if (end != null && fault?.fault != Fault.ENDED) {
            if (lifeOver) wanted += Wanted(Libre3AlertKind.SENSOR_ENDED, end, end)
            else if (nowMs >= end - ENDING_LEAD_MS) wanted += Wanted(Libre3AlertKind.SENSOR_ENDING, end - ENDING_LEAD_MS, end)
        }
        return wanted
    }

    /** The next time at which the clock alone changes [wanted], or null when it does not. */
    fun nextChangeMs(identity: Libre3SensorIdentity?, nowMs: Long): Long? {
        val end = identity?.let { endOfLifeMs(it) } ?: return null
        return listOf(end - ENDING_LEAD_MS, end).firstOrNull { it > nowMs }
    }
}
