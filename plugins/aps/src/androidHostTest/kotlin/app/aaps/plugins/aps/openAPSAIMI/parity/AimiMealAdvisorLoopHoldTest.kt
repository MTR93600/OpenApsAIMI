package app.aaps.plugins.aps.openAPSAIMI.parity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The explicit run of the meal advisor and the hold of the shell.
 *
 * The shell drops an SMB that comes too soon after the last bolus ("Max SMB frequency" of the
 * loop, `AimiLoopIntervalHold`). Until 2026-12-09 a tick whose advisor bolus was held still cleared
 * the command of the user, so the bolus the user asked for was lost. Now the command stays stored
 * when its bolus is held, and the next tick runs it again.
 *
 * This is only for a tick that made the advisor bolus. A tick that used up the command with no
 * advisor bolus clears it also when its SMB is held.
 *
 * The real tick runs in the replay rig, on `AimiReplayScenarios.mealAdvisorRunHeldByLoopInterval`
 * and `AimiReplayScenarios.mealAdvisorLimitLiftHeldByLoopInterval`. The rig makes the hold with the
 * same code as `OpenAPSAIMIPlugin.invoke`.
 */
class AimiMealAdvisorLoopHoldTest {

    private val scenario = AimiReplayScenarios.mealAdvisorRunHeldByLoopInterval

    private fun AimiScenarioEvidence.triggerWrites(tick: Int): List<Any?> = preferenceWrites[tick].filter { it.first == TRIGGER_KEY }.map { it.second }

    private fun AimiScenarioEvidence.advisorBolus(tick: Int): Boolean = ticks[tick].says("MEAL_ADVISOR_DIRECT_SEND (Explicit)")

    private fun AimiScenarioEvidence.limitsRaised(tick: Int): Boolean = ticks[tick].says("MaxSMB raised to 30U")

    private fun measured(name: String, scenario: AimiReplayScenario): Pair<AimiScenarioEvidence, AimiRigSession> {
        val session = AimiReplayRig.record(scenario, recording = false)
        val evidence = AimiScenarioEvidence(scenario, session)
        writeReport(name, evidence, session)
        return evidence to session
    }

    @Test
    fun `a held advisor bolus keeps the command and the next tick gives it one time`() {
        val session = AimiReplayRig.record(scenario, recording = false)
        val evidence = AimiScenarioEvidence(scenario, session)
        writeReport("new-rule", evidence, session)

        // Tick 0: the tick gives the advisor bolus, the shell holds it and keeps the command.
        val asked = session.heldSmbUnits[0]
        assertNotNull("tick 0: the shell holds the SMB of the tick", asked)
        assertTrue("tick 0: the tick ran the explicit command", evidence.advisorBolus(0) && evidence.ticks[0].says("Trigger Consumed"))
        assertEquals("tick 0: no SMB goes out", 0.0, evidence.ticks[0].units)
        assertTrue("tick 0: the reason says the bolus is kept", evidence.ticks[0].reason.contains("Meal Advisor bolus kept for the next loop run"))
        assertEquals("tick 0: the command is not cleared", emptyList<Any?>(), evidence.triggerWrites(0))

        // Tick 1: outside the interval. The tick runs the command again, the bolus goes out, the command is cleared.
        assertNull("tick 1: no hold", session.heldSmbUnits[1])
        assertTrue("tick 1: the tick runs the explicit command again", evidence.advisorBolus(1))
        assertEquals("tick 1: the bolus is the one tick 0 asked for (the insulin on board is the same but for its decay)", asked!!, evidence.ticks[1].units!!, 0.1)
        assertTrue("tick 1: an SMB goes out", evidence.ticks[1].smb)
        assertEquals("tick 1: the command is cleared", listOf<Any?>(false), evidence.triggerWrites(1))

        // Ticks 2 and 3: the command is gone. No advisor bolus comes again.
        for (tick in 2..3) {
            assertNull("tick $tick: no hold", session.heldSmbUnits[tick])
            assertFalse("tick $tick: no explicit run", evidence.advisorBolus(tick) || evidence.ticks[tick].says("Trigger Consumed"))
            assertFalse("tick $tick: no advisor bolus of any kind", evidence.ticks[tick].says("MEAL_ADVISOR_DIRECT_SEND"))
            assertEquals("tick $tick: the command is not written", emptyList<Any?>(), evidence.triggerWrites(tick))
        }
        assertEquals("the explicit advisor bolus goes out on one tick only", listOf(1), (0..3).filter { evidence.advisorBolus(it) && evidence.ticks[it].smb })
    }

