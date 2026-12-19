// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.training

import app.aaps.plugins.aimilearning.registry.HypoVetoSummary
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.RegistryFixtures
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.T0
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryRules
import app.aaps.plugins.aimilearning.registry.ResidualShadowEvidence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrainingRulesTest {

    private val minute = 60_000L

    @Test
    fun a_run_is_due_once_per_day() {
        assertTrue(TrainingRules.isDue(T0, lastStartMs = 0L))
        assertFalse(TrainingRules.isDue(T0, lastStartMs = T0))
        assertFalse(TrainingRules.isDue(T0 + DAY - 1, lastStartMs = T0))
        assertTrue(TrainingRules.isDue(T0 + DAY, lastStartMs = T0))
    }

    @Test
    fun a_start_time_far_in_the_future_counts_as_never() {
        assertFalse(TrainingRules.isDue(T0, lastStartMs = T0 + 5 * minute))
        assertTrue(TrainingRules.isDue(T0, lastStartMs = T0 + 5 * minute + 1))
    }

    @Test
    fun a_young_challenger_keeps_its_place_for_14_days() {
        val registry = RegistryFixtures.add(RegistryFixtures.aimi(), "m-1", T0)

        assertTrue(TrainingRules.challengerKeepsItsPlace(registry, T0))
        assertTrue(TrainingRules.challengerKeepsItsPlace(registry, T0 + 13 * DAY))
        assertFalse(TrainingRules.challengerKeepsItsPlace(registry, T0 - 1L))
        assertFalse(TrainingRules.challengerKeepsItsPlace(RegistryFixtures.aimi(), T0))
        assertEquals(T0 + TrainingRules.SHADOW_HOLD_MS, TrainingRules.challengerHoldEndsAtMs(registry))
        assertNull(TrainingRules.challengerHoldEndsAtMs(RegistryFixtures.aimi()))
    }

    @Test
    fun the_usual_hold_is_14_days_of_shadow_plus_7_and_the_last_evidence() {
        assertEquals(21 * DAY + 8 * 60 * minute, TrainingRules.SHADOW_HOLD_MS)
        assertEquals(7, TrainingRules.EXTRA_HOLD_DAYS)
    }

    @Test
    fun the_longest_hold_covers_the_empty_set_rule_and_the_last_evidence() {
        assertEquals(28 * DAY + 8 * 60 * minute, TrainingRules.MAX_SHADOW_HOLD_MS)
    }

    @Test
    fun after_14_days_a_challenger_without_evidence_waits_up_to_the_usual_hold() {
        val registry = RegistryFixtures.add(RegistryFixtures.aimi(), "m-1", T0)

        assertTrue(TrainingRules.challengerKeepsItsPlace(registry, T0 + 14 * DAY))
        assertTrue(TrainingRules.challengerKeepsItsPlace(registry, T0 + TrainingRules.SHADOW_HOLD_MS - 1L))
        assertFalse(TrainingRules.challengerKeepsItsPlace(registry, T0 + TrainingRules.SHADOW_HOLD_MS))
    }

    /**
     * A person with few lows: the hypo set stays small, so the veto can say nothing before the 28
     * days of the empty set rule. Such a model gets the longest hold, or it would be replaced in a
     * state no rule could ever judge, and so would every model after it.
     */
    @Test
    fun a_challenger_that_can_only_wait_for_the_empty_set_rule_keeps_its_place_until_28_days() {
        val smallSet = HypoVetoSummary(hypoSetTicks = 2, vetoEvents = 0, maxExcessU = 0.0, worstTickMs = null)
        val evidence = RegistryFixtures.goodEvidence(T0, days = 22).copy(hypo = smallSet)
        val registry = withEvidence(evidence, T0 + 22 * DAY)

        assertEquals(T0 + TrainingRules.MAX_SHADOW_HOLD_MS, TrainingRules.challengerHoldEndsAtMs(registry))
        assertTrue(TrainingRules.challengerKeepsItsPlace(registry, T0 + TrainingRules.SHADOW_HOLD_MS))
        assertFalse(TrainingRules.challengerKeepsItsPlace(registry, T0 + TrainingRules.MAX_SHADOW_HOLD_MS))
    }

    /**
     * A veto event is an answer, not a wait. It does not buy the longer hold, because the evidence
     * that carries it rejects the model there and then: nothing is left to hold.
     */
    @Test
    fun a_veto_event_leaves_no_challenger_to_hold() {
        val vetoed = HypoVetoSummary(hypoSetTicks = 2, vetoEvents = 1, maxExcessU = 0.3, worstTickMs = T0 + DAY)
        val evidence = RegistryFixtures.goodEvidence(T0, days = 15).copy(hypo = vetoed)
        val registry = withEvidence(evidence, T0 + 15 * DAY)

        assertNull(TrainingRules.challengerHoldEndsAtMs(registry))
        assertFalse(TrainingRules.challengerKeepsItsPlace(registry, T0 + 15 * DAY))
    }

    @Test
    fun evidence_that_does_not_cover_14_days_yet_keeps_the_place() {
        val evidence = RegistryFixtures.goodEvidence(T0, days = 13)
        val registry = withEvidence(evidence, T0 + 13 * DAY)

        assertTrue(TrainingRules.challengerKeepsItsPlace(registry, T0 + 14 * DAY + 3 * 60 * minute))
    }

    @Test
    fun too_few_predictions_keep_the_place_until_the_longest_hold() {
        val evidence = RegistryFixtures.goodEvidence(T0, days = 20).copy(predictions = 3_000)
        val registry = withEvidence(evidence, T0 + 20 * DAY)

        assertTrue(TrainingRules.challengerKeepsItsPlace(registry, T0 + 20 * DAY))
        assertFalse(TrainingRules.challengerKeepsItsPlace(registry, T0 + TrainingRules.MAX_SHADOW_HOLD_MS))
    }

    @Test
    fun a_model_not_better_than_its_reference_makes_room_after_14_days() {
        val evidence = RegistryFixtures.goodEvidence(T0, days = 14).copy(modelMaeU = 0.30)
        val registry = withEvidence(evidence, T0 + 14 * DAY)

        assertTrue(TrainingRules.challengerKeepsItsPlace(registry, T0 + 14 * DAY - 1L))
        assertFalse(TrainingRules.challengerKeepsItsPlace(registry, T0 + 14 * DAY + 4 * 60 * minute))
    }

    @Test
    fun a_ready_model_keeps_its_place_for_7_days() {
        val readyAt = T0 + 14 * DAY + 4 * 60 * minute
        var registry = withEvidence(RegistryFixtures.goodEvidence(T0, days = 14), readyAt)
        registry = RegistryFixtures.applied(RegistryMachine.promoteToReady(registry, "m-1", readyAt)).registry

        assertEquals(readyAt + TrainingRules.READY_GRACE_MS, TrainingRules.challengerHoldEndsAtMs(registry))
        assertTrue(TrainingRules.challengerKeepsItsPlace(registry, readyAt + 7 * DAY - 1L))
        assertFalse(TrainingRules.challengerKeepsItsPlace(registry, readyAt + 7 * DAY))
    }

    /** A registry with the SHADOW challenger "m-1" (shadow start [T0]) and [evidence] stored at [atMs]. */
    private fun withEvidence(evidence: ResidualShadowEvidence, atMs: Long): ModelRegistry {
        val registry = RegistryFixtures.add(RegistryFixtures.aimi(), "m-1", T0)
        return RegistryFixtures.applied(RegistryMachine.recordResidualShadowEvidence(registry, "m-1", evidence, atMs)).registry
    }

    @Test
    fun an_active_model_alone_does_not_block() {
        val registry = RegistryFixtures.activate(RegistryFixtures.aimi(), "m-1", T0)
        assertFalse(TrainingRules.challengerKeepsItsPlace(registry, T0 + 15 * DAY))
    }

    @Test
    fun the_next_version_and_the_parent_come_from_the_registry() {
        assertEquals(1L, TrainingRules.nextModelVersion(RegistryFixtures.aimi()))
        assertEquals("", TrainingRules.parentModelId(RegistryFixtures.aimi()))

        val registry = RegistryFixtures.activate(RegistryFixtures.aimi(), "m-1", T0)
        assertEquals(2L, TrainingRules.nextModelVersion(registry))
        assertEquals("m-1", TrainingRules.parentModelId(registry))
    }

    @Test
    fun a_parent_id_that_does_not_fit_the_configuration_is_left_out() {
        val longId = "a".repeat(40)
        val registry = RegistryFixtures.activate(RegistryFixtures.aimi(), longId, T0)
        assertEquals("", TrainingRules.parentModelId(registry))
    }

    @Test
    fun the_model_id_is_short_valid_and_comes_from_the_run_id() {
        val id = TrainingRules.modelIdOf(3L, "0123456789ABCDEF0123456789abcdef")

        assertEquals("aimi-v3-0123456789abcdef", id)
        assertTrue(RegistryRules.isValidModelId(id!!))
        assertTrue(TrainRunConfig.isValidParentModelId(id))
        assertNull(TrainingRules.modelIdOf(3L, "short"))
        assertNull(TrainingRules.modelIdOf(3L, "xyz3456789abcdef0123456789abcdef"))
        assertNull(TrainingRules.modelIdOf(-1L, "0123456789abcdef0123456789abcdef"))
    }

    @Test
    fun fewer_rows_than_spec_2_needs_are_not_enough() {
        assertFalse(TrainingRules.enoughRows(1_999))
        assertTrue(TrainingRules.enoughRows(2_000))
    }

    @Test
    fun an_outcome_survives_its_text() {
        val outcome = TrainingOutcome(
            atMs = T0, kind = TrainingOutcomeKind.KERNEL_FAILED, failureCode = "MODEL_REFUSED",
            modelId = null, corpusRows = 2_500, detail = "steps gate | line\nbreak",
        )

        val back = TrainingOutcomeText.decode(TrainingOutcomeText.encode(outcome))

        assertEquals(outcome.copy(detail = "steps gate | line break"), back)
        assertNull(TrainingOutcomeText.decode(""))
        assertNull(TrainingOutcomeText.decode("2|1|MODEL_ADDED||||"))
        assertNull(TrainingOutcomeText.decode("1|x|MODEL_ADDED||||"))
        assertEquals(TrainingOutcomeText.MAX_DETAIL, TrainingOutcomeText.cleanDetail("x".repeat(1_000)).length)
    }

    @Test
    fun the_stored_kind_is_read_also_when_the_outcome_cannot_be_decoded() {
        val known = TrainingOutcomeText.encode(TrainingOutcome(atMs = T0, kind = TrainingOutcomeKind.NOT_ENOUGH_DATA))
        assertEquals("NOT_ENOUGH_DATA", TrainingOutcomeText.storedKind(known))
        // A kind of a later version: decode refuses it, the raw kind is still there.
        assertNull(TrainingOutcomeText.decode("1|$T0|A_LATER_KIND||||"))
        assertEquals("A_LATER_KIND", TrainingOutcomeText.storedKind("1|$T0|A_LATER_KIND||||"))
        assertEquals("MODEL_ADDED", TrainingOutcomeText.storedKind("2|1|MODEL_ADDED||||"))
        assertNull(TrainingOutcomeText.storedKind(""))
        assertNull(TrainingOutcomeText.storedKind("1|2"))
        assertNull(TrainingOutcomeText.storedKind("1|2||||||"))
    }

    @Test
    fun the_stored_time_is_read_also_when_decode_refuses_the_text() {
        assertEquals(T0, TrainingOutcomeText.storedAtMs("1|$T0|A_LATER_KIND||||"))
        assertNull(TrainingOutcomeText.storedAtMs("2|x|A_LATER_KIND|||"))
        assertNull(TrainingOutcomeText.storedAtMs(""))
    }
}
