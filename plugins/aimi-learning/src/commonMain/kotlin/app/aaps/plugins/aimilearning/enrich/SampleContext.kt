// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.enrich

import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.history.between

/** The context of a tick (spec 1 section 6.3). Same names as the stored context code. */
enum class SampleContext { POST_HYPO, MEAL_ANNOUNCED, HYPER_CORRECTION, UNANNOUNCED_RISE, NIGHT, OTHER }

/** Spec 1 section 6.3: the first rule that matches wins, in the order C1 to C6. */
object ContextClassifier {

    const val HYPO_MGDL = 70.0
    const val HYPO_LOOKBACK_MS = 60 * 60_000L
    const val MEAL_LOOKBACK_MS = 30 * 60_000L
    const val NO_CARBS_LOOKBACK_MS = 120 * 60_000L
    const val HYPER_MGDL = 180.0
    const val MAX_COB_FOR_CORRECTION_G = 0.5
    const val RISE_MGDL_PER_5MIN = 3.0
    const val NIGHT_END_HOUR = 6

    /**
     * Null only when the BG of the tick is not a number: then no rule can be applied.
     * [localHour] is the local hour of the tick, 0 to 23.
     */
    fun classify(
        history: TreatmentHistory,
        tickMs: Long,
        bgMgdl: Double,
        shortAvgDeltaMgdl5m: Double?,
        cobG: Double?,
        localHour: Int,
    ): SampleContext? {
        if (!bgMgdl.isFinite()) return null

        // C1: a reading under 70 in [tick - 60 min, tick], the tick itself included.
        val lowReading = history.glucose.between(tickMs - HYPO_LOOKBACK_MS, tickMs) { it.timestamp }.any { it.valueMgdl < HYPO_MGDL }
        if (bgMgdl < HYPO_MGDL || lowReading) return SampleContext.POST_HYPO

        // C2: carbs > 0 entered in [tick - 30 min, tick]. COB alone is not an announced meal.
        if (history.carbs.between(tickMs - MEAL_LOOKBACK_MS, tickMs) { it.timestamp }.any { it.amountG > 0.0 }) return SampleContext.MEAL_ANNOUNCED

        // An entry of 0 g is not a meal (spec 7 section 5), so it does not count as recent carbs.
        val noRecentCarbs = history.carbs.between(tickMs - NO_CARBS_LOOKBACK_MS, tickMs) { it.timestamp }.none { it.amountG > 0.0 }

        // C3: high BG, no carbs for 2 h, (almost) no COB.
        if (bgMgdl >= HYPER_MGDL && noRecentCarbs && (cobG == null || cobG <= MAX_COB_FOR_CORRECTION_G)) return SampleContext.HYPER_CORRECTION

        // C4: rising without carbs for 2 h. Unknown delta: the rule does not apply.
        if (shortAvgDeltaMgdl5m != null && shortAvgDeltaMgdl5m >= RISE_MGDL_PER_5MIN && noRecentCarbs) return SampleContext.UNANNOUNCED_RISE

        // C5: local hour in [0, 6).
        if (localHour in 0 until NIGHT_END_HOUR) return SampleContext.NIGHT

        return SampleContext.OTHER
    }
}
