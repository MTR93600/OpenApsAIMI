package app.aaps.plugins.aps.openAPSAIMI.learning

import kotlinx.serialization.Serializable

/**
 * What one AIMI tick knows about [UnifiedReactivityLearner]: a copy of the learner state, taken by
 * the caller of `determine_basal` just before the tick with [UnifiedReactivityLearner.tickInput].
 *
 * The tick does not ask the learner anything. The reactivity factor of a tick is
 * [combinedFactor], a pure function of this value and the hour of the tick, and the learner lines
 * of the log are built from [status]. So a recorded tick can be run again with the same factor.
 *
 * The analysis of the learner (database reads, file writes) is not a part of the tick. A tick that
 * reaches its learner stage asks for it, and the caller runs it after the tick, see
 * `DetermineBasalaimiSMB2.learnReactivityAfterTick`.
 *
 * The value cannot be changed after it is made.
 *
 * @property globalFactor the factor from the last 24 hours. 1.0 is neutral.
 * @property shortTermFactor the factor from the last 2 hours. 1.0 is neutral.
 * @property segmentFactors the factor of each part of the day. A part that is missing counts as
 * [globalFactor].
 * @property nightHeartRateAlert true on a day after an elevated night, see
 * [UnifiedReactivityLearner.nightHeartRateAlert].
 * @property status what the learner last published: the last analysis with its time, the sample
 * counts and the times of the last short and long analysis. The log lines and the adaptation
 * status of the tick are made from it.
 * @property failure null for a good input. Not null when the caller could not copy the learner
 * state: the text says what failed, and the tick ends in a safe hold. See [failed]. Null in a file
 * written before this field was added.
 */
@Serializable
data class AimiReactivityInput(
    val globalFactor: Double,
    val shortTermFactor: Double,
    val segmentFactors: Map<ReactivityDaypart, Double>,
    val nightHeartRateAlert: Boolean,
    val status: UnifiedReactivityLearner.StatusSnapshot,
    val failure: String? = null,
) {

    /**
     * The reactivity factor for a tick at [hourOfDay] (0 to 23, local time): the same arithmetic as
     * [UnifiedReactivityLearner.getCombinedFactor], see [ReactivityDaypart.combinedFactorAt].
     */
    fun combinedFactor(hourOfDay: Int): Double =
        ReactivityDaypart.combinedFactorAt(hourOfDay, globalFactor, shortTermFactor, segmentFactors, nightHeartRateAlert)

    companion object {

        /**
         * The input of a caller that could not copy the learner state. It is not the neutral
         * input: the tick must not dose with a factor of 1.0 as if nothing had happened. The tick
         * throws on it at its start and ends in its safe hold, as when it asked the learner itself
         * and that failed.
         *
         * @param cause what failed, for the log and the reason of the safe hold.
         */
        fun failed(cause: String): AimiReactivityInput = neutral().copy(failure = cause)

        /**
         * The input of a learner that has learned nothing: every factor is 1.0, no analysis, no
         * alert. It is the same value as [UnifiedReactivityLearner.tickInput] of a new learner with
         * no stored state.
         *
         * Only for a caller that has no learner, and it must say so where it uses this: a test of
         * one stage of the tick, or the replay of a capture written before the input was recorded.
         * A real tick must pass what its learner gives.
         */
        fun neutral(): AimiReactivityInput = AimiReactivityInput(
            globalFactor = 1.0,
            shortTermFactor = 1.0,
            segmentFactors = ReactivityDaypart.entries.associateWith { 1.0 },
            nightHeartRateAlert = false,
            status = UnifiedReactivityLearner.StatusSnapshot(
                globalFactor = 1.0,
                shortTermFactor = 1.0,
                combinedFactor = 1.0,
                segmentFactors = ReactivityDaypart.entries.map { UnifiedReactivityLearner.SegmentFactorSnapshot(it, 1.0) },
                lastAnalysis = null,
                last24hSampleCount = 0,
                last2hSampleCount = 0,
                shortAnalysisCount = 0L,
                longAnalysisCount = 0L,
                lastShortAnalysisTime = 0L,
                lastAnalysisTime = 0L,
                updatedAt = null,
            ),
        )
    }
}
