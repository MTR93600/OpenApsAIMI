// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.ml.value.ModelGestureResult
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
    )

    private val readyRow = MlModelRow(shortId = "ready-short…", state = ModelState.READY, modelId = "ready-full-synthetic-id")
    private val activeRow = MlModelRow(shortId = "active-1", state = ModelState.ACTIVE, modelId = "active-1")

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
        for (switch in MlSwitchState.entries) {
            for (active in listOf(null, "active-1")) {
                val lines = turnOnDialogLines(switch, active)
                assertEquals(MlTurnOnLine.WHAT_CHANGES, lines.first(), "$switch $active")
                assertTrue(MlTurnOnLine.HOW_TO_UNDO in lines, "$switch $active")
                assertTrue(MlTurnOnLine.AUTO_ROLLBACK in lines, "$switch $active")
                // The medical note is the last thing read before the buttons.
                assertEquals(MlTurnOnLine.NOT_MEDICAL_ADVICE, lines.last(), "$switch $active")
                assertEquals(lines.size, lines.toSet().size, "no line twice")
            }
        }
    }

    @Test
    fun the_dialog_says_when_the_model_will_not_be_used_yet() {
        assertTrue(MlTurnOnLine.SWITCH_OFF in turnOnDialogLines(MlSwitchState.OFF, null))
        assertFalse(MlTurnOnLine.PLUGIN_OFF in turnOnDialogLines(MlSwitchState.OFF, null))
        assertTrue(MlTurnOnLine.PLUGIN_OFF in turnOnDialogLines(MlSwitchState.ON_PLUGIN_OFF, null))
        assertFalse(MlTurnOnLine.SWITCH_OFF in turnOnDialogLines(MlSwitchState.ON_PLUGIN_OFF, null))
        val on = turnOnDialogLines(MlSwitchState.ON, null)
        assertFalse(MlTurnOnLine.SWITCH_OFF in on)
        assertFalse(MlTurnOnLine.PLUGIN_OFF in on)
    }

    @Test
    fun the_dialog_names_the_model_it_replaces() {
        assertTrue(MlTurnOnLine.REPLACES_ACTIVE in turnOnDialogLines(MlSwitchState.ON, "active-1"))
        assertFalse(MlTurnOnLine.REPLACES_ACTIVE in turnOnDialogLines(MlSwitchState.ON, null))
    }

    @Test
    fun the_turn_on_dialog_carries_the_full_id_and_the_active_model() {
        val model = section(switch = MlSwitchState.OFF, rows = listOf(activeRow, readyRow), activeId = "active-1")
        val dialog = assertIs<MlModelDialog.TurnOn>(dialogFor(MlModelAction.TURN_ON, readyRow, model))
        assertEquals("ready-full-synthetic-id", dialog.modelId)
        assertEquals("ready-short…", dialog.shortId)
        assertEquals("active-1", dialog.activeShortId)
        assertEquals(turnOnDialogLines(MlSwitchState.OFF, "active-1"), dialog.lines)
    }

    @Test
    fun the_turn_off_dialog_names_the_active_model() {
        val model = section(rows = listOf(activeRow), activeId = "active-1")
        assertEquals(MlModelDialog.TurnOff("active-1"), dialogFor(MlModelAction.TURN_OFF, activeRow, model))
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
            val notice = MlGestureNotice(MlModelAction.TURN_ON, result)
            assertEquals(result != ModelGestureResult.DONE, notice.isError, "$result")
        }
        // Off, but the list could not be saved: the user must see it.
        assertTrue(MlGestureNotice(MlModelAction.TURN_OFF, ModelGestureResult.OFF_LIST_NOT_SAVED).isError)
    }
}
