// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import app.aaps.plugins.aimilearning.registry.ModelEntry
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import app.aaps.plugins.aimilearning.training.TrainingOutcome
import app.aaps.plugins.aimilearning.training.TrainingOutcomeKind
import app.aaps.plugins.aimilearning.training.TrainingOutcomeText
import app.aaps.plugins.aimilearning.training.TrainingRules
import app.aaps.plugins.ml.serving.MlModelLocation
import app.aaps.plugins.ml.serving.MlServingStatus
import app.aaps.plugins.ml.serving.RegistryStatus
import app.aaps.plugins.ml.training.MlTrainingRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** Synthetic values only: no real model, no real data. */
class MlTrainingSectionTest {

    private val t0 = 1_800_000_000_000L
    private val hour = 60L * 60L * 1000L
    private val day = 24L * hour

    private fun known(vararg models: ModelEntry): RegistryStatus =
        RegistryStatus.Known(syntheticRegistry(*models), activeBound = false, activeServed = false)

    private val empty = known()

    private fun text(outcome: TrainingOutcome) = TrainingOutcomeText.encode(outcome)

    // ---- last run -------------------------------------------------------------------------------

    @Test
    fun every_outcome_kind_has_its_own_result() {
        val results = TrainingOutcomeKind.entries.map { it.toResult() }
        // One result per kind, and none of them is OTHER (OTHER is only for unknown kinds).
        assertEquals(TrainingOutcomeKind.entries.size, results.toSet().size)
        assertEquals(false, MlTrainingResult.OTHER in results)
        TrainingOutcomeKind.entries.forEach { assertEquals(it.name, it.toResult().name, it.name) }
    }

    @Test
    fun no_start_and_no_outcome_is_never() {
        assertEquals(MlLastTraining.Never, lastTraining(MlTrainingRecord(lastStartMs = 0L, outcomeText = "")))
    }

    @Test
    fun a_start_without_outcome_has_no_result() {
        assertEquals(MlLastTraining.NoResult(t0), lastTraining(MlTrainingRecord(lastStartMs = t0, outcomeText = "")))
    }

    @Test
    fun a_newer_start_than_the_stored_outcome_has_no_result_yet() {
        val old = text(TrainingOutcome(atMs = t0, kind = TrainingOutcomeKind.MODEL_ADDED, modelId = "aimi-v1-0011223344556677"))
        assertEquals(MlLastTraining.NoResult(t0 + day), lastTraining(MlTrainingRecord(lastStartMs = t0 + day, outcomeText = old)))
    }

    @Test
    fun a_model_added_shows_its_short_id_and_samples_but_no_code() {
        val outcome = TrainingOutcome(atMs = t0, kind = TrainingOutcomeKind.MODEL_ADDED, modelId = "aimi-v2-0011223344556677", corpusRows = 4_321)
        val last = assertIs<MlLastTraining.Done>(lastTraining(MlTrainingRecord(t0, text(outcome))))
        assertEquals(t0, last.startedAtMs)
        assertEquals(MlTrainingResult.MODEL_ADDED, last.result)
        assertNull(last.code)
        assertEquals(shortModelId("aimi-v2-0011223344556677"), last.modelShortId)
        assertEquals(4_321, last.samples)
        assertNull(last.samplesNeeded)
    }

    @Test
    fun not_enough_data_says_how_many_samples_are_needed() {
        val outcome = TrainingOutcome(atMs = t0, kind = TrainingOutcomeKind.NOT_ENOUGH_DATA, corpusRows = 120)
        val last = assertIs<MlLastTraining.Done>(lastTraining(MlTrainingRecord(t0, text(outcome))))
        assertEquals(MlTrainingResult.NOT_ENOUGH_DATA, last.result)
        assertEquals(120, last.samples)
        assertEquals(TrainRunConstants.MIN_LABELLED_ROWS, last.samplesNeeded)
        assertNull(last.leftOut) // an older run stored no reasons
    }

    @Test
    fun not_enough_data_shows_why_rows_were_left_out() {
        val detail = "0 rows with a label, at least 2000 needed. Left out: TDD_NOT_RELIABLE=2372 PENDING=9"
        val outcome = TrainingOutcome(atMs = t0, kind = TrainingOutcomeKind.NOT_ENOUGH_DATA, corpusRows = 0, detail = detail)
        val last = assertIs<MlLastTraining.Done>(lastTraining(MlTrainingRecord(t0, text(outcome))))
        assertEquals("TDD_NOT_RELIABLE=2372 PENDING=9", last.leftOut)
        assertNull(leftOutOf("0 rows with a label, at least 2000 needed. Left out: -"))
    }

