package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorInput
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorState
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import app.aaps.plugins.aps.openAPSAIMI.tpo.JsonBackedPreferences
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The hold of an SMB inside the SMB interval of the loop, and the meal advisor command of the user:
 * a held tick does not clear the command when its SMB is the advisor bolus, every other tick clears
 * it as before.
 */
class AimiLoopIntervalHoldTest {

    private val now = 1_773_133_200_000L
    private val twoMinutesAgo = now - 2 * 60_000L
    private val commandAt = 1_773_133_020_000.0

    private fun decision(units: Double?): RT = RT(algorithm = APSResult.Algorithm.AIMI, runningDynamicIsf = true, rate = 1.2, duration = 30, units = units)

    private fun preferencesWithCommand(): JsonBackedPreferences = JsonBackedPreferences(InMemoryAimiStorage()).also {
        it.put(DoubleKey.OApsAIMILastEstimatedCarbs, 60.0)
        it.put(DoubleKey.OApsAIMILastEstimatedCarbTime, commandAt)
        it.put(BooleanKey.OApsAIMIMealAdvisorTrigger, true)
    }

    /** Applies [effects] as the shell does before it gives the decision to the loop, with the real Ack applier. */
    private fun applyBeforeResult(preferences: JsonBackedPreferences, effects: List<AimiTickEffect.Output>) {
        val acks = AimiTickAckApplier(preferences)
        val handlers = object : AimiTickEffectHandlers {
            override fun ack(effect: AimiTickEffect.Ack) {
                assertTrue(acks.apply(effect.id))
            }
        }
        AimiTickEffectApplier(handlers) { effect, failure -> throw AssertionError("$effect failed", failure) }.applyBeforeResult(effects)
    }

    @Test
    fun anSmbInsideTheIntervalIsHeldAndOneOutsideIsNot() {
        val held = AimiLoopIntervalHold.decide(decision(units = 3.4), twoMinutesAgo, intervalMinutes = 3, nowMs = now)
        assertNotNull(held)
        assertEquals(3.4, held.units)
        assertEquals(3, held.intervalMinutes)

        assertNull(AimiLoopIntervalHold.decide(decision(units = 3.4), twoMinutesAgo, intervalMinutes = 2, nowMs = now))
        assertNull(AimiLoopIntervalHold.decide(decision(units = 3.4), lastBolusTimeMs = 0L, intervalMinutes = 3, nowMs = now))
    }

    @Test
    fun aHeldTickKeepsTheCommandWhenItsSmbIsTheAdvisorBolus() {
        val preferences = preferencesWithCommand()
        val record = AimiTickEffect.Record("stream", JsonObject(emptyMap()))
        val effects = listOf(AimiMealAdvisorState(AimiMealAdvisorInput.read(preferences)).consumeTriggerForAdvisorBolus(), record)
        val rt = decision(units = 3.4)

        val held = AimiLoopIntervalHold.decide(rt, twoMinutesAgo, intervalMinutes = 3, nowMs = now)
        assertNotNull(held)
        val toApply = AimiLoopIntervalHold.effectsToApply(effects, held)
        applyBeforeResult(preferences, toApply)
        AimiLoopIntervalHold.apply(rt, held, commandKept = AimiLoopIntervalHold.madeMealAdvisorBolus(effects))

        // Only the Ack of the command is taken out. The next tick sees the command whole.
        assertEquals(listOf<AimiTickEffect.Output>(record), toApply)
        assertEquals(0.0, rt.units)
        assertTrue(rt.reason.contains("SMB 3.4U held"))
        assertTrue(rt.reason.contains("Meal Advisor bolus kept for the next loop run"))
        val next = AimiMealAdvisorInput.read(preferences)
        assertTrue(next.triggerPending)
        assertEquals(60.0, next.estimatedCarbsG)
    }

