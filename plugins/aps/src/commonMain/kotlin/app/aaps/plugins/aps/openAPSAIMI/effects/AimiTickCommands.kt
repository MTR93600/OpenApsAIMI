package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorInput

/**
 * The shell side of an [AimiTickEffect.Ack]: clears a command of the user that a tick has handled.
 * The tick never calls it.
 *
 * The rule: **the preference is cleared only when the stored command still has the id the tick
 * saw** (`AimiMealAdvisorInput.commandId`). A command the screen wrote while the tick ran has
 * another id: it is left as it is, and the next tick handles it whole.
 *
 * The check and the write are two steps, not one. A command the screen writes between the two can
 * still be cleared. This window is a few lines of code long; before, it was the whole tick.
 */
internal class AimiTickAckApplier(private val preferences: Preferences) {

    /**
     * Clears what the Ack with this [id] names, when the stored command still has the id in it.
     *
     * - `mealAdvisor.trigger:<id>` and `mealAdvisor.triggerAfterBolus:<id>` set the meal advisor
     *   trigger to false. They do the same here; the second name is for `AimiLoopIntervalHold`.
     * - `mealAdvisor.estimate:<id>` sets the stored carbs to 0, then the stored time to 0.
     *
     * @return false when [id] is not an Ack this shell knows: nothing is done then
     * @throws IllegalArgumentException when the command id in [id] is not a number. The caller reports it.
     */
    fun apply(id: String): Boolean {
        when {
            id.startsWith(AimiMealAdvisorInput.TRIGGER_ACK_PREFIX)             -> clearTrigger(id, AimiMealAdvisorInput.TRIGGER_ACK_PREFIX)

            id.startsWith(AimiMealAdvisorInput.TRIGGER_AFTER_BOLUS_ACK_PREFIX) -> clearTrigger(id, AimiMealAdvisorInput.TRIGGER_AFTER_BOLUS_ACK_PREFIX)

            id.startsWith(AimiMealAdvisorInput.ESTIMATE_ACK_PREFIX)            ->
                if (stillStored(id, AimiMealAdvisorInput.ESTIMATE_ACK_PREFIX)) {
                    preferences.put(DoubleKey.OApsAIMILastEstimatedCarbs, 0.0)
                    preferences.put(DoubleKey.OApsAIMILastEstimatedCarbTime, 0.0)
                }

            else                                                               -> return false
        }
        return true
    }

    private fun clearTrigger(id: String, prefix: String) {
        if (stillStored(id, prefix)) preferences.put(BooleanKey.OApsAIMIMealAdvisorTrigger, false)
    }

    private fun stillStored(id: String, prefix: String): Boolean {
        val commandId = requireNotNull(id.substring(prefix.length).toLongOrNull()) { "the Ack $id has no command id" }
        return commandId == AimiMealAdvisorInput.storedCommandId(preferences)
    }
}

/**
 * The database writes the tick asks the shell to make. This is the tick side: pure functions that
 * make a command. They write nothing. The shell gives each command to [AimiTickDbCommandRunner.run].
 */
internal object AimiTickDbCommands {

    /** A "stop" note is on: delete the last mode note of each key word. The key words are the arguments. */
    const val DELETE_MODE_NOTES_ON_STOP = "deleteModeNotesOnStop"

    /** @param keywords the key words of the modes a stop note ends, in the order the notes are deleted */
    fun deleteModeNotesOnStop(keywords: List<String>): AimiTickEffect.DbCommand = AimiTickEffect.DbCommand(DELETE_MODE_NOTES_ON_STOP, keywords)
}

/**
 * The shell side of [AimiTickDbCommands]: makes the database write a tick asked for, right after
 * the tick and before its decision is given to the loop. The tick gets no answer from it.
 *
 * @param deleteModeNotesOnStop deletes the last mode note of each key word, in order. It waits for the deletes.
 */
internal class AimiTickDbCommandRunner(private val deleteModeNotesOnStop: (keywords: List<String>) -> Unit) {

    /**
     * Makes the write of one command.
     *
     * @return false when [command] is not a command of [AimiTickDbCommands]: nothing is done then
     */
    fun run(command: String, args: List<String>): Boolean {
        when (command) {
            AimiTickDbCommands.DELETE_MODE_NOTES_ON_STOP -> deleteModeNotesOnStop(args)
            else                                         -> return false
        }
        return true
    }
}