    @Test
    fun a_run_that_did_not_beat_the_average_is_not_shown_as_a_crash() {
        // The kernel reports NON_CONVERGENCE with the C code NUMERIC_FAILURE; the kernel line says what happened.
        val detail = "Kernel: NON_CONVERGENCE (validation loss never below the constant predictor) kept=4176 train=2275 val=456 " +
            "training run ended: NON_CONVERGENCE"
        val outcome = TrainingOutcome(atMs = t0, kind = TrainingOutcomeKind.KERNEL_FAILED, failureCode = "NUMERIC_FAILURE", corpusRows = 4_260, detail = detail)
        val last = assertIs<MlLastTraining.Done>(lastTraining(MlTrainingRecord(t0, text(outcome))))
        assertEquals(MlTrainingResult.NO_BETTER_MODEL, last.result)
        assertEquals("NON_CONVERGENCE", last.code)
    }

    @Test
    fun a_numeric_failure_without_that_kernel_line_stays_a_kernel_failure() {
        val detail = "Kernel: NAN_ENTRAINEMENT (loss is not a number) kept=4176"
        val outcome = TrainingOutcome(atMs = t0, kind = TrainingOutcomeKind.KERNEL_FAILED, failureCode = "NUMERIC_FAILURE", corpusRows = 4_260, detail = detail)
        val last = assertIs<MlLastTraining.Done>(lastTraining(MlTrainingRecord(t0, text(outcome))))
        assertEquals(MlTrainingResult.KERNEL_FAILED, last.result)
        assertEquals("NUMERIC_FAILURE", last.code)
    }

    @Test
    fun a_kernel_failure_keeps_its_raw_code() {
        val outcome = TrainingOutcome(atMs = t0, kind = TrainingOutcomeKind.KERNEL_FAILED, failureCode = "BUDGET_EXCEEDED", corpusRows = 3_000)
        val last = assertIs<MlLastTraining.Done>(lastTraining(MlTrainingRecord(t0, text(outcome))))
        assertEquals(MlTrainingResult.KERNEL_FAILED, last.result)
        assertEquals("BUDGET_EXCEEDED", last.code)
    }

    @Test
    fun a_code_is_shown_only_for_the_kinds_that_have_one() {
        val outcome = TrainingOutcome(atMs = t0, kind = TrainingOutcomeKind.DATA_NOT_READ, failureCode = "SOMETHING")
        val last = assertIs<MlLastTraining.Done>(lastTraining(MlTrainingRecord(t0, text(outcome))))
        assertEquals(MlTrainingResult.DATA_NOT_READ, last.result)
        assertNull(last.code)
    }

    @Test
    fun an_unknown_kind_is_other_with_the_raw_kind_as_code() {
        val last = assertIs<MlLastTraining.Done>(lastTraining(MlTrainingRecord(t0, "1|$t0|A_LATER_KIND||||")))
        assertEquals(MlTrainingResult.OTHER, last.result)
        assertEquals("A_LATER_KIND", last.code)
        assertEquals(t0, last.startedAtMs)
    }

    @Test
    fun a_run_newer_than_an_unknown_kind_has_no_result_yet() {
        val started = t0 + 2 * day
        val last = assertIs<MlLastTraining.NoResult>(lastTraining(MlTrainingRecord(started, "1|$t0|A_LATER_KIND||||")))
        assertEquals(started, last.startedAtMs)
    }

    @Test
    fun an_unknown_kind_shows_its_own_time_not_the_time_of_the_last_start() {
        val last = assertIs<MlLastTraining.Done>(lastTraining(MlTrainingRecord(t0 - hour, "1|$t0|A_LATER_KIND||||")))
        assertEquals(t0, last.startedAtMs)
    }

    @Test
    fun an_unknown_kind_with_an_unreadable_time_shows_no_time() {
        val last = assertIs<MlLastTraining.Done>(lastTraining(MlTrainingRecord(t0, "2|x|A_LATER_KIND|||")))
        assertEquals(MlTrainingResult.OTHER, last.result)
        assertNull(last.startedAtMs)
    }

    @Test
    fun an_unknown_kind_without_a_start_time_has_no_time() {
        val last = assertIs<MlLastTraining.Done>(lastTraining(MlTrainingRecord(0L, "2|x|A_LATER_KIND|||")))
        assertEquals(MlTrainingResult.OTHER, last.result)
        assertNull(last.startedAtMs)
    }

    // ---- next run -------------------------------------------------------------------------------

