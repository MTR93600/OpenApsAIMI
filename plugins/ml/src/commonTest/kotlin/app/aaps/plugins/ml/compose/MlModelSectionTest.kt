// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import app.aaps.plugins.aimilearning.registry.ModelEntry
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.ml.aimi.MlAimiPath
import app.aaps.plugins.ml.residual.MlResidualPath
import app.aaps.plugins.ml.serving.MlLastAnswer
import app.aaps.plugins.ml.serving.MlModelLocation
import app.aaps.plugins.ml.serving.MlServingStatus
import app.aaps.plugins.ml.serving.ModelSnapshot
import app.aaps.plugins.ml.serving.RegistryStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic values only: no real model, no real data. */
class MlModelSectionTest {

    private val t0 = 1_800_000_000_000L

    private val docs = MlModelLocation(anchor = "/synthetic/Documents", rootRelative = "AAPS/ml/aimi")

    private fun entry(id: String, state: ModelState, createdAtMs: Long) = syntheticEntry(id, state, createdAtMs)

    private fun registry(vararg models: ModelEntry) = syntheticRegistry(*models)

    private fun status(
        kernel: Boolean = true,
        pluginOn: Boolean = true,
        switchOn: Boolean = false,
        registry: RegistryStatus = RegistryStatus.Known(registry(), activeBound = false, activeServed = false),
        counts: Map<String, Long> = emptyMap(),
        last: String? = null,
        folder: MlModelLocation = docs,
        lastAnswer: MlLastAnswer? = null,
        lastTickMs: Long? = null,
    ) = MlServingStatus(
        host = MlModelHost.AIMI,
        kernelAvailable = kernel,
        pluginOn = pluginOn,
        switchOn = switchOn,
        registry = registry,
        outcomeCounts = counts,
        lastOutcome = last,
        lastAnswer = lastAnswer,
        lastTickMs = lastTickMs,
        folder = folder,
    )

    /** The engine saw a run at [atMs] and [modelId] gave the value on it. */
    private fun answered(modelId: String, outcome: String = MlAimiPath.OUTCOME_TRIAL, atMs: Long = t0) =
        MlLastAnswer(modelId, outcome, atMs)

    @Test
    fun every_known_outcome_constant_has_its_own_kind() {
        val known = mapOf(
            MlAimiPath.OUTCOME_TRIAL to MlOutcomeKind.ANSWERED_TRIAL,
            MlAimiPath.OUTCOME_TRIAL_NOT_LOADED to MlOutcomeKind.TRIAL_NOT_LOADED,
            MlAimiPath.OUTCOME_ACTIVE to MlOutcomeKind.ANSWERED_ACTIVE,
            MlAimiPath.OUTCOME_SHADOW to MlOutcomeKind.ANSWERED_SHADOW,
            MlAimiPath.OUTCOME_SWITCH_OFF to MlOutcomeKind.SWITCH_OFF,
            MlAimiPath.OUTCOME_NOT_VALUE_HOST to MlOutcomeKind.NOT_VALUE_HOST,
            MlAimiPath.OUTCOME_BASELINE_ZERO to MlOutcomeKind.NO_HOST_SMB,
            MlAimiPath.OUTCOME_CONTEXT_UNKNOWN to MlOutcomeKind.CONTEXT_OFF,
            MlAimiPath.OUTCOME_NON_FINITE to MlOutcomeKind.NON_FINITE,
            MlAimiPath.OUTCOME_MAX_SMB_UNKNOWN to MlOutcomeKind.MAX_SMB_UNKNOWN,
            MlAimiPath.OUTCOME_ACTIVE_BLOCKED + ModelSnapshot.BLOCK_NOT_BOUND to MlOutcomeKind.ACTIVE_NOT_BOUND,
            MlAimiPath.OUTCOME_ACTIVE_BLOCKED + ModelSnapshot.BLOCK_STALE to MlOutcomeKind.ACTIVE_STALE,
        )
        known.forEach { (code, kind) -> assertEquals(kind, outcomeKind(code), code) }
        // One kind per constant: no two constants share a label.
        assertEquals(known.size, known.values.toSet().size)
    }

