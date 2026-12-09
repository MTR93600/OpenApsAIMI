package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorInput
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorState
import app.aaps.plugins.aps.openAPSAIMI.comparison.effectsOfSimulatedTick
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import app.aaps.plugins.aps.openAPSAIMI.tpo.JsonBackedPreferences
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shell side of the commands of a tick: an Ack clears a command of the user only when the
 * stored command is still the one the tick saw, a database command goes to its runner, and a
 * simulated tick applies neither.
 */
class AimiTickCommandsTest {

    private val firstCommandAt = 1_773_133_020_000.0
    private val secondCommandAt = 1_773_133_320_000.0

    private fun preferencesWithCommand(carbsG: Double, atRaw: Double): JsonBackedPreferences = JsonBackedPreferences(InMemoryAimiStorage()).also {
        it.put(DoubleKey.OApsAIMILastEstimatedCarbs, carbsG)
        it.put(DoubleKey.OApsAIMILastEstimatedCarbTime, atRaw)
        it.put(BooleanKey.OApsAIMIMealAdvisorTrigger, true)
    }

    @Test
    fun theAckOfTheStoredCommandClearsTheTrigger() {
        val preferences = preferencesWithCommand(60.0, firstCommandAt)
        val seenByTheTick = AimiMealAdvisorState(AimiMealAdvisorInput.read(preferences))

        assertTrue(AimiTickAckApplier(preferences).apply(seenByTheTick.consumeTrigger().id))

        assertFalse(preferences.get(BooleanKey.OApsAIMIMealAdvisorTrigger))
        // The estimate stays: only the command is used up.
        assertEquals(60.0, preferences.get(DoubleKey.OApsAIMILastEstimatedCarbs))
        assertEquals(firstCommandAt, preferences.get(DoubleKey.OApsAIMILastEstimatedCarbTime))
    }

    /** The Ack of an advisor bolus has its own name. The shell clears the same preference with it. */
    @Test
    fun theAckOfAnAdvisorBolusClearsTheTriggerTheSameWay() {
        val preferences = preferencesWithCommand(60.0, firstCommandAt)
        val seenByTheTick = AimiMealAdvisorState(AimiMealAdvisorInput.read(preferences))

        val ack = seenByTheTick.consumeTriggerForAdvisorBolus()
        assertFalse(seenByTheTick.triggerPending)
        assertEquals(AimiMealAdvisorInput.TRIGGER_AFTER_BOLUS_ACK_PREFIX + AimiMealAdvisorInput.commandIdOf(firstCommandAt), ack.id)
        assertFalse(ack.id.startsWith(AimiMealAdvisorInput.TRIGGER_ACK_PREFIX))
        assertTrue(AimiTickAckApplier(preferences).apply(ack.id))

        assertFalse(preferences.get(BooleanKey.OApsAIMIMealAdvisorTrigger))
        assertEquals(60.0, preferences.get(DoubleKey.OApsAIMILastEstimatedCarbs))
        assertEquals(firstCommandAt, preferences.get(DoubleKey.OApsAIMILastEstimatedCarbTime))
    }

    @Test
    fun theAckOfAnOlderCommandDoesNotClearACommandWrittenDuringTheTick() {
        val acksOfTheTick = listOf<(AimiMealAdvisorState) -> AimiTickEffect.Ack>({ it.consumeTrigger() }, { it.consumeTriggerForAdvisorBolus() })
        for (ackOf in acksOfTheTick) {
            val preferences = preferencesWithCommand(60.0, firstCommandAt)
            val seenByTheTick = AimiMealAdvisorState(AimiMealAdvisorInput.read(preferences))
            val ack = ackOf(seenByTheTick)
            // The screen confirms a second estimate while the tick runs: the carbs, the time, the trigger.
            preferences.put(DoubleKey.OApsAIMILastEstimatedCarbs, 40.0)
            preferences.put(DoubleKey.OApsAIMILastEstimatedCarbTime, secondCommandAt)
            preferences.put(BooleanKey.OApsAIMIMealAdvisorTrigger, true)

            assertTrue(AimiTickAckApplier(preferences).apply(ack.id))

            assertTrue(preferences.get(BooleanKey.OApsAIMIMealAdvisorTrigger))
            assertEquals(40.0, preferences.get(DoubleKey.OApsAIMILastEstimatedCarbs))
            // The next tick sees the second command whole.
            val next = AimiMealAdvisorInput.read(preferences)
            assertTrue(next.triggerPending)
            assertEquals(40.0, next.estimatedCarbsG)
            assertEquals(secondCommandAt.toLong(), next.estimatedAtMs)
        }
    }

