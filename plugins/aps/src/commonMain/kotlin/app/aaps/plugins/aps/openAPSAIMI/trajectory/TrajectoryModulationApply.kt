package app.aaps.plugins.aps.openAPSAIMI.trajectory

/**
 * Turns the trajectory guard's soft factors into the multipliers the dose path can apply.
 *
 * ## Why this exists
 *
 * [TrajectoryGuard] was written as soft modulation - its own KDoc says *"NOT a hard blocker -
 * generates modulation factors and warnings"* - and it produces five factors per tick. Four of them
 * reached nothing: `intervalStretch` and `basalPreference` were read only by the auditor's text
 * report, and `safetyMarginExpand` had no reader at all. Only `smbDamping` went anywhere, as one
 * belief leaf among about forty. The guard therefore classified the trajectory every tick and then
 * changed no dose, while the one trajectory mechanism that did reach the pump was the TIGHT_SPIRAL
 * hard SMB cap - the opposite of the design.
 *
 * This object is the missing link. It is pure: no clock, no preference, no state, so a replay gives
 * the same answer.
 *
 * ## How the factors are read
 *
 * Each factor is blended with the modulation's own [TrajectoryModulation.relevanceScore], which is
 * what that score is for: `STABLE_ORBIT` carries 0.0 and must change nothing, `OPEN_DIVERGING` and
 * `TIGHT_SPIRAL` carry 1.0 and act in full. A factor of `f` at relevance `r` is applied as
 * `1 + (f - 1) * r`.
 *
 * ## One deliberate departure from the original values
 *
 * `safetyMarginExpand` is documented in `TIGHT_SPIRAL` as *"Contract maxIOB to 70%"*, so it is a
 * maximum-IOB multiplier. But `CLOSING_CONVERGING` sets it to **1.1** with the comment *"Slight
 * caution"*, and raising the IOB ceiling is not caution. The two readings contradict each other, so
 * [maxIobFactor] is clamped to at most 1.0: this factor can only ever contract the ceiling or do
 * nothing. The 1.1 becomes a no-op rather than a silent 10 % loosening of a safety limit.
 */
object TrajectoryModulationApply {

    /** Bounds on the SMB multiplier, from the widest values the catalogue can produce. */
    const val SMB_FACTOR_MIN = 0.30
    const val SMB_FACTOR_MAX = 1.40

    /** The SMB interval is only ever stretched, never shortened. */
    const val INTERVAL_FACTOR_MIN = 1.00
    const val INTERVAL_FACTOR_MAX = 1.80

    /** The IOB ceiling is only ever contracted. See the note on the 1.1 above. */
    const val MAX_IOB_FACTOR_MIN = 0.70
    const val MAX_IOB_FACTOR_MAX = 1.00

    /** The preference value that means "no opinion": neither channel is favoured. */
    const val PREFERENCE_NEUTRAL = 0.5

    /**
     * What the dose path should multiply, for one tick.
     *
     * @property armed false when the guard is off, has no analysis, or asks for nothing. A caller
     *   that ignores an unarmed result behaves exactly as before.
     * @property smbFactor multiplies the proposed SMB, before every guard.
     * @property intervalFactor multiplies the minimum time between two SMB.
     * @property maxIobFactor multiplies the IOB ceiling of this tick, never above 1.0.
     * @property basalPreference the raw catalogue preference: 0 favours the bolus, 1 the basal.
     * @property transferShare the share of the units [smbFactor] takes off the bolus that the basal
     *   may carry instead. It is 0 whenever the preference favours the bolus, so the transfer is a
     *   move between channels and can never add insulin of its own. See [transferableUnits].
     * @property relevance the blend weight actually used.
     */
    data class Applied(
        val armed: Boolean,
        val smbFactor: Double,
        val intervalFactor: Double,
        val maxIobFactor: Double,
        val basalPreference: Double,
        val transferShare: Double,
        val relevance: Double,
        val classification: String?,
        val reason: String,
    ) {

        /** True when every factor is 1.0, so applying it is the same as skipping it. */
        val neutral: Boolean
            get() = !armed || (
                smbFactor == 1.0 && intervalFactor == 1.0 && maxIobFactor == 1.0 && transferShare == 0.0
                )

        companion object {

            val OFF = Applied(
                armed = false,
                smbFactor = 1.0,
                intervalFactor = 1.0,
                maxIobFactor = 1.0,
                basalPreference = PREFERENCE_NEUTRAL,
                transferShare = 0.0,
                relevance = 0.0,
                classification = null,
                reason = "trajectory modulation off",
            )
        }
    }

