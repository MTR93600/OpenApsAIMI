// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.cap.AdjustmentCap
import app.aaps.plugins.aimilearning.history.GlucoseEntry

/**
 * One tick for the live hypo veto (spec 4 section 1 step 3).
 *
 * - [excessU]: what the model added on this tick, in U (see [HypoVetoRule.residualExcessU]).
 * - [lowestBgNext60MinMgdl]: the lowest CGM reading in `(t ; t + 60 min]`, null when there was none.
 * - [horizonComplete]: true when the 60 minutes after the tick are over. A tick whose horizon is
 *   not over is not counted at all.
 */
data class VetoTick(
    val tickMs: Long,
    val excessU: Double,
    val lowestBgNext60MinMgdl: Double?,
    val horizonComplete: Boolean,
)

/** The verdict of the hypo veto for a promotion. */
enum class HypoVetoVerdict {

    /** No veto event, and the set `H` is large enough (or the shadow long enough). */
    PASS,

    /** At least one veto event. The challenger is rejected (`HYPO_VETO_LIVE`). */
    VETO,

    /** No veto event yet, but too few ticks followed by a hypo to conclude. The model stays in shadow. */
    INCONCLUSIVE,
}

/**
 * The hypo veto of spec 4 section 1 step 3, with the change of spec 6 section 5.4 (the excess is
 * what the model adds). Pure, no I/O.
 */
object HypoVetoRule {

    /** Spec 4: a reading below this value, in mg/dL, makes a hypo. */
    const val HYPO_BG_MGDL = 70.0

    /** Spec 4: the horizon after the tick, in minutes. */
    const val HORIZON_MIN = 60

    /** [HORIZON_MIN] in milliseconds. */
    const val HORIZON_MS = HORIZON_MIN * 60_000L

    /** Spec 4: X = 0.02 U. An excess above this value on a tick of `H` is one veto event. */
    const val MAX_EXCESS_U = 0.02

    /**
     * Spec 4 step 3, empty set rule: the step is not concluded while `H` has fewer than this many
     * ticks, unless the shadow lasted [EMPTY_SET_SHADOW_DAYS].
     */
    const val MIN_HYPO_SET_TICKS = 10

    /** Spec 4 step 3, empty set rule: 28 days. */
    const val EMPTY_SET_SHADOW_DAYS = 28

    /**
     * The excess of a RESIDUAL model on one tick (spec 6 section 5.4): `excess = a(t)`, the raw
     * output [residualU] bounded to the stage 0 cap of the tick, `a(t) = clamp(r ; cap)` with
     * `cap = min(0.05 U ; 25 % of the baseline)` ([AdjustmentCap.stage0]). A baseline of 0 gives a
     * cap of 0, so an excess of 0.
     *
     * A null or not finite [baselineSmbU] is unknown: the largest stage 0 cap
     * ([AdjustmentCap.STAGE0_MAX_U]) is used, the reading that gives the larger excess, so the one
     * that rejects more. The host always sends a baseline (spec 6 rule A5), so this should not happen.
     */
    /**
     * Spec 7 D7-19, direct trial: the dose the trial would give, `clamp(B + r ; 0 ; maxSMB)`, minus the
     * [referenceSmbU] the host would propose without the model (AIMI: TFLite refined by
     * `neuralnetwork5`). Positive = the model asks for more insulin than the usual value. null when the
     * baseline or the reference is not known (the caller then uses [residualExcessU]).
     */
    fun directExcessU(residualU: Double, baselineSmbU: Double?, referenceSmbU: Double?, maxSmbU: Double?): Double? {
        val baseline = baselineSmbU?.takeIf { it.isFinite() } ?: return null
        val reference = referenceSmbU?.takeIf { it.isFinite() } ?: return null
        val top = maxSmbU?.takeIf { it.isFinite() && it >= 0.0 } ?: Double.MAX_VALUE
        return (baseline.coerceAtLeast(0.0) + residualU).coerceIn(0.0, top) - reference
    }

    fun residualExcessU(residualU: Double, baselineSmbU: Double?): Double {
        val baseline = baselineSmbU?.takeIf { it.isFinite() }
        val cap = if (baseline == null) AdjustmentCap.STAGE0_MAX_U else AdjustmentCap.stage0(baseline)
        return residualU.coerceIn(-cap, cap)
    }

