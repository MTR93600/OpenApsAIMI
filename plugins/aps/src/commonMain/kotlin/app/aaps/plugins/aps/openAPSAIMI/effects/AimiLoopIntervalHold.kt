package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.RT
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorInput
import app.aaps.plugins.aps.openAPSAIMI.math.AimiTickPolicyMath

/**
 * The shell step that drops an SMB the loop would refuse for coming too soon after the last bolus
 * ("Max SMB frequency"), see `OpenAPSAIMIPlugin.invoke`. The tick does not know this rule: the
 * shell applies it to the decision of the tick.
 *
 * The shell decides the hold one time, right after the tick ([decide]), before it applies the
 * effects of the tick. So it can keep the meal advisor command of the user when the held SMB is
 * the advisor bolus ([effectsToApply]). It sets the SMB to 0 later, where it always did ([apply]).
 */
internal object AimiLoopIntervalHold {

    /**
     * A hold that was decided.
     *
     * @property units the SMB of the tick, which is not given.
     * @property intervalMinutes the "Max SMB frequency" setting the hold was decided with.
     */
    class Held(val units: Double, val intervalMinutes: Int)

    /**
     * Decides the hold for the decision [rt] of a tick.
     *
     * @param lastBolusTimeMs the time of the newest bolus in the database, or 0 for none.
     * @param nowMs the time of the tick.
     * @return the hold, or null when the SMB is not held (also when there is no SMB).
     */
    fun decide(rt: RT, lastBolusTimeMs: Long, intervalMinutes: Int, nowMs: Long): Held? {
        val units = rt.units ?: return null
        if (!AimiTickPolicyMath.smbHeldByLoopInterval(units, lastBolusTimeMs, intervalMinutes, nowMs)) return null
        return Held(units, intervalMinutes)
    }

    /**
     * True when [effects] hold the Ack of an advisor bolus: the tick used up the command of the user
     * and its SMB is the bolus the user asked for (`AimiMealAdvisorState.consumeTriggerForAdvisorBolus`).
     */
    fun madeMealAdvisorBolus(effects: List<AimiTickEffect.Output>): Boolean = effects.any { isAdvisorBolusAck(it) }

    /**
     * The effects the shell applies, given the hold.
     *
     * With no hold it is [effects] as they are. With a hold, the Ack of an advisor bolus is taken
     * out: the bolus the user asked for is not given by this tick, so the command stays stored and
     * the next tick runs it again. Every other effect stays, in the same order.
     *
     * The other Ack of the command (`AimiMealAdvisorState.consumeTrigger`) stays also with a hold:
     * that tick made no advisor bolus, so the hold took nothing the user asked for. The command is
     * cleared and does not come back on a later tick.
     *
     * A tick that ended in an error has no SMB, so it is never held: its Ack is applied as before.
     */
    fun effectsToApply(effects: List<AimiTickEffect.Output>, held: Held?): List<AimiTickEffect.Output> =
        if (held == null) effects else effects.filterNot { isAdvisorBolusAck(it) }

    /**
     * Sets the SMB of [rt] to 0 and says why in its reason.
     *
     * @param commandKept true when the hold kept the meal advisor command for the next tick.
     */
    fun apply(rt: RT, held: Held, commandKept: Boolean) {
        rt.reason.append("; SMB ${held.units}U held: still inside the ${held.intervalMinutes} min SMB interval")
        if (commandKept) rt.reason.append("; Meal Advisor bolus kept for the next loop run")
        rt.units = 0.0
    }

    private fun isAdvisorBolusAck(effect: AimiTickEffect.Output): Boolean =
        effect is AimiTickEffect.Ack && effect.id.startsWith(AimiMealAdvisorInput.TRIGGER_AFTER_BOLUS_ACK_PREFIX)
}
