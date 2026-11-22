// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.training

import app.aaps.plugins.aimilearning.registry.RegistryFixtures
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.T0
import app.aaps.plugins.aimilearning.registry.RegistryRules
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

        assertTrue(TrainingRules.challengerKeepsItsPlace(registry, T0 + 13 * DAY))
        assertFalse(TrainingRules.challengerKeepsItsPlace(registry, T0 + 14 * DAY))
        assertFalse(TrainingRules.challengerKeepsItsPlace(RegistryFixtures.aimi(), T0))
        assertEquals(T0 + 14 * DAY, TrainingRules.challengerHoldEndsAtMs(registry))
        assertNull(TrainingRules.challengerHoldEndsAtMs(RegistryFixtures.aimi()))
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
}