    /**
     * The runs where the trial really set the dose used to be filed under OTHER, the bucket for
     * codes the screen does not know - the most important ticks in the least readable row.
     */
    @Test
    fun a_run_the_trial_dosed_is_not_filed_under_other() {
        assertEquals(MlOutcomeKind.ANSWERED_TRIAL, outcomeKind(MlAimiPath.OUTCOME_TRIAL))
        assertEquals(MlOutcomeKind.TRIAL_NOT_LOADED, outcomeKind(MlAimiPath.OUTCOME_TRIAL_NOT_LOADED))

        val rows = outcomeRows(mapOf(MlAimiPath.OUTCOME_TRIAL to 12L, MlAimiPath.OUTCOME_ACTIVE to 3L))
        assertEquals(
            listOf(MlOutcomeKind.ANSWERED_TRIAL, MlOutcomeKind.ANSWERED_ACTIVE),
            rows.map { it.kind },
            "a dosed trial reads first, before the active model"
        )
        assertEquals(12L, rows.first().count)
    }

    @Test
    fun the_smb_outcomes_have_their_kinds() {
        assertEquals(MlOutcomeKind.ANSWERED_ACTIVE, outcomeKind(MlResidualPath.OUTCOME_ACTIVE))
        assertEquals(MlOutcomeKind.SWITCH_OFF, outcomeKind(MlResidualPath.OUTCOME_SWITCH_OFF))
        assertEquals(MlOutcomeKind.NO_HOST_SMB, outcomeKind(MlResidualPath.OUTCOME_BASELINE_ZERO))
        assertEquals(MlOutcomeKind.CONTEXT_OFF, outcomeKind(MlResidualPath.OUTCOME_CONTEXT_UNKNOWN))
        assertEquals(MlOutcomeKind.CONTEXT_OFF, outcomeKind(MlResidualPath.OUTCOME_CONTEXT_OFF + "NIGHT"))
        assertEquals(MlOutcomeKind.NO_MODEL, outcomeKind(MlResidualPath.OUTCOME_NO_MODEL + MlResidualPath.NOT_ACTIVE))
        assertEquals(MlOutcomeKind.MISSING_INPUT, outcomeKind(MlResidualPath.OUTCOME_FALLBACK + "REQUIRED_FEATURE_MISSING:10"))
        assertEquals(MlOutcomeKind.NON_FINITE, outcomeKind(MlResidualPath.OUTCOME_NON_FINITE))
        assertEquals(MlOutcomeKind.OTHER, outcomeKind(MlResidualPath.OUTCOME_NOT_RESIDUAL_HOST))
    }

    private fun smbStatus(
        kernel: Boolean = true,
        pluginOn: Boolean = true,
        switchOn: Boolean = true,
        registry: RegistryStatus,
    ) = MlServingStatus(
        host = MlModelHost.OPENAPS_SMB,
        kernelAvailable = kernel,
        pluginOn = pluginOn,
        switchOn = switchOn,
        registry = registry,
        outcomeCounts = emptyMap(),
        lastOutcome = null,
        folder = docs,
    )

    @Test
    fun the_smb_section_says_in_use_only_under_the_tick_rule() {
        val r = registry(entry("a1", ModelState.ACTIVE, t0))
        val served = smbStatus(registry = RegistryStatus.Known(r, activeBound = true, activeServed = true)).toModelSection()
        assertEquals(MlModelHost.OPENAPS_SMB, served.host)
        assertEquals(MlActiveUse.IN_USE, assertIs<MlRegistryView.Models>(served.registry).activeUse)

        val cases = listOf(
            smbStatus(registry = RegistryStatus.Known(r, activeBound = false, activeServed = false)) to MlActiveUse.NOT_BOUND,
            smbStatus(switchOn = false, registry = RegistryStatus.Known(r, activeBound = true, activeServed = true)) to MlActiveUse.SWITCH_OFF,
            smbStatus(pluginOn = false, registry = RegistryStatus.Known(r, activeBound = true, activeServed = true)) to MlActiveUse.PLUGIN_OFF,
            smbStatus(kernel = false, registry = RegistryStatus.Known(r, activeBound = true, activeServed = true)) to MlActiveUse.NO_ENGINE,
            smbStatus(registry = RegistryStatus.Known(r, activeBound = true, activeServed = false)) to MlActiveUse.NOT_SERVED,
        )
        cases.forEach { (status, use) -> assertEquals(use, assertIs<MlRegistryView.Models>(status.toModelSection().registry).activeUse) }
    }

    @Test
    fun the_smb_section_of_an_unreadable_registry_does_not_say_no_model() {
        assertEquals(MlRegistryView.NotReadable, smbStatus(registry = RegistryStatus.NotReadable).toModelSection().registry)
    }

