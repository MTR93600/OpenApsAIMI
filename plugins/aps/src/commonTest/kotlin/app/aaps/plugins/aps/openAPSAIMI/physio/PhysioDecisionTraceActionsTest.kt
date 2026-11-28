package app.aaps.plugins.aps.openAPSAIMI.physio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The loop decision is written into a physiology decision trace with three pure functions. They
 * give a new trace and leave the old one as it was, so the tick can work on its own copy.
 */
class PhysioDecisionTraceActionsTest {

    private val trace = PhysioDecisionTraceMTR(timestamp = 1_700_000_000_000L, source = "test")

    @Test
    fun theFinalDecisionIsSetAndTheOldTraceIsNotChanged() {
        val decided = trace.withFinalLoopDecisionType("tbr_down")

        assertEquals("tbr_down", decided.finalLoopDecisionType)
        assertNull(trace.finalLoopDecisionType)
        assertEquals(trace, decided.copy(finalLoopDecisionType = null))
    }

    @Test
    fun anSmbWithABasalActionIsADualDelivery() {
        val both = trace.withSmbActionType("smb").withBasalActionType("tbr_up")

        assertEquals("smb", both.smbActionType)
        assertEquals("tbr_up", both.basalActionType)
        assertEquals(listOf("dual_delivery", "dual_delivery_tbr_up"), both.decisionConflictFlags)
        // The order of the two writes does not matter.
        assertEquals(both, trace.withBasalActionType("tbr_up").withSmbActionType("smb"))
    }

    @Test
    fun anSmbAloneOrABasalActionAloneIsNoConflict() {
        assertEquals(emptyList(), trace.withSmbActionType("smb").decisionConflictFlags)
        assertEquals(emptyList(), trace.withSmbActionType("smb").withBasalActionType("none").decisionConflictFlags)
        assertEquals(emptyList(), trace.withSmbActionType("none").withBasalActionType("suspend").decisionConflictFlags)
    }

    @Test
    fun aLaterWriteTakesTheConflictAwayAgain() {
        val both = trace.withSmbActionType("smb").withBasalActionType("suspend")

        assertEquals(listOf("dual_delivery", "dual_delivery_suspend"), both.decisionConflictFlags)
        assertEquals(emptyList(), both.withSmbActionType("none").decisionConflictFlags)
    }
}
