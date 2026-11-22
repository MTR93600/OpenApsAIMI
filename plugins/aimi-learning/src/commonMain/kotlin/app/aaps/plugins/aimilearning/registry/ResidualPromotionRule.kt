// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import kotlin.math.max

/**
 * The promotion rule of a RESIDUAL challenger (host OpenAPS SMB), with the same shape as
 * [PromotionRule]. Pure: it only reads the given numbers. [RegistryMachine.promoteToReady] makes a
 * RESIDUAL model READY when it passes, [RegistryMachine.activateByUser] checks it again, and the
 * training hold reads it (`TrainingRules.challengerKeepsItsPlace`) to free the place of a model that
 * is not better. A READY model is used only after a gesture of the user (author decision
 * 2026-11-22: same promotion as the AIMI model).
 *
 * Built here, on the native shadow evidence ([ResidualShadowEvidenceBuilder]):
 * - at least [PromotionRule.MIN_SHADOW_DAYS] days of shadow and [PromotionRule.MIN_PREDICTIONS]
 *   predictions (the numbers of the VALUE rule, spec 7 section 2.2);
 * - spec 4 step 1, first model variant, with the metric of spec 6 section 5.4: the constant errors
 *   must be above 0 (else nothing to learn), `MAE_cand / MAE_const <= 0.95` and
 *   `RMSE_cand / RMSE_const <= 0.95` ([MAX_ERROR_RATIO]);
 * - spec 4 step 3, live rule, with `excess = a(t)` (spec 6 section 5.4): zero veto event, and the
 *   empty set rule of [HypoVetoRule.verdict];
 * - spec 4: at least [PromotionRule.MIN_DAYS_BETWEEN_PROMOTIONS] days between two promotions.
 *
 * NOT built (author decision 2026-11-22: promotion goes ahead without them; the live use is bounded
 * by the stage 0 cap of [app.aaps.plugins.aimilearning.cap.AdjustmentCap], the context factor, and
 * the live hypo veto):
 * - spec 4 step 1, volume guard on the canonical held-out (1 500 ticks), and the champion variant
 *   for the next models (`MAE <= 0.95 x MAE of the champion`, two wins in a row);
 * - spec 4 step 2, liveness probes (finite, range, spread);
 * - spec 4 step 3, retrospective veto on 28 days;
 * - spec 4 step 4, differential replay (arm "host baseline + a(t)", spec 6 section 5.4);
 * - spec 4 step 5, decision replay (integration parity);
 * - spec 4 step 6, coverage by context.
 */
object ResidualPromotionRule {

    /** Spec 4 step 1: the largest MAE ratio and RMSE ratio that pass (`ratio <= 0.95`). */
    const val MAX_ERROR_RATIO = 0.95

    /**
     * Every reason that blocks the promotion. An empty list means the challenger can become ready.
     * [lastActivationMs] is the latest activation of any model of the host, null when none.
     */
    fun blocks(evidence: ResidualShadowEvidence, lastActivationMs: Long?, nowMs: Long): List<PromotionBlock> {
        val out = mutableListOf<PromotionBlock>()
        val span = max(0L, evidence.toMs - evidence.fromMs)
        if (span < PromotionRule.MIN_SHADOW_DAYS * DAY_MS) out += PromotionBlock.SHADOW_TOO_SHORT
        if (evidence.predictions < PromotionRule.MIN_PREDICTIONS) out += PromotionBlock.TOO_FEW_PREDICTIONS
        val errors = listOf(evidence.modelMaeU, evidence.constantMaeU, evidence.modelRmseU, evidence.constantRmseU)
        when {
            errors.any { !it.isFinite() || it < 0.0 } -> out += PromotionBlock.ERROR_NOT_VALID
            evidence.constantMaeU <= 0.0 || evidence.constantRmseU <= 0.0 -> out += PromotionBlock.NOTHING_TO_LEARN
            else -> {
                if (evidence.modelMaeU / evidence.constantMaeU > MAX_ERROR_RATIO) out += PromotionBlock.MAE_RATIO_TOO_HIGH
                if (evidence.modelRmseU / evidence.constantRmseU > MAX_ERROR_RATIO) out += PromotionBlock.RMSE_RATIO_TOO_HIGH
            }
        }
        when (HypoVetoRule.verdict(evidence.hypo, span)) {
            HypoVetoVerdict.VETO -> out += PromotionBlock.HYPO_VETO
            HypoVetoVerdict.INCONCLUSIVE -> out += PromotionBlock.HYPO_VETO_INCONCLUSIVE
            HypoVetoVerdict.PASS -> Unit
        }
        if (lastActivationMs != null && nowMs - lastActivationMs < PromotionRule.MIN_DAYS_BETWEEN_PROMOTIONS * DAY_MS) {
            out += PromotionBlock.TOO_SOON_AFTER_LAST_ACTIVATION
        }
        return out
    }
}
