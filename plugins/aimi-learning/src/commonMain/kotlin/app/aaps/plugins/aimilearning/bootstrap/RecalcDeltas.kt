// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.between

/** The three deltas of a tick, in mg/dL per 5 min. A null delta is unknown. */
data class Deltas(val delta: Double?, val shortAvgDelta: Double?, val longAvgDelta: Double?)

/**
 * `RECALC_DELTAS_V1` (spec 1 section 3.4): the deltas of a tick computed again from the stored CGM
 * readings, when the run has no stored glucose status. Same formula as `DeltaCalculator`, but on the
 * stored raw values, not on the smoothed series the loop used: close, not equal.
 */
object RecalcDeltas {

    private const val MINUTE_MS = 60_000L

    /** The reference reading must be in [tick - 2.5 min, tick]. */
    const val REFERENCE_MAX_AGE_MS = 150_000L

    /** Readings at or under this value are not used (spec 1 section 3.4: value > 39). */
    const val MIN_VALUE_MGDL = 39.0

    /**
     * [glucose] must be sorted by time (the order of `TreatmentHistory.glucose`).
     * All three null when there is no reference reading or no older reading to compare with.
     */
    fun compute(glucose: List<GlucoseEntry>, tickMs: Long): Deltas {
        val none = Deltas(null, null, null)
        val usable = glucose.between(tickMs - REFERENCE_MAX_AGE_MS - 43 * MINUTE_MS, tickMs) { it.timestamp }
            .filter { it.valueMgdl > MIN_VALUE_MGDL && it.valueMgdl.isFinite() }
        val reference = usable.lastOrNull { it.timestamp >= tickMs - REFERENCE_MAX_AGE_MS } ?: return none
        val last = mutableListOf<Double>()
        val short = mutableListOf<Double>()
        val long = mutableListOf<Double>()
        for (reading in usable) {
            if (reading.timestamp >= reference.timestamp) continue
            val minutesAgo = (reference.timestamp - reading.timestamp).toDouble() / MINUTE_MS
            // Same buckets as DeltaCalculator: up to 2.5 min is too recent, 17.5 min goes in both short and long.
            if (minutesAgo < 2.5 || minutesAgo > 42.5) continue
            val avgDelta = (reference.valueMgdl - reading.valueMgdl) / minutesAgo * 5.0
            if (minutesAgo <= 7.5) last += avgDelta
            if (minutesAgo <= 17.5) short += avgDelta
            if (minutesAgo >= 17.5) long += avgDelta
        }
        if (last.isEmpty() && short.isEmpty() && long.isEmpty()) return none
        val shortAvg = short.averageOrNull()
        return Deltas(
            delta = last.averageOrNull() ?: shortAvg,
            shortAvgDelta = shortAvg,
            longAvgDelta = long.averageOrNull(),
        )
    }

    private fun List<Double>.averageOrNull(): Double? = if (isEmpty()) null else average()
}
