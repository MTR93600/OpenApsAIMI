// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.enrich

import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.history.lastIndexAtOrBefore

/** F16 (spec 1 section 3.3): minutes since the last carbs entry. */
object LastCarbAge {

    const val MAX_AGE_MS = 6 * 60 * 60_000L

    /**
     * Whole minutes (cut, not rounded) from the last carbs entry at or before [tickMs] to the tick.
     * Null when there is no entry in [tick - 6 h, tick]: no carbs is not "0 minutes".
     */
    fun minutes(history: TreatmentHistory, tickMs: Long): Int? {
        val i = history.carbs.lastIndexAtOrBefore(tickMs) { it.timestamp }
        if (i < 0) return null
        val ageMs = tickMs - history.carbs[i].timestamp
        if (ageMs > MAX_AGE_MS) return null
        return (ageMs / 60_000L).toInt()
    }
}
