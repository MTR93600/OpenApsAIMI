// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.T0
import kotlin.math.nextUp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [ResidualPromotionRule]: spec 6 section 5.4 with spec 4 steps 1 and 3. Synthetic numbers only. */
class ResidualPromotionRuleTest {

    private val now = T0 + 14 * DAY

    private fun goodEvidence(days: Int = 14) = ResidualShadowEvidence(
        fromMs = T0,
        toMs = T0 + days * DAY,
        predictions = 4_000,
        modelMaeU = 0.10,
        constantMaeU = 0.20,
        modelRmseU = 0.15,
        constantRmseU = 0.30,
        hypo = HypoVetoSummary(hypoSetTicks = 12, vetoEvents = 0, maxExcessU = 0.01, worstTickMs = T0 + DAY),
        recordedAtMs = T0 + days * DAY,
    )

    private fun blocks(evidence: ResidualShadowEvidence, lastActivationMs: Long? = null) =
        ResidualPromotionRule.blocks(evidence, lastActivationMs, now)

    @Test
    fun good_evidence_passes() {
        assertTrue(blocks(goodEvidence()).isEmpty())
    }

    @Test
    fun fourteen_days_exactly_pass_and_one_ms_less_does_not() {
        val ev = goodEvidence()
        assertTrue(blocks(ev).isEmpty())
        assertEquals(listOf(PromotionBlock.SHADOW_TOO_SHORT), blocks(ev.copy(toMs = ev.toMs - 1)))
    }

    @Test
    fun four_thousand_predictions_pass_and_one_less_does_not() {
        assertEquals(listOf(PromotionBlock.TOO_FEW_PREDICTIONS), blocks(goodEvidence().copy(predictions = 3_999)))
    }

    @Test
    fun a_mae_ratio_of_exactly_0_95_passes_and_just_above_does_not() {
        val ev = goodEvidence()
        assertTrue(blocks(ev.copy(modelMaeU = 0.95, constantMaeU = 1.0)).isEmpty())
        assertEquals(listOf(PromotionBlock.MAE_RATIO_TOO_HIGH), blocks(ev.copy(modelMaeU = 0.95.nextUp(), constantMaeU = 1.0)))
        assertEquals(listOf(PromotionBlock.MAE_RATIO_TOO_HIGH), blocks(ev.copy(modelMaeU = 0.25, constantMaeU = 0.20)))
    }

    @Test
    fun a_rmse_ratio_of_exactly_0_95_passes_and_just_above_does_not() {
        val ev = goodEvidence()
        assertTrue(blocks(ev.copy(modelRmseU = 0.95, constantRmseU = 1.0)).isEmpty())
        assertEquals(listOf(PromotionBlock.RMSE_RATIO_TOO_HIGH), blocks(ev.copy(modelRmseU = 0.95.nextUp(), constantRmseU = 1.0)))
    }

    @Test
    fun both_ratios_too_high_give_both_blocks() {
        val ev = goodEvidence().copy(modelMaeU = 0.20, modelRmseU = 0.30)
        assertEquals(listOf(PromotionBlock.MAE_RATIO_TOO_HIGH, PromotionBlock.RMSE_RATIO_TOO_HIGH), blocks(ev))
    }

    @Test
    fun a_constant_with_no_error_means_nothing_to_learn() {
        val ev = goodEvidence()
        assertEquals(listOf(PromotionBlock.NOTHING_TO_LEARN), blocks(ev.copy(modelMaeU = 0.0, constantMaeU = 0.0)))
        assertEquals(listOf(PromotionBlock.NOTHING_TO_LEARN), blocks(ev.copy(modelRmseU = 0.0, constantRmseU = 0.0)))
    }

    @Test
    fun an_error_that_is_not_valid_blocks() {
        val ev = goodEvidence()
        for (bad in listOf(
            ev.copy(modelMaeU = Double.NaN),
            ev.copy(constantMaeU = Double.POSITIVE_INFINITY),
            ev.copy(modelRmseU = -0.1),
            ev.copy(constantRmseU = Double.NaN),
        )) {
            assertEquals(listOf(PromotionBlock.ERROR_NOT_VALID), blocks(bad), bad.toString())
        }
    }

    @Test
    fun one_veto_event_blocks() {
        val ev = goodEvidence().copy(hypo = HypoVetoSummary(hypoSetTicks = 12, vetoEvents = 1, maxExcessU = 0.03, worstTickMs = T0))
        assertEquals(listOf(PromotionBlock.HYPO_VETO), blocks(ev))
    }

    @Test
    fun too_few_ticks_followed_by_a_low_is_inconclusive_before_28_days() {
        val small = HypoVetoSummary(hypoSetTicks = 9, vetoEvents = 0, maxExcessU = 0.0, worstTickMs = T0)
        assertEquals(listOf(PromotionBlock.HYPO_VETO_INCONCLUSIVE), blocks(goodEvidence().copy(hypo = small)))
        assertTrue(blocks(goodEvidence(days = 28).copy(hypo = small)).isEmpty())
    }

    @Test
    fun seven_days_are_needed_after_the_last_activation() {
        val ev = goodEvidence()
        assertEquals(listOf(PromotionBlock.TOO_SOON_AFTER_LAST_ACTIVATION), blocks(ev, lastActivationMs = now - 7 * DAY + 1))
        assertTrue(blocks(ev, lastActivationMs = now - 7 * DAY).isEmpty())
    }

    @Test
    fun the_rule_uses_the_numbers_of_the_value_rule() {
        assertEquals(14, PromotionRule.MIN_SHADOW_DAYS)
        assertEquals(4_000, PromotionRule.MIN_PREDICTIONS)
        assertEquals(0.95, ResidualPromotionRule.MAX_ERROR_RATIO)
    }
}