    /**
     * The lowest reading in `(tickMs ; tickMs + 60 min]` of [sorted] (sorted by time), or null when
     * there is none. Used by both shadow evidence builders.
     */
    internal fun lowestReadingAfter(sorted: List<GlucoseEntry>, tickMs: Long): Double? {
        // First reading after the tick (binary search, the list is sorted by time).
        var low = 0
        var high = sorted.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (sorted[middle].timestamp <= tickMs) low = middle + 1 else high = middle
        }
        var lowest: Double? = null
        var i = low
        while (i < sorted.size && sorted[i].timestamp <= tickMs + HORIZON_MS) {
            val v = sorted[i].valueMgdl
            if (lowest == null || v < lowest) lowest = v
            i++
        }
        return lowest
    }

    /** True when [tick] belongs to the set `H`. */
    fun inHypoSet(tick: VetoTick): Boolean {
        val low = tick.lowestBgNext60MinMgdl ?: return false
        return tick.horizonComplete && low < HYPO_BG_MGDL
    }

    /**
     * True when [tick] is a veto event: in `H` and excess above [MAX_EXCESS_U]. A not finite
     * excess on a tick of `H` is also an event (the rule that rejects more).
     */
    fun isVetoEvent(tick: VetoTick): Boolean =
        inHypoSet(tick) && (!tick.excessU.isFinite() || tick.excessU > MAX_EXCESS_U)

    fun summarize(ticks: List<VetoTick>): HypoVetoSummary {
        var setTicks = 0
        var events = 0
        var maxExcess: Double? = null
        var worst: Long? = null
        for (t in ticks) {
            if (!inHypoSet(t)) continue
            setTicks++
            if (isVetoEvent(t)) events++
            val e = if (t.excessU.isFinite()) t.excessU else Double.POSITIVE_INFINITY
            if (maxExcess == null || e > maxExcess) {
                maxExcess = e
                worst = t.tickMs
            }
        }
        return HypoVetoSummary(hypoSetTicks = setTicks, vetoEvents = events, maxExcessU = maxExcess, worstTickMs = worst)
    }

    /**
     * The verdict for [summary] over a shadow of [shadowSpanMs].
     *
     * - any event: [HypoVetoVerdict.VETO];
     * - fewer than [MIN_HYPO_SET_TICKS] ticks in `H` and a shadow shorter than
     *   [EMPTY_SET_SHADOW_DAYS]: [HypoVetoVerdict.INCONCLUSIVE];
     * - else [HypoVetoVerdict.PASS].
     *
     * Spec 4 writes the empty set rule for the retrospective step and says the model "stays in
     * SHADOW" until `H` has 10 ticks or 28 more days of shadow passed. It is applied here to the
     * live shadow, and also to a set with 1 to 9 ticks: the reading that rejects more.
     */
    fun verdict(summary: HypoVetoSummary, shadowSpanMs: Long): HypoVetoVerdict = when {
        summary.vetoEvents > 0 -> HypoVetoVerdict.VETO
        summary.hypoSetTicks < MIN_HYPO_SET_TICKS && shadowSpanMs < EMPTY_SET_SHADOW_DAYS * DAY_MS -> HypoVetoVerdict.INCONCLUSIVE
        else -> HypoVetoVerdict.PASS
    }
}

/**
 * One reason why a challenger cannot be promoted to [ModelState.READY].
 *
 * [storedName] is the text written in `model_registry.json` (the decision detail of a model that
 * goes back to shadow) and in the detail of a refused promotion. It never changes, also when the
 * Kotlin name does. The VALUE block `NOT_BETTER_THAN_TFLITE` is gone with the VALUE head (spec 7
 * D7-18); an old file that holds that text is an obsolete VALUE registry and is not read as a model list.
 */
enum class PromotionBlock(val storedName: String) {

    /** The evidence does not cover at least [PromotionRule.MIN_SHADOW_DAYS] days. */
    SHADOW_TOO_SHORT("SHADOW_TOO_SHORT"),

    /** Fewer than [PromotionRule.MIN_PREDICTIONS] predictions. */
    TOO_FEW_PREDICTIONS("TOO_FEW_PREDICTIONS"),

    /** An error is NaN, infinite or below 0. */
    ERROR_NOT_VALID("ERROR_NOT_VALID"),

    /** The error of the training constant is 0, there is nothing to learn ([ResidualPromotionRule]). */
    NOTHING_TO_LEARN("NOTHING_TO_LEARN"),

    /** The MAE ratio is above [ResidualPromotionRule.MAX_ERROR_RATIO]. */
    MAE_RATIO_TOO_HIGH("MAE_RATIO_TOO_HIGH"),

    /** The RMSE ratio is above [ResidualPromotionRule.MAX_ERROR_RATIO]. */
    RMSE_RATIO_TOO_HIGH("RMSE_RATIO_TOO_HIGH"),

    /** At least one live hypo veto event. */
    HYPO_VETO("HYPO_VETO"),

    /** The hypo veto cannot conclude yet (see [HypoVetoRule.verdict]). */
    HYPO_VETO_INCONCLUSIVE("HYPO_VETO_INCONCLUSIVE"),

    /** A model was activated less than [PromotionRule.MIN_DAYS_BETWEEN_PROMOTIONS] days ago. */
    TOO_SOON_AFTER_LAST_ACTIVATION("TOO_SOON_AFTER_LAST_ACTIVATION"),
}

/**
 * The numbers of the promotion rule shared by every host (spec 7 section 2.2, with spec 6 section
 * 5 bis.2 and spec 4 section 2.3). The rule itself is [ResidualPromotionRule]: since spec 7 D7-18
 * every host takes RESIDUAL models, and the VALUE rule (model error against the error of the UAM model) is
 * gone with the VALUE head.
 */
object PromotionRule {

    /** Spec 7 section 2.2: at least 14 days of shadow. */
    const val MIN_SHADOW_DAYS = 14

    /** Spec 7 section 2.2: at least 4 000 predictions. */
    const val MIN_PREDICTIONS = 4_000

    /** Spec 4 section 2.3: at least 7 days between two promotions. */
    const val MIN_DAYS_BETWEEN_PROMOTIONS = 7
}

/** One day in milliseconds. */
internal const val DAY_MS = 24L * 60L * 60L * 1000L