    /**
     * The tick used up the command and made no advisor bolus for it: it only raised the SMB limits of
     * this tick, or it refused the command (exercise and low glucose). The held SMB is not a bolus
     * the user asked for, so the command is cleared as on a tick that is not held. It must not come
     * back on a later tick.
     */
    @Test
    fun aHeldTickThatMadeNoAdvisorBolusClearsTheCommand() {
        val preferences = preferencesWithCommand()
        val record = AimiTickEffect.Record("stream", JsonObject(emptyMap()))
        val effects = listOf(AimiMealAdvisorState(AimiMealAdvisorInput.read(preferences)).consumeTrigger(), record)
        val rt = decision(units = 1.8)

        val held = AimiLoopIntervalHold.decide(rt, twoMinutesAgo, intervalMinutes = 3, nowMs = now)
        assertNotNull(held)
        assertFalse(AimiLoopIntervalHold.madeMealAdvisorBolus(effects))
        val toApply = AimiLoopIntervalHold.effectsToApply(effects, held)
        applyBeforeResult(preferences, toApply)
        AimiLoopIntervalHold.apply(rt, held, commandKept = AimiLoopIntervalHold.madeMealAdvisorBolus(effects))

        assertEquals(effects, toApply)
        assertEquals(0.0, rt.units)
        assertEquals("; SMB 1.8U held: still inside the 3 min SMB interval", rt.reason.toString())
        assertFalse(preferences.get(BooleanKey.OApsAIMIMealAdvisorTrigger))
        assertFalse(AimiMealAdvisorInput.read(preferences).triggerPending)
    }

    @Test
    fun aTickThatIsNotHeldClearsTheCommandAsBefore() {
        val acksOfTheTick = listOf<(AimiMealAdvisorState) -> AimiTickEffect.Ack>({ it.consumeTrigger() }, { it.consumeTriggerForAdvisorBolus() })
        for (ackOf in acksOfTheTick) {
            val preferences = preferencesWithCommand()
            val effects = listOf<AimiTickEffect.Output>(ackOf(AimiMealAdvisorState(AimiMealAdvisorInput.read(preferences))))
            val rt = decision(units = 3.4)

            val held = AimiLoopIntervalHold.decide(rt, lastBolusTimeMs = now - 7 * 60_000L, intervalMinutes = 3, nowMs = now)
            applyBeforeResult(preferences, AimiLoopIntervalHold.effectsToApply(effects, held))

            assertNull(held)
            assertEquals(3.4, rt.units)
            assertFalse(preferences.get(BooleanKey.OApsAIMIMealAdvisorTrigger))
        }
    }

    /**
     * A tick that used up the command and then ended in an error: its decision is the safe hold,
     * which has no SMB, and the effects it had collected are still applied. So the command is
     * cleared, also inside the SMB interval. This did not change. The same holds for an advisor bolus
     * of 0 U: there is no SMB to hold.
     */
    @Test
    fun aTickThatEndedInAnErrorAfterItUsedUpTheCommandStillClearsIt() {
        for (safeHoldUnits in listOf<Double?>(null, 0.0)) {
            val preferences = preferencesWithCommand()
            val effects = listOf<AimiTickEffect.Output>(AimiMealAdvisorState(AimiMealAdvisorInput.read(preferences)).consumeTriggerForAdvisorBolus())
            val rt = decision(units = safeHoldUnits)

            val held = AimiLoopIntervalHold.decide(rt, twoMinutesAgo, intervalMinutes = 3, nowMs = now)
            applyBeforeResult(preferences, AimiLoopIntervalHold.effectsToApply(effects, held))

            assertNull(held)
            assertFalse(preferences.get(BooleanKey.OApsAIMIMealAdvisorTrigger))
        }
    }

    @Test
    fun aHeldTickWithNoCommandLosesNoEffectAndAStaleEstimateIsStillDropped() {
        val preferences = preferencesWithCommand()
        val seenByTheTick = AimiMealAdvisorState(AimiMealAdvisorInput.read(preferences))
        val estimateAck = seenByTheTick.dropEstimate()
        val record = AimiTickEffect.Record("stream", JsonObject(emptyMap()))
        val rt = decision(units = 0.4)

        val held = AimiLoopIntervalHold.decide(rt, twoMinutesAgo, intervalMinutes = 3, nowMs = now)
        assertNotNull(held)
        val effects = listOf(estimateAck, record)
        assertFalse(AimiLoopIntervalHold.madeMealAdvisorBolus(effects))
        assertEquals(effects, AimiLoopIntervalHold.effectsToApply(effects, held))

        AimiLoopIntervalHold.apply(rt, held, commandKept = false)
        assertEquals(0.0, rt.units)
        assertEquals("; SMB 0.4U held: still inside the 3 min SMB interval", rt.reason.toString())
    }
}
