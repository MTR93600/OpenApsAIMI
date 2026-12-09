package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffect
import kotlinx.serialization.Serializable

/**
 * What one AIMI tick knows about the meal advisor: the command of the user ("give insulin for this
 * estimate") and the last carb estimate, read by the caller of `determine_basal` one time, just
 * before the tick, with `DetermineBasalaimiSMB2.mealAdvisorInputForTick`.
 *
 * The tick does not read these three preferences itself. So every stage of one tick sees the same
 * command and the same estimate, and a recorded tick can be run again with them. A command the
 * screen writes while the tick runs is seen by the next tick, whole.
 *
 * The tick does not clear the command or the estimate itself either. It gives back an
 * [AimiTickEffect.Ack] with [commandId], and the shell clears the preference only when the stored
 * command still has that id, see [triggerAckId] and [estimateAckId].
 *
 * The value cannot be changed after it is made. The tick works on a copy, see [AimiMealAdvisorState].
 *
 * @property triggerPending true when the user asked for the advisor bolus and no tick has handled it
 * yet (`BooleanKey.OApsAIMIMealAdvisorTrigger`).
 * @property commandId the name of the stored command: the raw bits of the stored estimate time. The
 * screen writes a new time with every command, so two commands do not have the same id.
 * @property estimatedCarbsG the last carb estimate in grams (`DoubleKey.OApsAIMILastEstimatedCarbs`).
 * @property estimatedAtMs when the estimate was confirmed, in milliseconds
 * (`DoubleKey.OApsAIMILastEstimatedCarbTime`). 0 when there is none.
 * @property failure null for a good input. Not null when the caller could not read the preferences:
 * the text says what failed, and the tick ends in a safe hold. See [failed].
 */
@Serializable
data class AimiMealAdvisorInput(
    val triggerPending: Boolean,
    val commandId: Long,
    val estimatedCarbsG: Double,
    val estimatedAtMs: Long,
    val failure: String? = null,
) {

    companion object {

        /**
         * The start of the id of the Ack that clears the command, when the tick gave no advisor bolus
         * for it. The command id follows.
         */
        const val TRIGGER_ACK_PREFIX: String = "mealAdvisor.trigger:"

        /**
         * The start of the id of the Ack that clears the command, when the tick made the advisor bolus
         * for it. The command id follows. The shell clears the same preference as for
         * [TRIGGER_ACK_PREFIX]. The name is another one so the shell can keep the command when it does
         * not give this bolus, see `AimiLoopIntervalHold`.
         */
        const val TRIGGER_AFTER_BOLUS_ACK_PREFIX: String = "mealAdvisor.triggerAfterBolus:"

        /** The start of the id of the Ack that clears a stale estimate. The command id follows. */
        const val ESTIMATE_ACK_PREFIX: String = "mealAdvisor.estimate:"

        /** How often [read] reads again when the screen wrote a new command while it was reading. */
        private const val MAX_READS = 3

        /**
         * The input made from the stored values.
         *
         * @param estimatedAtRaw the stored estimate time as it is stored, a `Double`. Its raw bits are the command id.
         */
        fun of(triggerPending: Boolean, estimatedCarbsG: Double, estimatedAtRaw: Double): AimiMealAdvisorInput = AimiMealAdvisorInput(
            triggerPending = triggerPending,
            commandId = commandIdOf(estimatedAtRaw),
            estimatedCarbsG = estimatedCarbsG,
            estimatedAtMs = estimatedAtRaw.toLong(),
        )

        /** The command id of a stored estimate time. */
        fun commandIdOf(estimatedAtRaw: Double): Long = estimatedAtRaw.toRawBits()

        /** The command id that is stored in [preferences] now. */
        fun storedCommandId(preferences: Preferences): Long = commandIdOf(preferences.get(DoubleKey.OApsAIMILastEstimatedCarbTime))

        /**
         * Reads the input from [preferences]. The three values are not written in one step by the
         * screen, so the command and the time are read before and after the estimate. When one of
         * them changed, the screen wrote a new command in between and the read is made again.
         *
         * @throws IllegalStateException when the values still change after [MAX_READS] reads.
         */
        fun read(preferences: Preferences): AimiMealAdvisorInput {
            repeat(MAX_READS) {
                val trigger = preferences.get(BooleanKey.OApsAIMIMealAdvisorTrigger)
                val time = preferences.get(DoubleKey.OApsAIMILastEstimatedCarbTime)
                val carbs = preferences.get(DoubleKey.OApsAIMILastEstimatedCarbs)
                val sameCommand = commandIdOf(preferences.get(DoubleKey.OApsAIMILastEstimatedCarbTime)) == commandIdOf(time) &&
                    preferences.get(BooleanKey.OApsAIMIMealAdvisorTrigger) == trigger
                if (sameCommand) return of(trigger, carbs, time)
            }
            throw IllegalStateException("the meal advisor command changed during $MAX_READS reads")
        }

        /**
         * No command and no estimate. Only for a caller that must not see the command of the user by
         * design, and it must say so where it uses this: a simulated tick (it must never use up the
         * real command), or a test of one stage of the tick. A real tick must pass what [read] gives.
         */
        fun none(): AimiMealAdvisorInput = AimiMealAdvisorInput(triggerPending = false, commandId = commandIdOf(0.0), estimatedCarbsG = 0.0, estimatedAtMs = 0L)

        /**
         * The input of a caller that could not read the preferences. It is not "no command": the
         * tick must not go on as if the user had asked for nothing. The tick throws on it at its
         * start and ends in its safe hold, as when the failed read was inside the tick.
         *
         * @param cause what failed, for the log and the reason of the safe hold.
         */
        fun failed(cause: String): AimiMealAdvisorInput = none().copy(failure = cause)
    }
}

