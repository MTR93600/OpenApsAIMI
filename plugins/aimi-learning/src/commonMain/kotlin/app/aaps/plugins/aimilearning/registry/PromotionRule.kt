// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import kotlin.math.max
import kotlin.math.min

/**
 * One tick for the live hypo veto (spec 4 section 1 step 3).
 *
 * - [excessU]: what the model added on this tick, in U (see [HypoVetoRule.valueExcessU]).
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
     * The excess of a VALUE model on one tick: the dose the host would really have used,
     * `min(value ; maxSMB)` (spec 7 section 2.1 point 3), minus the TFLite output (the baseline
     * of the AIMI host, spec 7 section 2.1 point 6). Spec 6 section 5.4 says `excess = a(t)` for
     * the RESIDUAL mode; this is the same idea for the VALUE mode. A null or not finite [maxSmbU]
     * does not limit the value.
     *
     * This reading is not written in spec 7; it is listed as a spec gap.
     */
    fun valueExcessU(pluginValueU: Double, maxSmbU: Double?, tfliteValueU: Double): Double {
        val used = if (maxSmbU != null && maxSmbU.isFinite()) min(pluginValueU, maxSmbU) else pluginValueU
        return used - tfliteValueU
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

/** One reason why a challenger cannot be promoted to [ModelState.READY]. */
enum class PromotionBlock {

    /** The evidence does not cover at least [PromotionRule.MIN_SHADOW_DAYS] days. */
    SHADOW_TOO_SHORT,

    /** Fewer than [PromotionRule.MIN_PREDICTIONS] predictions. */
    TOO_FEW_PREDICTIONS,

    /** An error is NaN, infinite or below 0. */
    ERROR_NOT_VALID,

    /** The model error is not strictly smaller than the TFLite error on the same ticks. */
    NOT_BETTER_THAN_TFLITE,

    /** At least one live hypo veto event. */
    HYPO_VETO,

    /** The hypo veto cannot conclude yet (see [HypoVetoRule.verdict]). */
    HYPO_VETO_INCONCLUSIVE,

    /** A model was activated less than [PromotionRule.MIN_DAYS_BETWEEN_PROMOTIONS] days ago. */
    TOO_SOON_AFTER_LAST_ACTIVATION,
}

/**
 * The promotion rule of spec 7 section 2.2 (with spec 6 section 5 bis.2): on at least 14 days and
 * 4 000 predictions, the model error on the label D7-3 must be smaller than the TFLite error on the
 * same ticks, and the hypo veto of spec 4 must pass. Pure: it only reads the given numbers.
 *
 * Spec 7 says "error" without a metric; the mean absolute error is used, the primary metric of
 * spec 4 step 1. Spec 4 also asks 7 days between two promotions; it is kept.
 */
object PromotionRule {

    /** Spec 7 section 2.2: at least 14 days of shadow. */
    const val MIN_SHADOW_DAYS = 14

    /** Spec 7 section 2.2: at least 4 000 predictions. */
    const val MIN_PREDICTIONS = 4_000

    /** Spec 4 section 2.3: at least 7 days between two promotions. */
    const val MIN_DAYS_BETWEEN_PROMOTIONS = 7

    /**
     * Every reason that blocks the promotion. An empty list means the challenger can become ready.
     * [lastActivationMs] is the latest activation of any model of the host, null when none.
     */
    fun blocks(evidence: ShadowEvidence, lastActivationMs: Long?, nowMs: Long): List<PromotionBlock> {
        val out = mutableListOf<PromotionBlock>()
        val span = max(0L, evidence.toMs - evidence.fromMs)
        if (span < MIN_SHADOW_DAYS * DAY_MS) out += PromotionBlock.SHADOW_TOO_SHORT
        if (evidence.predictions < MIN_PREDICTIONS) out += PromotionBlock.TOO_FEW_PREDICTIONS
        val validErrors = evidence.modelMaeU.isFinite() && evidence.tfliteMaeU.isFinite() &&
            evidence.modelMaeU >= 0.0 && evidence.tfliteMaeU >= 0.0
        if (!validErrors) {
            out += PromotionBlock.ERROR_NOT_VALID
        } else if (evidence.modelMaeU >= evidence.tfliteMaeU) {
            out += PromotionBlock.NOT_BETTER_THAN_TFLITE
        }
        when (HypoVetoRule.verdict(evidence.hypo, span)) {
            HypoVetoVerdict.VETO -> out += PromotionBlock.HYPO_VETO
            HypoVetoVerdict.INCONCLUSIVE -> out += PromotionBlock.HYPO_VETO_INCONCLUSIVE
            HypoVetoVerdict.PASS -> Unit
        }
        if (lastActivationMs != null && nowMs - lastActivationMs < MIN_DAYS_BETWEEN_PROMOTIONS * DAY_MS) {
            out += PromotionBlock.TOO_SOON_AFTER_LAST_ACTIVATION
        }
        return out
    }
}

/** One day in milliseconds. */
internal const val DAY_MS = 24L * 60L * 60L * 1000L