    @Test
    fun prefixed_outcomes_go_to_their_group() {
        assertEquals(MlOutcomeKind.NO_MODEL, outcomeKind("no_model:NO_MODEL"))
        assertEquals(MlOutcomeKind.NO_MODEL, outcomeKind(MlAimiPath.OUTCOME_NO_MODEL + "NOT_LOADED"))
        assertEquals(MlOutcomeKind.MISSING_INPUT, outcomeKind("fallback:REQUIRED_FEATURE_MISSING:10"))
        assertEquals(MlOutcomeKind.KERNEL_FAILED, outcomeKind("kernel:INTERNAL"))
    }

    @Test
    fun errors_and_unknown_codes_are_other() {
        assertEquals(MlOutcomeKind.OTHER, outcomeKind("error:IllegalStateException"))
        assertEquals(MlOutcomeKind.OTHER, outcomeKind(MlAimiPath.OUTCOME_ERROR + "X"))
        assertEquals(MlOutcomeKind.OTHER, outcomeKind("active_blocked:something_new"))
        assertEquals(MlOutcomeKind.OTHER, outcomeKind("a_code_from_a_later_version"))
        assertEquals(MlOutcomeKind.OTHER, outcomeKind(""))
    }

    @Test
    fun rows_group_by_kind_keep_the_raw_codes_and_follow_the_kind_order() {
        val rows = outcomeRows(
            mapOf(
                "error:B" to 1L,
                MlAimiPath.OUTCOME_SWITCH_OFF to 40L,
                "no_model:NO_MODEL" to 5L,
                "no_model:NO_REGISTRY" to 7L,
                "error:A" to 1L,
                "made_up" to 3L,
                MlAimiPath.OUTCOME_SHADOW to 0L,
            )
        )
        assertEquals(listOf(MlOutcomeKind.SWITCH_OFF, MlOutcomeKind.NO_MODEL, MlOutcomeKind.OTHER), rows.map { it.kind })
        assertEquals(listOf(40L, 12L, 5L), rows.map { it.count })
        assertEquals(listOf(MlOutcomeCode("no_model:NO_REGISTRY", 7L), MlOutcomeCode("no_model:NO_MODEL", 5L)), rows[1].codes)
        // Sorted by count, then by name.
        assertEquals(listOf("made_up", "error:A", "error:B"), rows[2].codes.map { it.code })
    }

    @Test
    fun no_tick_since_start_gives_no_last_outcome_and_no_rows() {
        val section = status().toModelSection()
        assertNull(section.lastOutcome)
        assertTrue(section.outcomes.isEmpty())
    }

    @Test
    fun the_last_outcome_keeps_its_kind_and_raw_code() {
        val section = status(counts = mapOf("error:Boom" to 2L), last = "error:Boom").toModelSection()
        val last = section.lastOutcome
        assertEquals(MlOutcomeKind.OTHER, last?.kind)
        assertEquals(listOf(MlOutcomeCode("error:Boom", 2L)), last?.codes)
    }

    @Test
    fun the_switch_is_on_only_with_the_plugin_on() {
        assertEquals(MlSwitchState.OFF, status(switchOn = false).toModelSection().switch)
        assertEquals(MlSwitchState.OFF, status(switchOn = false, pluginOn = false).toModelSection().switch)
        assertEquals(MlSwitchState.ON, status(switchOn = true).toModelSection().switch)
        assertEquals(MlSwitchState.ON_PLUGIN_OFF, status(switchOn = true, pluginOn = false).toModelSection().switch)
    }

    @Test
    fun the_kernel_state_is_passed_as_it_is() {
        assertTrue(status(kernel = true).toModelSection().kernelAvailable)
        assertFalse(status(kernel = false).toModelSection().kernelAvailable)
    }

    @Test
    fun an_unreadable_registry_never_says_no_model() {
        assertEquals(MlRegistryView.NotReadable, status(registry = RegistryStatus.NotReadable).toModelSection().registry)
    }

    @Test
    fun an_empty_registry_says_no_model() {
        assertEquals(MlRegistryView.NoModel, status().toModelSection().registry)
    }

