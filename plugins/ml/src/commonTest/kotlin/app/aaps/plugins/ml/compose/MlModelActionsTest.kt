// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.ml.serving.ModelGestureResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic values only: no real model, no real data. */
class MlModelActionsTest {

    private fun section(
        switch: MlSwitchState = MlSwitchState.ON,
        kernel: Boolean = true,
        rows: List<MlModelRow>,
        activeId: String? = null,
    ) = MlModelSection(
        kernelAvailable = kernel,
        switch = switch,
        registry = MlRegistryView.Models(rows, activeId, if (activeId == null) MlActiveUse.NONE else MlActiveUse.IN_USE),
        lastOutcome = null,
        outcomes = emptyList(),
        folderPath = "/synthetic/folder",
        folderIsFallback = false,
        host = MlModelHost.AIMI,
    )

    private fun smbSection(switch: MlSwitchState = MlSwitchState.ON, rows: List<MlModelRow>, activeId: String? = null) =
        section(switch = switch, rows = rows, activeId = activeId).copy(host = MlModelHost.OPENAPS_SMB)

    private val readyRow = MlModelRow(shortId = "ready-short…", state = ModelState.READY, modelId = "ready-full-synthetic-id")
    private val activeRow = MlModelRow(shortId = "active-1", state = ModelState.ACTIVE, modelId = "active-1")

    @Test
    fun the_smb_turn_on_dialog_says_the_limits_that_it_never_creates_an_smb_and_that_every_limit_still_applies() {
        for (switch in MlSwitchState.entries) {
            val lines = turnOnDialogLines(switch, null, MlModelHost.OPENAPS_SMB)
            for (needed in listOf(
                MlTurnOnLine.WHAT_CHANGES,
                MlTurnOnLine.SMB_LIMITS,
                MlTurnOnLine.SMB_NEVER_CREATES,
                MlTurnOnLine.SMB_HOST_LIMITS,
                MlTurnOnLine.HOW_TO_UNDO,
                MlTurnOnLine.AUTO_ROLLBACK,
                MlTurnOnLine.NOT_MEDICAL_ADVICE,
            )) {
                assertTrue(needed in lines, "$needed missing for $switch")
            }
            assertEquals(MlTurnOnLine.NOT_MEDICAL_ADVICE, lines.last())
        }
    }

    @Test
    fun the_aimi_turn_on_dialog_has_no_smb_lines() {
        val lines = turnOnDialogLines(MlSwitchState.ON, null, MlModelHost.AIMI)
        assertFalse(MlTurnOnLine.SMB_LIMITS in lines)
        assertFalse(MlTurnOnLine.SMB_NEVER_CREATES in lines)
        assertFalse(MlTurnOnLine.SMB_HOST_LIMITS in lines)
    }

    @Test
    fun a_dialog_and_its_notice_keep_the_host_of_the_card() {
        val model = smbSection(switch = MlSwitchState.OFF, rows = listOf(activeRow, readyRow), activeId = "active-1")
        val on = assertIs<MlModelDialog.TurnOn>(dialogFor(MlModelAction.TURN_ON, readyRow, model))
        assertEquals(MlModelHost.OPENAPS_SMB, on.host)
        assertEquals(turnOnDialogLines(MlSwitchState.OFF, "active-1", MlModelHost.OPENAPS_SMB), on.lines)
        assertEquals(MlModelDialog.TurnOff("active-1", MlModelHost.OPENAPS_SMB), dialogFor(MlModelAction.TURN_OFF, activeRow, model))
        assertEquals(MlModelHost.OPENAPS_SMB, MlGestureNotice(MlModelAction.TURN_OFF, ModelGestureResult.DONE, MlModelHost.OPENAPS_SMB).host)
    }