    @Test
    fun plugin_off_comes_first_then_no_engine() {
        assertEquals(MlTrainingNext.PluginOff, nextTraining(pluginOn = false, kernelAvailable = false, registry = empty, lastStartMs = 0L, nowMs = t0))
        assertEquals(MlTrainingNext.NoEngine, nextTraining(pluginOn = true, kernelAvailable = false, registry = empty, lastStartMs = 0L, nowMs = t0))
    }

    @Test
    fun a_first_run_can_start_now() {
        assertEquals(MlTrainingNext.CanStartNow, nextTraining(true, true, empty, lastStartMs = 0L, nowMs = t0))
    }

    @Test
    fun the_next_run_waits_24_hours_after_the_last_start() {
        assertEquals(
            MlTrainingNext.NotBefore(t0 + TrainingRules.MIN_INTERVAL_MS),
            nextTraining(true, true, empty, lastStartMs = t0, nowMs = t0 + hour),
        )
        assertEquals(MlTrainingNext.CanStartNow, nextTraining(true, true, empty, lastStartMs = t0, nowMs = t0 + day))
    }

    @Test
    fun a_start_time_far_in_the_future_does_not_block() {
        // Same rule as the worker: a stored start more than a few minutes ahead counts as none.
        assertEquals(MlTrainingNext.CanStartNow, nextTraining(true, true, empty, lastStartMs = t0 + day, nowMs = t0))
    }

    @Test
    fun a_model_in_silent_evaluation_with_no_evidence_holds_its_place_until_the_latest_end() {
        // No evidence stored yet: the model keeps its place, and the screen shows the latest end
        // (28 days + the evidence grace). The worker may free the place earlier once it is judged.
        val registry = known(syntheticEntry("shadow-1", ModelState.SHADOW, createdAtMs = t0, shadowStartedAtMs = t0))
        assertEquals(
            MlTrainingNext.HeldUntil(t0 + TrainingRules.MAX_SHADOW_HOLD_MS),
            nextTraining(true, true, registry, lastStartMs = t0, nowMs = t0 + 2 * day),
        )
        assertEquals(
            MlTrainingNext.HeldUntil(t0 + TrainingRules.MAX_SHADOW_HOLD_MS),
            nextTraining(true, true, registry, lastStartMs = t0, nowMs = t0 + 14 * day),
        )
        // The hold is over: a run can start.
        assertEquals(
            MlTrainingNext.CanStartNow,
            nextTraining(true, true, registry, lastStartMs = t0, nowMs = t0 + TrainingRules.MAX_SHADOW_HOLD_MS),
        )
    }

    @Test
    fun the_later_wait_is_shown() {
        // The hold ends in 1 hour, the 24 hour rule ends later: the 24 hour rule is the real date.
        val registry = known(syntheticEntry("shadow-1", ModelState.SHADOW, createdAtMs = t0, shadowStartedAtMs = t0))
        val now = t0 + TrainingRules.MAX_SHADOW_HOLD_MS - hour
        val lastStart = now - hour
        assertEquals(MlTrainingNext.NotBefore(lastStart + TrainingRules.MIN_INTERVAL_MS), nextTraining(true, true, registry, lastStart, now))
    }

    @Test
    fun an_active_model_alone_does_not_hold() {
        val registry = known(syntheticEntry("active-1", ModelState.ACTIVE, createdAtMs = t0))
        assertEquals(MlTrainingNext.CanStartNow, nextTraining(true, true, registry, lastStartMs = 0L, nowMs = t0 + day))
    }

    @Test
    fun an_unreadable_list_is_said_when_no_wait_applies() {
        assertEquals(MlTrainingNext.ListNotReadable, nextTraining(true, true, RegistryStatus.NotReadable, lastStartMs = 0L, nowMs = t0))
        assertEquals(
            MlTrainingNext.NotBefore(t0 + TrainingRules.MIN_INTERVAL_MS),
            nextTraining(true, true, RegistryStatus.NotReadable, lastStartMs = t0, nowMs = t0 + hour),
        )
    }

    @Test
    fun the_section_uses_the_status_of_the_model_path() {
        val status = MlServingStatus(
            host = MlModelHost.AIMI,
            kernelAvailable = false,
            pluginOn = true,
            switchOn = false,
            registry = empty,
            outcomeCounts = emptyMap(),
            lastOutcome = null,
            folder = MlModelLocation(anchor = "/synthetic/Documents", rootRelative = "AAPS/ml/aimi"),
        )
        val section = status.toTrainingSection(MlTrainingRecord(lastStartMs = 0L, outcomeText = ""), nowMs = t0)
        assertEquals(MlTrainingSection(MlLastTraining.Never, MlTrainingNext.NoEngine), section)
    }
}