/**
 * The copy of [AimiMealAdvisorInput] one tick works on (`AimiTickWorkingState.mealAdvisor`). Every
 * read of the command and of the estimate inside the tick goes here. When the tick uses up the
 * command or drops a stale estimate, it changes this copy, so a later stage of the same tick sees
 * that, and it gives the shell an Ack to clear the preference.
 */
internal class AimiMealAdvisorState(input: AimiMealAdvisorInput) {

    /** True while the command of the user is not handled by this tick. */
    var triggerPending: Boolean = input.triggerPending
        private set

    /** The id of the stored command as this tick sees it. It changes when the tick drops the estimate. */
    var commandId: Long = input.commandId
        private set

    /** The carb estimate in grams. 0 after the tick dropped a stale estimate. */
    var estimatedCarbsG: Double = input.estimatedCarbsG
        private set

    /** The time of the estimate in milliseconds. 0 after the tick dropped a stale estimate. */
    var estimatedAtMs: Long = input.estimatedAtMs
        private set

    /**
     * The tick has handled the command and made no advisor bolus for it: later stages of this tick
     * see no command. For the advisor bolus use [consumeTriggerForAdvisorBolus].
     *
     * @return the Ack for the shell, which sets the trigger preference to false when the stored
     * command still has the id this tick saw.
     */
    fun consumeTrigger(): AimiTickEffect.Ack {
        triggerPending = false
        return AimiTickEffect.Ack(AimiMealAdvisorInput.TRIGGER_ACK_PREFIX + commandId)
    }

    /**
     * The tick has handled the command by making the advisor bolus: later stages of this tick see no
     * command.
     *
     * @return the Ack for the shell. It clears the command as the Ack of [consumeTrigger] does, but a
     * shell that does not give the bolus of this tick leaves this Ack out, so the next tick runs the
     * command again.
     */
    fun consumeTriggerForAdvisorBolus(): AimiTickEffect.Ack {
        triggerPending = false
        return AimiTickEffect.Ack(AimiMealAdvisorInput.TRIGGER_AFTER_BOLUS_ACK_PREFIX + commandId)
    }

    /**
     * The tick drops a stale estimate: later stages of this tick see no estimate.
     *
     * The stored time becomes 0 when the shell applies the Ack, so the command id of this copy
     * becomes the id of time 0 too. An Ack for the trigger later in the same tick then still names
     * the stored command.
     *
     * @return the Ack for the shell, which sets the stored carbs and the stored time to 0 when the
     * stored command still has the id this tick saw.
     */
    fun dropEstimate(): AimiTickEffect.Ack {
        val ack = AimiTickEffect.Ack(AimiMealAdvisorInput.ESTIMATE_ACK_PREFIX + commandId)
        estimatedCarbsG = 0.0
        estimatedAtMs = 0L
        commandId = AimiMealAdvisorInput.commandIdOf(0.0)
        return ack
    }
}