    @Test
    fun aStaleEstimateAndItsTriggerAreClearedByTheTwoAcksOfOneTick() {
        val preferences = preferencesWithCommand(45.0, firstCommandAt)
        val seenByTheTick = AimiMealAdvisorState(AimiMealAdvisorInput.read(preferences))
        val acks = AimiTickAckApplier(preferences)

        // The order of the tick: the stale estimate first, then the trigger.
        val estimateAck = seenByTheTick.dropEstimate()
        val triggerAck = seenByTheTick.consumeTrigger()
        assertEquals(0.0, seenByTheTick.estimatedCarbsG)
        assertEquals(0L, seenByTheTick.estimatedAtMs)
        assertTrue(acks.apply(estimateAck.id))
        assertTrue(acks.apply(triggerAck.id))

        assertEquals(0.0, preferences.get(DoubleKey.OApsAIMILastEstimatedCarbs))
        assertEquals(0.0, preferences.get(DoubleKey.OApsAIMILastEstimatedCarbTime))
        assertFalse(preferences.get(BooleanKey.OApsAIMIMealAdvisorTrigger))
    }

    @Test
    fun theAckOfAStaleEstimateDoesNotClearANewerEstimate() {
        val preferences = preferencesWithCommand(45.0, firstCommandAt)
        val seenByTheTick = AimiMealAdvisorState(AimiMealAdvisorInput.read(preferences))
        val estimateAck = seenByTheTick.dropEstimate()
        val triggerAck = seenByTheTick.consumeTrigger()
        preferences.put(DoubleKey.OApsAIMILastEstimatedCarbs, 40.0)
        preferences.put(DoubleKey.OApsAIMILastEstimatedCarbTime, secondCommandAt)

        val acks = AimiTickAckApplier(preferences)
        assertTrue(acks.apply(estimateAck.id))
        assertTrue(acks.apply(triggerAck.id))

        assertEquals(40.0, preferences.get(DoubleKey.OApsAIMILastEstimatedCarbs))
        assertEquals(secondCommandAt, preferences.get(DoubleKey.OApsAIMILastEstimatedCarbTime))
        assertTrue(preferences.get(BooleanKey.OApsAIMIMealAdvisorTrigger))
    }

    @Test
    fun anAckThisShellDoesNotKnowIsRefusedAndABrokenIdThrows() {
        val preferences = preferencesWithCommand(60.0, firstCommandAt)
        val acks = AimiTickAckApplier(preferences)

        assertFalse(acks.apply("advisor-7"))
        assertFailsWith<IllegalArgumentException> { acks.apply(AimiMealAdvisorInput.TRIGGER_ACK_PREFIX + "not a number") }
        assertFailsWith<IllegalArgumentException> { acks.apply(AimiMealAdvisorInput.TRIGGER_AFTER_BOLUS_ACK_PREFIX + "not a number") }
        assertTrue(preferences.get(BooleanKey.OApsAIMIMealAdvisorTrigger))
    }

    @Test
    fun aDatabaseCommandGoesToItsRunnerAndAnUnknownOneIsRefused() {
        val deleted = mutableListOf<String>()
        val runner = AimiTickDbCommandRunner(deleteModeNotesOnStop = { keywords -> deleted += keywords })
        val command = AimiTickDbCommands.deleteModeNotesOnStop(listOf("lunch", "sport"))

        assertTrue(runner.run(command.command, command.args))
        assertFalse(runner.run("dropEverything", emptyList()))

        assertEquals(listOf("lunch", "sport"), deleted)
    }

    @Test
    fun aSimulatedTickAppliesNoAckAndNoDatabaseCommand() {
        val record = AimiTickEffect.Record("stream", JsonObject(emptyMap()))
        val notify = AimiTickEffect.Notify("HYPO_RISK_ALARM", listOf("text"))
        val effects = listOf(
            AimiTickEffect.Ack(AimiMealAdvisorInput.TRIGGER_ACK_PREFIX + "0"),
            AimiTickEffect.Ack(AimiMealAdvisorInput.TRIGGER_AFTER_BOLUS_ACK_PREFIX + "0"),
            record,
            AimiTickDbCommands.deleteModeNotesOnStop(listOf("lunch")),
            notify,
        )

        assertEquals(listOf<AimiTickEffect.Output>(record, notify), effectsOfSimulatedTick(effects))
    }

    @Test
    fun theInputOfASimulatedTickHoldsNoCommandAndNoEstimate() {
        val none = AimiMealAdvisorInput.none()

        assertFalse(none.triggerPending)
        assertEquals(0.0, none.estimatedCarbsG)
        assertEquals(0L, none.estimatedAtMs)
        assertEquals(null, none.failure)
    }
}