    /**
     * Reads one tick's analysis.
     *
     * @param enabled the trajectory guard key. False gives [Applied.OFF].
     * @param analysis the analysis of this tick, null when the guard produced none.
     */
    fun resolve(enabled: Boolean, analysis: TrajectoryAnalysis?): Applied {
        if (!enabled || analysis == null) return Applied.OFF
        val modulation = analysis.modulation
        val relevance = modulation.relevanceScore.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0) ?: 0.0
        if (relevance <= 0.0) {
            return Applied.OFF.copy(
                armed = true,
                classification = analysis.classification.name,
                reason = "relevance 0, nothing applied",
            )
        }
        val smb = blend(modulation.smbDamping, relevance).coerceIn(SMB_FACTOR_MIN, SMB_FACTOR_MAX)
        val interval = blend(modulation.intervalStretch, relevance)
            .coerceIn(INTERVAL_FACTOR_MIN, INTERVAL_FACTOR_MAX)
        val maxIob = blend(modulation.safetyMarginExpand, relevance)
            .coerceIn(MAX_IOB_FACTOR_MIN, MAX_IOB_FACTOR_MAX)
        val preference = modulation.basalPreference.takeIf { it.isFinite() }?.coerceIn(0.0, 1.0)
            ?: PREFERENCE_NEUTRAL
        // Only a preference ABOVE neutral moves anything, and then only what the bolus gave up.
        val share = ((preference - PREFERENCE_NEUTRAL) * 2.0 * relevance).coerceIn(0.0, 1.0)
        return Applied(
            armed = true,
            smbFactor = smb,
            intervalFactor = interval,
            maxIobFactor = maxIob,
            basalPreference = preference,
            transferShare = share,
            relevance = relevance,
            classification = analysis.classification.name,
            reason = modulation.reason,
        )
    }

    /** `f` applied at weight `r`: full at 1.0, no effect at 0.0. */
    private fun blend(factor: Double, relevance: Double): Double {
        if (!factor.isFinite()) return 1.0
        return 1.0 + (factor - 1.0) * relevance
    }

    /**
     * The units the basal may carry because the bolus did not, for one tick.
     *
     * This is the whole of `basalPreference`. The catalogue calls it a preference BETWEEN channels -
     * `TIGHT_SPIRAL` cuts the bolus to 30 % and sets the preference to 0.85, meaning *if you must
     * dose, dose through the basal* - so it must move insulin, never create it. A first wiring
     * multiplied the temporary-basal demand by up to 1.105 instead, and measured on one phone over
     * 2026-11-11 to 2026-12-20 that landed on 830 ticks, **every one of them TIGHT_SPIRAL**, always
     * upward: +0.41 U/h median, about +0.67 U/day added on exactly the episodes the classification
     * calls insulin stacking. The downward half, `OPEN_DIVERGING` at 0.2, never fired at all,
     * because those ticks never reach the basal path that read the demand. A one-way transfer is
     * not a transfer.
     *
     * @param proposedSmbU what the bolus asked for before [Applied.smbFactor] was applied.
     * @param deliveredSmbU what it asked for after. The difference is what may move.
     * @return units, never negative, never more than the difference.
     */
    fun transferableUnits(applied: Applied, proposedSmbU: Double, deliveredSmbU: Double): Double {
        if (!applied.armed || applied.transferShare <= 0.0) return 0.0
        if (!proposedSmbU.isFinite() || !deliveredSmbU.isFinite()) return 0.0
        val removed = (proposedSmbU - deliveredSmbU).coerceAtLeast(0.0)
        return removed * applied.transferShare
    }

    /**
     * The same units as a temporary-basal rate, over the duration that basal will run.
     *
     * Expressing a one-shot as a rate is conservative by construction: the next tick replaces the
     * temporary basal five minutes later, so only `5 / durationMin` of [transferableUnits] is really
     * delivered. That is deliberate - the bolus was damped because the trajectory says insulin is
     * already stacking, and giving all of it straight back would undo the damping.
     *
     * @return the rate to ADD, in U/h, or 0.0 when there is nothing to move or no duration.
     */
    fun transferRateUph(unitsToMove: Double, durationMinutes: Int): Double {
        if (unitsToMove <= 0.0 || !unitsToMove.isFinite()) return 0.0
        if (durationMinutes <= 0) return 0.0
        return unitsToMove / (durationMinutes / 60.0)
    }
}