    @Test
    fun only_a_ready_row_can_be_turned_on_and_only_the_active_row_turned_off() {
        assertEquals(MlModelAction.TURN_ON, modelAction(ModelState.READY))
        assertEquals(MlModelAction.TURN_OFF, modelAction(ModelState.ACTIVE))
        for (state in listOf(ModelState.SHADOW, ModelState.RETIRED, ModelState.REJECTED, ModelState.QUARANTINED)) {
            assertNull(modelAction(state), "$state must have no button")
        }
    }

    @Test
    fun buttons_are_disabled_while_a_gesture_runs() {
        assertFalse(actionEnabled(MlModelAction.TURN_ON, kernelAvailable = true, working = true))
        assertFalse(actionEnabled(MlModelAction.TURN_OFF, kernelAvailable = true, working = true))
    }

    @Test
    fun turn_on_needs_the_engine_but_turn_off_never_does() {
        assertTrue(actionEnabled(MlModelAction.TURN_ON, kernelAvailable = true, working = false))
        assertFalse(actionEnabled(MlModelAction.TURN_ON, kernelAvailable = false, working = false))
        assertTrue(actionEnabled(MlModelAction.TURN_OFF, kernelAvailable = false, working = false))
    }

    @Test
    fun every_turn_on_dialog_says_what_changes_how_to_undo_the_rollback_and_the_medical_note() {
        for (host in MlModelHost.entries) for (switch in MlSwitchState.entries) {
            for (active in listOf(null, "active-1")) {
                val lines = turnOnDialogLines(switch, active, host)
                assertEquals(MlTurnOnLine.WHAT_CHANGES, lines.first(), "$host $switch $active")
                assertTrue(MlTurnOnLine.HOW_TO_UNDO in lines, "$host $switch $active")
                assertTrue(MlTurnOnLine.AUTO_ROLLBACK in lines, "$host $switch $active")
                // The medical note is the last thing read before the buttons.
                assertEquals(MlTurnOnLine.NOT_MEDICAL_ADVICE, lines.last(), "$host $switch $active")
                assertEquals(lines.size, lines.toSet().size, "no line twice")
            }
        }
    }

    @Test
    fun the_dialog_says_when_the_model_will_not_be_used_yet() {
        assertTrue(MlTurnOnLine.SWITCH_OFF in turnOnDialogLines(MlSwitchState.OFF, null, MlModelHost.AIMI))
        assertFalse(MlTurnOnLine.PLUGIN_OFF in turnOnDialogLines(MlSwitchState.OFF, null, MlModelHost.AIMI))
        assertTrue(MlTurnOnLine.PLUGIN_OFF in turnOnDialogLines(MlSwitchState.ON_PLUGIN_OFF, null, MlModelHost.AIMI))
        assertFalse(MlTurnOnLine.SWITCH_OFF in turnOnDialogLines(MlSwitchState.ON_PLUGIN_OFF, null, MlModelHost.AIMI))
        val on = turnOnDialogLines(MlSwitchState.ON, null, MlModelHost.AIMI)
        assertFalse(MlTurnOnLine.SWITCH_OFF in on)
        assertFalse(MlTurnOnLine.PLUGIN_OFF in on)
    }

    @Test
    fun the_dialog_names_the_model_it_replaces() {
        assertTrue(MlTurnOnLine.REPLACES_ACTIVE in turnOnDialogLines(MlSwitchState.ON, "active-1", MlModelHost.AIMI))
        assertFalse(MlTurnOnLine.REPLACES_ACTIVE in turnOnDialogLines(MlSwitchState.ON, null, MlModelHost.AIMI))
    }

    @Test
    fun the_turn_on_dialog_carries_the_full_id_and_the_active_model() {
        val model = section(switch = MlSwitchState.OFF, rows = listOf(activeRow, readyRow), activeId = "active-1")
        val dialog = assertIs<MlModelDialog.TurnOn>(dialogFor(MlModelAction.TURN_ON, readyRow, model))
        assertEquals("ready-full-synthetic-id", dialog.modelId)
        assertEquals("ready-short…", dialog.shortId)
        assertEquals("active-1", dialog.activeShortId)
        assertEquals(turnOnDialogLines(MlSwitchState.OFF, "active-1", MlModelHost.AIMI), dialog.lines)
    }

