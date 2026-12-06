package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.plugins.aps.openAPSAIMI.safety.MealSafetyContext

/**
 * The two dose steps a stage of the tick may ask for, at the moment the reference would call them:
 * set the temp basal of the result, set the SMB of the result. The engine implements this
 * (`legacyEffectSink` in `DetermineBasalaimiSMB2`) with its own `setTempBasal` and `applySmbUnits`.
 *
 * This is not the list of effects of a tick. The dose is the decision of the tick: each call here
 * changes the result (`RT`) at once, inside the tick, and nothing is replayed by the shell.
 * Everything else the tick wants done outside itself is an [AimiTickEffect.Output] in the list of
 * the tick, and the shell applies that list after the tick, see [AimiTickEffectApplier].
 */
internal interface AimiEffectSink {
    fun setTempBasal(
        rate: Double,
        durationMin: Int,
        profile: OapsProfileAimi,
        rT: RT,
        currenttemp: CurrentTemp,
        overrideSafetyLimits: Boolean,
        forceExact: Boolean,
        adaptiveMultiplier: Double,
        mealContext: MealSafetyContext? = null,
    ): RT

    fun applySmbUnits(rT: RT, requestedU: Double, owner: String)
}
