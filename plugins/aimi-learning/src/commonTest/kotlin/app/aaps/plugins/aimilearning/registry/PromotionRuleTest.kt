// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.T0
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.goodEvidence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Spec 7 section 2.2 promotion rule and spec 4 section 1 step 3 hypo veto. Synthetic numbers only. */
class PromotionRuleTest {

    private val now = T0 + 14 * DAY

    @Test
    fun good_evidence_passes() {
        assertTrue(PromotionRule.blocks(goodEvidence(T0), lastActivationMs = null, nowMs = now).isEmpty())
    }

    @Test
    fun fourteen_days_exactly_pass_and_one_ms_less_does_not() {
        val ev = goodEvidence(T0)
        assertTrue(PromotionRule.blocks(ev, null, now).isEmpty())
        val short = ev.copy(toMs = ev.toMs - 1)
        assertEquals(listOf(PromotionBlock.SHADOW_TOO_SHORT), PromotionRule.blocks(short, null, now))
    }

    @Test
    fun four_thousand_predictions_exactly_pass() {
        assertTrue(PromotionRule.blocks(goodEvidence(T0).copy(predictions = 4_000), null, now).isEmpty())
        assertEquals(listOf(PromotionBlock.TOO_FEW_PREDICTIONS), PromotionRule.blocks(goodEvidence(T0).copy(predictions = 3_999), null, now))
    }

    @Test
    fun model_error_must_be_strictly_smaller_than_uam_model_error() {
        val ev = goodEvidence(T0)
        assertEquals(listOf(PromotionBlock.NOT_BETTER_THAN_UAM_MODEL), PromotionRule.blocks(ev.copy(modelMaeU = 0.25, uamModelMaeU = 0.25), null, now))
        assertEquals(listOf(PromotionBlock.NOT_BETTER_THAN_UAM_MODEL), PromotionRule.blocks(ev.copy(modelMaeU = 0.30, uamModelMaeU = 0.25), null, now))
        assertTrue(PromotionRule.blocks(ev.copy(modelMaeU = 0.2499, uamModelMaeU = 0.25), null, now).isEmpty())
    }

    @Test
    fun not_finite_or_negative_errors_block() {
        val ev = goodEvidence(T0)
        for (bad in listOf(ev.copy(modelMaeU = Double.NaN), ev.copy(uamModelMaeU = Double.POSITIVE_INFINITY), ev.copy(modelMaeU = -0.1))) {
            assertEquals(listOf(PromotionBlock.ERROR_NOT_VALID), PromotionRule.blocks(bad, null, now), bad.toString())
        }
    }

    @Test
    fun a_veto_event_blocks() {
        val ev = goodEvidence(T0).copy(hypo = HypoVetoSummary(20, 1, 0.03, T0))
        assertEquals(listOf(PromotionBlock.HYPO_VETO), PromotionRule.blocks(ev, null, now))
    }

    @Test
    fun too_few_hypo_ticks_is_inconclusive_until_twenty_eight_days() {
        val few = goodEvidence(T0).copy(hypo = HypoVetoSummary(9, 0, 0.0, T0))
        assertEquals(listOf(PromotionBlock.HYPO_VETO_INCONCLUSIVE), PromotionRule.blocks(few, null, now))
        val empty = goodEvidence(T0).copy(hypo = HypoVetoSummary(0, 0, null, null))
        assertEquals(listOf(PromotionBlock.HYPO_VETO_INCONCLUSIVE), PromotionRule.blocks(empty, null, now))
        val long = goodEvidence(T0, days = 28).copy(hypo = HypoVetoSummary(0, 0, null, null))
        assertTrue(PromotionRule.blocks(long, null, T0 + 28 * DAY).isEmpty())
        val ten = goodEvidence(T0).copy(hypo = HypoVetoSummary(10, 0, 0.0, T0))
        assertTrue(PromotionRule.blocks(ten, null, now).isEmpty())
    }

    @Test
    fun seven_days_after_the_last_activation_pass() {
        val ev = goodEvidence(T0)
        assertTrue(PromotionRule.blocks(ev, lastActivationMs = now - 7 * DAY, nowMs = now).isEmpty())
        assertEquals(listOf(PromotionBlock.TOO_SOON_AFTER_LAST_ACTIVATION), PromotionRule.blocks(ev, now - 7 * DAY + 1, now))
    }