    @Test
    fun the_turn_off_dialog_names_the_active_model() {
        val model = section(rows = listOf(activeRow), activeId = "active-1")
        assertEquals(MlModelDialog.TurnOff("active-1", MlModelHost.AIMI), dialogFor(MlModelAction.TURN_OFF, activeRow, model))
    }

    @Test
    fun a_gesture_that_does_not_fit_the_row_opens_no_dialog() {
        val model = section(rows = listOf(activeRow, readyRow), activeId = "active-1")
        assertNull(dialogFor(MlModelAction.TURN_OFF, readyRow, model))
        assertNull(dialogFor(MlModelAction.TURN_ON, activeRow, model))
        val shadow = MlModelRow("s1", ModelState.SHADOW, "s1")
        assertNull(dialogFor(MlModelAction.TURN_ON, shadow, model))
    }

    @Test
    fun only_done_is_shown_as_a_success() {
        for (result in ModelGestureResult.entries) {
            val notice = MlGestureNotice(MlModelAction.TURN_ON, result, MlModelHost.AIMI)
            assertEquals(result != ModelGestureResult.DONE, notice.isError, "$result")
        }
        // Off, but the list could not be saved: the user must see it.
        assertTrue(MlGestureNotice(MlModelAction.TURN_OFF, ModelGestureResult.OFF_LIST_NOT_SAVED, MlModelHost.AIMI).isError)
    }

    // ---- direct trial (spec 7 D7-19) ----------------------------------------------------------

    private val shadowRow = MlModelRow(shortId = "shadow-1", state = ModelState.SHADOW, modelId = "shadow-1")

    private fun trial(allowed: Boolean = true, modelId: String? = null) = MlTrialView(
        allowed = allowed, modelId = modelId, shortId = modelId, startMs = null, stops = 0L, lastStopMs = null,
        lastStopReason = null, dailyShortId = null, daily = emptyList(), vetoEvents = null,
    )

    @Test
    fun with_the_trial_allowed_a_shadow_row_offers_use_now_right_after_training() {
        val model = section(rows = listOf(shadowRow, readyRow)).copy(trial = trial())
        assertEquals(MlModelAction.USE_NOW, rowAction(shadowRow, model))
        assertEquals(MlModelAction.USE_NOW, rowAction(readyRow, model))
        assertEquals(MlModelDialog.UseNow("shadow-1", "shadow-1", MlModelHost.AIMI), dialogFor(MlModelAction.USE_NOW, shadowRow, model))
        assertTrue(actionEnabled(MlModelAction.USE_NOW, kernelAvailable = true, working = false))
        assertFalse(actionEnabled(MlModelAction.USE_NOW, kernelAvailable = false, working = false))
    }

    @Test
    fun the_running_trial_row_offers_stop_and_the_other_rows_have_their_usual_button() {
        val model = section(rows = listOf(shadowRow, readyRow)).copy(trial = trial(modelId = "shadow-1"))
        assertEquals(MlModelAction.STOP_TRIAL, rowAction(shadowRow, model))
        assertEquals(MlModelDialog.StopTrial("shadow-1", MlModelHost.AIMI), dialogFor(MlModelAction.STOP_TRIAL, shadowRow, model))
        assertEquals(MlModelAction.TURN_ON, rowAction(readyRow, model))
        assertNull(dialogFor(MlModelAction.USE_NOW, readyRow, model))
    }

    @Test
    fun without_the_trial_setting_the_buttons_are_the_usual_ones() {
        for (t in listOf(null, trial(allowed = false))) {
            val model = section(rows = listOf(shadowRow, readyRow)).copy(trial = t)
            assertNull(rowAction(shadowRow, model))
            assertEquals(MlModelAction.TURN_ON, rowAction(readyRow, model))
        }
    }
}
