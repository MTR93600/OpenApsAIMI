// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.inference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Spec 7 section 4.1, "Règle à l'appel", and the two fields of the model file. */
class ValueModelCallRuleTest {

    private fun kept(permille: Int) = ValueModelInputPlan(stepsBlockMasked = false, trainingMissingPermille = permille)
    private fun masked(permille: Int) = ValueModelInputPlan(stepsBlockMasked = true, trainingMissingPermille = permille)

    @Test
    fun steps_available_uses_the_model_whatever_the_training_missing_rate() {
        for (permille in listOf(0, 49, 50, 1000)) {
            assertEquals(ValueModelCallDecision.USE_MODEL, ValueModelCallRule.decide(kept(permille), stepsAvailable = true), "permille $permille")
        }
    }

    @Test
    fun missing_steps_fall_back_only_under_fifty_per_mille() {
        assertEquals(ValueModelCallDecision.FALL_BACK_TO_UAM_MODEL, ValueModelCallRule.decide(kept(0), stepsAvailable = false))
        assertEquals(ValueModelCallDecision.FALL_BACK_TO_UAM_MODEL, ValueModelCallRule.decide(kept(49), stepsAvailable = false))
        assertEquals(ValueModelCallDecision.USE_MODEL, ValueModelCallRule.decide(kept(50), stepsAvailable = false))
        assertEquals(ValueModelCallDecision.USE_MODEL, ValueModelCallRule.decide(kept(1000), stepsAvailable = false))
        assertEquals(50, ValueModelCallRule.FALL_BACK_BELOW_MISSING_PERMILLE)
    }

    @Test
    fun masked_block_always_uses_the_model() {
        for (permille in listOf(0, 49, 50, 1000)) {
            assertEquals(ValueModelCallDecision.USE_MODEL, ValueModelCallRule.decide(masked(permille), stepsAvailable = false))
            assertEquals(ValueModelCallDecision.USE_MODEL, ValueModelCallRule.decide(masked(permille), stepsAvailable = true))
        }
    }

    @Test
    fun model_file_fields_are_read() {
        assertEquals(masked(0), ValueModelInputPlan.fromModelFile(blockMask = 1, missingPermille = 0))
        assertEquals(kept(49), ValueModelInputPlan.fromModelFile(blockMask = 2, missingPermille = 49))
        assertEquals(kept(0), ValueModelInputPlan.fromModelFile(blockMask = 2, missingPermille = 0))
        assertEquals(kept(1000), ValueModelInputPlan.fromModelFile(blockMask = 2, missingPermille = 1000))
    }

    @Test
    fun mask_masked_with_zero_per_mille_is_masked() {
        assertEquals(masked(0), ValueModelInputPlan.fromModelFile(blockMask = 1, missingPermille = 0))
    }

    @Test
    fun mask_kept_with_gate_passed_at_49_per_mille_is_kept() {
        assertEquals(kept(49), ValueModelInputPlan.fromModelFile(blockMask = 2, missingPermille = 49))
    }

    @Test
    fun mask_with_no_bit_gives_no_plan() {
        // Block kept but the monotonic gate is not marked as passed: never used.
        assertNull(ValueModelInputPlan.fromModelFile(blockMask = 0, missingPermille = 0))
    }

    @Test
    fun mask_with_both_bits_gives_no_plan() {
        assertNull(ValueModelInputPlan.fromModelFile(blockMask = 3, missingPermille = 0))
        assertNull(ValueModelInputPlan.fromModelFile(blockMask = 3, missingPermille = 500))
    }

    @Test
    fun masked_block_with_a_per_mille_value_other_than_zero_gives_no_plan() {
        assertNull(ValueModelInputPlan.fromModelFile(blockMask = 1, missingPermille = 10))
        assertNull(ValueModelInputPlan.fromModelFile(blockMask = 1, missingPermille = 800))
    }

    @Test
    fun invalid_model_file_fields_give_no_plan() {
        assertNull(ValueModelInputPlan.fromModelFile(blockMask = 4, missingPermille = 0), "unknown block bit")
        assertNull(ValueModelInputPlan.fromModelFile(blockMask = 0x80, missingPermille = 0), "unknown block bit")
        assertNull(ValueModelInputPlan.fromModelFile(blockMask = 0x82, missingPermille = 0), "unknown block bit with a known one")
        assertNull(ValueModelInputPlan.fromModelFile(blockMask = -1, missingPermille = 0), "negative mask")
        assertNull(ValueModelInputPlan.fromModelFile(blockMask = 2, missingPermille = 1001))
        assertNull(ValueModelInputPlan.fromModelFile(blockMask = 2, missingPermille = -1))
    }

    @Test
    fun night_with_six_measured_zeros_uses_the_model_at_zero_per_mille() {
        // Six measured zeros are available steps, so even a training with no missing rows answers.
        assertEquals(ValueModelCallDecision.USE_MODEL, ValueModelCallRule.decide(kept(0), stepsAvailable = true))
    }

    @Test
    fun plan_rejects_a_per_mille_value_out_of_range() {
        assertFailsWith<IllegalArgumentException> { kept(1001) }
        assertFailsWith<IllegalArgumentException> { kept(-1) }
    }
}