    @Test
    fun models_are_listed_active_first_then_challenger_then_the_others_newest_first() {
        val r = registry(
            entry("old-retired", ModelState.RETIRED, t0),
            entry("rejected-1", ModelState.REJECTED, t0 + 3),
            entry("shadow-1", ModelState.SHADOW, t0 + 5),
            entry("active-1", ModelState.ACTIVE, t0 + 2),
            entry("new-retired", ModelState.RETIRED, t0 + 1),
            entry("stopped-1", ModelState.QUARANTINED, t0 + 4),
        )
        val view = assertIs<MlRegistryView.Models>(
            status(switchOn = true, registry = RegistryStatus.Known(r, activeBound = true, activeServed = true)).toModelSection().registry
        )
        assertEquals(
            listOf("active-1", "shadow-1", "new-retired", "old-retired", "stopped-1", "rejected-1"),
            view.rows.map { it.shortId }
        )
        assertEquals(ModelState.ACTIVE, view.rows.first().state)
        assertEquals("active-1", view.activeModelId)
        assertEquals(MlActiveUse.IN_USE, view.activeUse)
    }

    private fun activeUse(
        switchOn: Boolean = true,
        pluginOn: Boolean = true,
        kernel: Boolean = true,
        bound: Boolean = true,
        served: Boolean = true,
    ): MlActiveUse {
        val r = registry(entry("active-1", ModelState.ACTIVE, t0))
        val section = status(kernel = kernel, pluginOn = pluginOn, switchOn = switchOn, registry = RegistryStatus.Known(r, bound, served)).toModelSection()
        return assertIs<MlRegistryView.Models>(section.registry).activeUse
    }

    @Test
    fun a_bound_active_model_is_in_use_only_when_every_condition_holds() {
        assertEquals(MlActiveUse.IN_USE, activeUse())
    }

    @Test
    fun a_bound_active_model_is_not_in_use_when_the_switch_is_off() {
        // The default setting: the tick returns switch_off before it looks at the registry.
        assertEquals(MlActiveUse.SWITCH_OFF, activeUse(switchOn = false))
        assertEquals(MlActiveUse.SWITCH_OFF, activeUse(switchOn = false, served = false))
    }

    @Test
    fun a_bound_active_model_is_not_in_use_when_the_plugin_is_off() {
        assertEquals(MlActiveUse.PLUGIN_OFF, activeUse(pluginOn = false))
    }

    @Test
    fun a_bound_active_model_is_not_in_use_without_the_engine() {
        assertEquals(MlActiveUse.NO_ENGINE, activeUse(kernel = false))
    }

    @Test
    fun a_bound_active_model_is_not_in_use_when_the_holder_does_not_serve_it() {
        assertEquals(MlActiveUse.NOT_SERVED, activeUse(served = false))
    }

    @Test
    fun not_bound_comes_before_the_other_reasons() {
        assertEquals(MlActiveUse.NOT_BOUND, activeUse(switchOn = false, kernel = false, bound = false, served = false))
    }

    @Test
    fun an_active_model_not_turned_on_here_is_shown_as_not_bound() {
        val r = registry(entry("active-1", ModelState.ACTIVE, t0))
        val view = assertIs<MlRegistryView.Models>(status(switchOn = true, registry = RegistryStatus.Known(r, activeBound = false, activeServed = false)).toModelSection().registry)
        assertEquals("active-1", view.activeModelId)
        assertEquals(MlActiveUse.NOT_BOUND, view.activeUse)
    }

    @Test
    fun no_active_model_gives_no_active_id() {
        val r = registry(entry("ready-1", ModelState.READY, t0))
        // A stale "bound" flag cannot make a model active when the registry has none.
        val view = assertIs<MlRegistryView.Models>(
            status(switchOn = true, registry = RegistryStatus.Known(r, activeBound = true, activeServed = true)).toModelSection().registry
        )
        assertNull(view.activeModelId)
        assertEquals(MlActiveUse.NONE, view.activeUse)
        assertEquals(listOf(MlModelRow("ready-1", ModelState.READY, "ready-1")), view.rows)
    }

    @Test
    fun long_model_ids_are_shortened() {
        assertEquals("short", shortModelId("short"))
        assertEquals("a".repeat(SHORT_ID_LENGTH), shortModelId("a".repeat(SHORT_ID_LENGTH)))
        assertEquals("a".repeat(SHORT_ID_LENGTH) + "…", shortModelId("a".repeat(SHORT_ID_LENGTH + 1)))
    }