    @Test
    fun every_failing_check_is_listed() {
        val ev = ShadowEvidence(
            fromMs = T0, toMs = T0 + DAY, predictions = 10, modelMaeU = 0.5, uamModelMaeU = 0.4,
            hypo = HypoVetoSummary(2, 1, 0.1, T0), recordedAtMs = T0 + DAY,
        )
        assertEquals(
            listOf(
                PromotionBlock.SHADOW_TOO_SHORT,
                PromotionBlock.TOO_FEW_PREDICTIONS,
                PromotionBlock.NOT_BETTER_THAN_UAM_MODEL,
                PromotionBlock.HYPO_VETO,
                PromotionBlock.TOO_SOON_AFTER_LAST_ACTIVATION,
            ),
            PromotionRule.blocks(ev, lastActivationMs = T0, nowMs = T0 + DAY),
        )
    }

    // --- hypo veto rule ---

    private fun tick(ms: Long, excess: Double, low: Double?, done: Boolean = true) = VetoTick(ms, excess, low, done)

    @Test
    fun tick_followed_by_a_low_reading_is_in_the_hypo_set() {
        assertTrue(HypoVetoRule.inHypoSet(tick(0, 0.0, 69.9)))
        assertFalse(HypoVetoRule.inHypoSet(tick(0, 0.0, 70.0)))
        assertFalse(HypoVetoRule.inHypoSet(tick(0, 0.0, null)))
        assertFalse(HypoVetoRule.inHypoSet(tick(0, 0.0, 50.0, done = false)))
    }

    @Test
    fun excess_above_two_hundredths_of_a_unit_is_a_veto_event() {
        assertFalse(HypoVetoRule.isVetoEvent(tick(0, 0.02, 60.0)))
        assertTrue(HypoVetoRule.isVetoEvent(tick(0, 0.0201, 60.0)))
        assertFalse(HypoVetoRule.isVetoEvent(tick(0, 0.5, 80.0)))
        assertFalse(HypoVetoRule.isVetoEvent(tick(0, -0.3, 60.0)))
        assertTrue(HypoVetoRule.isVetoEvent(tick(0, Double.NaN, 60.0)))
    }

    @Test
    fun summary_counts_the_set_and_the_events_and_the_worst_tick() {
        val s = HypoVetoRule.summarize(
            listOf(
                tick(1, 0.01, 65.0),
                tick(2, 0.05, 60.0),
                tick(3, 0.30, 120.0),
                tick(4, 0.04, 55.0),
                tick(5, 0.90, 50.0, done = false),
            ),
        )
        assertEquals(3, s.hypoSetTicks)
        assertEquals(2, s.vetoEvents)
        assertEquals(0.05, s.maxExcessU)
        assertEquals(2L, s.worstTickMs)
    }

    @Test
    fun empty_summary_has_no_worst_tick() {
        val s = HypoVetoRule.summarize(emptyList())
        assertEquals(0, s.hypoSetTicks)
        assertNull(s.maxExcessU)
        assertNull(s.worstTickMs)
    }

    @Test
    fun value_excess_is_the_capped_value_minus_uam_model() {
        assertEquals(0.2, HypoVetoRule.valueExcessU(pluginValueU = 0.7, maxSmbU = 0.6, uamModelValueU = 0.4), 1e-12)
        assertEquals(0.3, HypoVetoRule.valueExcessU(pluginValueU = 0.7, maxSmbU = null, uamModelValueU = 0.4), 1e-12)
        assertEquals(-0.1, HypoVetoRule.valueExcessU(pluginValueU = 0.3, maxSmbU = 1.0, uamModelValueU = 0.4), 1e-12)
        assertEquals(0.3, HypoVetoRule.valueExcessU(pluginValueU = 0.7, maxSmbU = Double.NaN, uamModelValueU = 0.4), 1e-12)
    }

    @Test
    fun verdict_follows_events_then_set_size_then_shadow_length() {
        assertEquals(HypoVetoVerdict.VETO, HypoVetoRule.verdict(HypoVetoSummary(50, 1, 0.1, 0), 60 * DAY))
        assertEquals(HypoVetoVerdict.INCONCLUSIVE, HypoVetoRule.verdict(HypoVetoSummary(9, 0, 0.0, 0), 28 * DAY - 1))
        assertEquals(HypoVetoVerdict.PASS, HypoVetoRule.verdict(HypoVetoSummary(9, 0, 0.0, 0), 28 * DAY))
        assertEquals(HypoVetoVerdict.PASS, HypoVetoRule.verdict(HypoVetoSummary(10, 0, 0.0, 0), DAY))
    }
}
