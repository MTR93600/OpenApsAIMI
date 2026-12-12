// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Spec 4 section 1 step 3 hypo veto. Synthetic numbers only. The promotion rule itself is tested in
 * `ResidualPromotionRuleTest` (spec 7 D7-18: the VALUE rule is gone).
 */
class PromotionRuleTest {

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
    fun verdict_follows_events_then_set_size_then_shadow_length() {
        assertEquals(HypoVetoVerdict.VETO, HypoVetoRule.verdict(HypoVetoSummary(50, 1, 0.1, 0), 60 * DAY))
        assertEquals(HypoVetoVerdict.INCONCLUSIVE, HypoVetoRule.verdict(HypoVetoSummary(9, 0, 0.0, 0), 28 * DAY - 1))
        assertEquals(HypoVetoVerdict.PASS, HypoVetoRule.verdict(HypoVetoSummary(9, 0, 0.0, 0), 28 * DAY))
        assertEquals(HypoVetoVerdict.PASS, HypoVetoRule.verdict(HypoVetoSummary(10, 0, 0.0, 0), DAY))
    }
}