    @Test
    fun the_folder_path_and_fallback_come_from_the_location() {
        val preferred = status().toModelSection()
        assertEquals("/synthetic/Documents/AAPS/ml/aimi", preferred.folderPath)
        assertFalse(preferred.folderIsFallback)

        val fallback = status(folder = MlModelLocation("/synthetic/app", "ml/aimi", isFallback = true)).toModelSection()
        assertEquals("/synthetic/app/ml/aimi", fallback.folderPath)
        assertTrue(fallback.folderIsFallback)

        val none = status(folder = MlModelLocation(null, "AAPS/ml/aimi", isFallback = true)).toModelSection()
        assertNull(none.folderPath)
        assertFalse(none.folderIsFallback)
    }

    private fun trial(modelId: String?, allowed: Boolean = true) = MlTrialView(
        allowed = allowed,
        modelId = modelId,
        shortId = modelId?.let { shortModelId(it) },
        startMs = modelId?.let { t0 },
        stops = 0L,
        lastStopMs = null,
        lastStopReason = null,
        dailyShortId = null,
        daily = emptyList(),
        vetoEvents = null,
    )

    /**
     * The fault these three tests close: the trial is kept in its own setting and never written to
     * the registry, so the section said "no model is in use" while the trial was setting the SMB.
     */
    @Test
    fun a_running_trial_is_named_instead_of_saying_that_no_model_is_used() {
        val known = RegistryStatus.Known(registry(entry("shadow-1", ModelState.SHADOW, t0)), activeBound = false, activeServed = false)

        val none = assertIs<MlRegistryView.Models>(status(switchOn = true, registry = known).toModelSection().registry)
        assertEquals(MlActiveUse.NONE, none.activeUse, "no trial: the registry has no ACTIVE model")
        assertNull(none.trialModelId)

        val production = status(switchOn = true, registry = known, lastAnswer = answered("shadow-1"), lastTickMs = t0)
        val running = assertIs<MlRegistryView.Models>(production.toModelSection(trial("shadow-1")).registry)
        assertEquals(MlActiveUse.DIRECT_TRIAL, running.activeUse)
        assertEquals("shadow-1", running.trialModelId)
    }

    /**
     * The worse half of the same fault. `MlAimiPath.compute` returns the answer of the trial model
     * before it reads the registry, so a trial beats an ACTIVE model too - and the screen named the
     * ACTIVE one, which is not the model deciding.
     */
    @Test
    fun a_trial_wins_over_an_active_model_and_the_screen_names_the_trial_model() {
        val r = registry(entry("active-1", ModelState.ACTIVE, t0 + 2), entry("shadow-1", ModelState.SHADOW, t0))
        val known = RegistryStatus.Known(r, activeBound = true, activeServed = true)

        assertEquals(MlActiveUse.IN_USE, assertIs<MlRegistryView.Models>(status(switchOn = true, registry = known).toModelSection().registry).activeUse)

        val production = status(switchOn = true, registry = known, lastAnswer = answered("shadow-1"), lastTickMs = t0)
        val running = assertIs<MlRegistryView.Models>(production.toModelSection(trial("shadow-1")).registry)
        assertEquals(MlActiveUse.DIRECT_TRIAL, running.activeUse, "the trial decides, not the ACTIVE model")
        assertEquals("shadow-1", running.trialModelId)
        assertEquals("active-1", running.activeModelId, "the ACTIVE model is still listed, it just does not decide")
    }

    /**
     * Turning the setting off takes the sentence back, because `MlAimiTrial.modelId()` stops naming
     * a model at the same moment the tick stops asking it.
     */
    @Test
    fun a_trial_that_is_not_allowed_decides_nothing() {
        val r = registry(entry("shadow-1", ModelState.SHADOW, t0))
        val base = status(switchOn = true, registry = RegistryStatus.Known(r, activeBound = false, activeServed = false))

        val off = assertIs<MlRegistryView.Models>(base.toModelSection(trial("shadow-1", allowed = false)).registry)
        assertEquals(MlActiveUse.NONE, off.activeUse)
        assertNull(off.trialModelId)

        val noModel = assertIs<MlRegistryView.Models>(base.toModelSection(trial(null)).registry)
        assertEquals(MlActiveUse.NONE, noModel.activeUse, "allowed, but no model on trial")
        assertNull(noModel.trialModelId)
    }