    @Test
    fun `twin with the old rule - the held advisor bolus was lost`() {
        val session = AimiReplayRig.record(scenario, recording = false, holdDropsCommand = true)
        val evidence = AimiScenarioEvidence(scenario, session)
        writeReport("old-rule", evidence, session)

        assertNotNull("tick 0: the shell holds the SMB of the tick", session.heldSmbUnits[0])
        assertEquals("tick 0: no SMB goes out", 0.0, evidence.ticks[0].units)
        assertEquals("tick 0: the command is cleared all the same", listOf<Any?>(false), evidence.triggerWrites(0))
        assertEquals("no tick gives the advisor bolus", emptyList<Int>(), (0..3).filter { evidence.ticks[it].says("MEAL_ADVISOR_DIRECT_SEND") && evidence.ticks[it].smb })
    }

    /**
     * The command with an estimate too small for an advisor bolus: the tick uses up the command where
     * it raises the SMB limits of this one tick, and the SMB is the one of the normal SMB logic. When
     * the shell holds that SMB, the command is cleared all the same: no advisor bolus was lost, and
     * the raised limits must not come back on a later tick.
     */
    @Test
    fun `a held SMB that is not an advisor bolus clears the command and the raised limits do not come back`() {
        val (evidence, session) = measured("limit-lift-held", AimiReplayScenarios.mealAdvisorLimitLiftHeldByLoopInterval)
        val (notHeld, notHeldSession) = measured("limit-lift-not-held", AimiReplayScenarios.mealAdvisorLimitLift)
        val (noCommand, _) = measured("small-estimate-no-command", AimiReplayScenarios.smallEstimateWithoutCommand)

        // Tick 5 is the first tick that sees the command. It makes no advisor bolus and raises the limits.
        assertEquals("the screen writes the command while tick 4 runs", listOf<Any?>(true), evidence.triggerWrites(4))
        assertTrue("tick 5: the limits are raised", evidence.limitsRaised(5))
        assertFalse("tick 5: no advisor bolus", evidence.ticks[5].says("MEAL_ADVISOR_APPLIED") || evidence.ticks[5].says("Trigger Consumed"))
        val asked = session.heldSmbUnits[5]
        assertNotNull("tick 5: the shell holds the SMB of the tick", asked)
        assertEquals("tick 5: no SMB goes out", 0.0, evidence.ticks[5].units)
        assertTrue("tick 5: the reason says the SMB is held", evidence.ticks[5].reason.contains("held: still inside the 3 min SMB interval"))
        assertFalse("tick 5: the reason does not say a bolus is kept", evidence.ticks[5].reason.contains("Meal Advisor bolus kept"))
        assertEquals("tick 5: the command is cleared", listOf<Any?>(false), evidence.triggerWrites(5))

        // The ticks after it have no command: no raised limits, no hold, and the same dose as the twin with no command.
        for (tick in 6..7) {
            assertFalse("tick $tick: the limits are not raised again", evidence.limitsRaised(tick))
            assertNull("tick $tick: no hold", session.heldSmbUnits[tick])
            assertEquals("tick $tick: the command is not written", emptyList<Any?>(), evidence.triggerWrites(tick))
            assertEquals("tick $tick: the SMB of the twin with no command", noCommand.ticks[tick].units, evidence.ticks[tick].units)
        }
        assertEquals("the limits are raised on one tick only", listOf(5), evidence.ticks.indices.filter { evidence.limitsRaised(it) })

        // The same session with no hold step: tick 5 gives the SMB the held tick asked for, and clears the command.
        assertTrue("no hold step: no tick is held", notHeldSession.heldSmbUnits.all { it == null })
        assertEquals("no hold step: tick 5 gives the SMB that the held tick asked for", asked, notHeld.ticks[5].units)
        assertEquals("no hold step: tick 5 clears the command", listOf<Any?>(false), notHeld.triggerWrites(5))
        assertEquals("no hold step: the limits are raised on tick 5 only", listOf(5), notHeld.ticks.indices.filter { notHeld.limitsRaised(it) })
        assertTrue("the twin with no command never raises the limits", noCommand.ticks.indices.none { noCommand.limitsRaised(it) })
    }

    /** The bolus of each tick as a file, for the person who wants to see the runs side by side. */
    private fun writeReport(name: String, evidence: AimiScenarioEvidence, session: AimiRigSession) {
        val file = File("build/reports/aimi-dose-lock/meal-advisor-loop-hold-$name.txt")
        file.parentFile.mkdirs()
        file.writeText(
            evidence.ticks.indices.joinToString("\n") { tick ->
                "tick $tick: units=${evidence.ticks[tick].units} rate=${evidence.ticks[tick].rate} duration=${evidence.ticks[tick].duration} " +
                    "held=${session.heldSmbUnits.getOrNull(tick)} advisorBolus=${evidence.ticks[tick].says("MEAL_ADVISOR_DIRECT_SEND")} " +
                    "limitsRaised=${evidence.limitsRaised(tick)} " +
                    "triggerWrites=${evidence.triggerWrites(tick)}"
            } + "\n",
        )
    }

    private companion object {

        const val TRIGGER_KEY = "aimi_meal_advisor_trigger"
    }
}