    /**
     * The row of the trial model used to keep its registry label, "silent evaluation, being watched,
     * its value is not used", one line under the sentence that says the trial sets the SMB. Only the
     * trial model is marked, and it is matched on the full id, not on the shortened one.
     */
    @Test
    fun only_the_row_of_the_trial_model_is_marked_as_on_trial() {
        val r = registry(entry("shadow-1", ModelState.SHADOW, t0 + 1), entry("shadow-2", ModelState.SHADOW, t0))
        val base = status(switchOn = true, registry = RegistryStatus.Known(r, activeBound = false, activeServed = false))

        assertTrue(assertIs<MlRegistryView.Models>(base.toModelSection().registry).rows.none { it.onTrial })

        val rows = assertIs<MlRegistryView.Models>(base.toModelSection(trial("shadow-1")).registry).rows
        assertEquals(listOf("shadow-1"), rows.filter { it.onTrial }.map { it.modelId })
        assertEquals(ModelState.SHADOW, rows.first { it.onTrial }.state, "the registry state is kept, the screen just does not print it")
    }

    /**
     * The point of the whole mechanism: being set up to answer is not being in production. These
     * three cases all had the screen announcing a trial that was setting nothing.
     */
    @Test
    fun a_trial_is_only_called_production_when_it_answered_the_last_run() {
        val known = RegistryStatus.Known(registry(entry("shadow-1", ModelState.SHADOW, t0)), activeBound = false, activeServed = false)
        val t = trial("shadow-1")

        val noRun = status(switchOn = true, registry = known)
        assertEquals(
            MlActiveUse.DIRECT_TRIAL_NO_RUN,
            assertIs<MlRegistryView.Models>(noRun.toModelSection(t).registry).activeUse,
            "no loop run yet: nothing is known, and saying it fails would be a lie"
        )

        // The tick ran and answered without the trial: this is OUTCOME_TRIAL_NOT_LOADED in the log.
        val ranWithout = status(switchOn = true, registry = known, lastAnswer = null, lastTickMs = t0 + 1)
        assertEquals(
            MlActiveUse.DIRECT_TRIAL_SILENT,
            assertIs<MlRegistryView.Models>(ranWithout.toModelSection(t).registry).activeUse
        )

        // An answer from an older run is not an answer on this one.
        val stale = status(switchOn = true, registry = known, lastAnswer = answered("shadow-1", atMs = t0), lastTickMs = t0 + 1)
        assertEquals(
            MlActiveUse.DIRECT_TRIAL_SILENT,
            assertIs<MlRegistryView.Models>(stale.toModelSection(t).registry).activeUse,
            "an answer counts only for the run it belongs to"
        )

        val fresh = status(switchOn = true, registry = known, lastAnswer = answered("shadow-1", atMs = t0 + 1), lastTickMs = t0 + 1)
        assertEquals(
            MlActiveUse.DIRECT_TRIAL,
            assertIs<MlRegistryView.Models>(fresh.toModelSection(t).registry).activeUse
        )
    }

    /** The same rule for the ACTIVE model: every setting right is not the same as having answered. */
    @Test
    fun an_active_model_that_did_not_answer_the_last_run_is_not_called_in_use() {
        val known = RegistryStatus.Known(registry(entry("active-1", ModelState.ACTIVE, t0)), activeBound = true, activeServed = true)

        assertEquals(
            MlActiveUse.IN_USE,
            assertIs<MlRegistryView.Models>(status(switchOn = true, registry = known).toModelSection().registry).activeUse,
            "before the first run the set up answer stands"
        )

        val silent = status(switchOn = true, registry = known, lastAnswer = null, lastTickMs = t0 + 1)
        assertEquals(MlActiveUse.NOT_ANSWERING, assertIs<MlRegistryView.Models>(silent.toModelSection().registry).activeUse)

        val answeredIt = status(
            switchOn = true, registry = known,
            lastAnswer = answered("active-1", MlAimiPath.OUTCOME_ACTIVE, t0 + 1), lastTickMs = t0 + 1,
        )
        assertEquals(MlActiveUse.IN_USE, assertIs<MlRegistryView.Models>(answeredIt.toModelSection().registry).activeUse)
    }

    /** The section carries the trial it decided with, so the block below the sentence cannot disagree. */
    @Test
    fun the_section_carries_the_trial_it_decided_with() {
        val r = registry(entry("shadow-1", ModelState.SHADOW, t0))
        val base = status(switchOn = true, registry = RegistryStatus.Known(r, activeBound = false, activeServed = false))
        val section = base.toModelSection(trial("shadow-1"))
        assertEquals("shadow-1", section.trial?.shortId)
        assertNull(base.toModelSection().trial, "a host with no trial carries none")
    }
}
