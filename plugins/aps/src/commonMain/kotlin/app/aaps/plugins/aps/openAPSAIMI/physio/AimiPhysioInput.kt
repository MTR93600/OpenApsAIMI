package app.aaps.plugins.aps.openAPSAIMI.physio

/**
 * What one AIMI tick knows about the physiology of the person: a copy of the health data, taken by
 * the caller of `determine_basal` just before the tick with
 * [AIMIInsulinDecisionAdapterMTR.inputForTick].
 *
 * The tick does not ask the physiology adapter or the health repository anything. It reads this
 * value, so a recorded tick can be run again with the same health data.
 *
 * The health data is refreshed one time, by the caller, before the tick. Every stage of the tick
 * sees the same [snapshot].
 *
 * The value cannot be changed after it is made.
 *
 * @property snapshot the health snapshot after the one refresh of the caller.
 * @property context the stored physiology context, with the sleep and HRV switches applied. When
 * there is no usable context it is the neutral one (state unknown, confidence 0).
 * @property stepsToday the steps of today from the last background read. Only a log line uses it.
 * @property heartRateNow the heart rate from the last background read, in beats per minute. Only a
 * log line uses it.
 * @property awakeRestingHeartRateBpm the awake resting heart rate, or null when it is not measured.
 * Null means "stand down", never a number to replace.
 * @property recentHypoNote true when the last background read of the therapy notes found a note
 * with the word "hypo" in the last two hours. It stops the physiology multipliers of the tick.
 * @property detailLog the physiology status text for the log of the tick, made by the caller.
 * @property trace the decision trace of the adapter as it is before the tick, or null when the
 * adapter has none. The tick works on its own copy and the caller stores the final trace back.
 * @property failure null for a good input. Not null when the caller could not prepare the input:
 * the text says what failed, and the tick ends in a safe hold. See [failed].
 */
data class AimiPhysioInput(
    val snapshot: HealthContextSnapshot,
    val context: PhysioContextMTR,
    val stepsToday: Int,
    val heartRateNow: Int,
    val awakeRestingHeartRateBpm: Int?,
    val recentHypoNote: Boolean,
    val detailLog: String,
    val trace: PhysioDecisionTraceMTR?,
    val failure: String? = null,
) {

    companion object {

        /**
         * The input of a caller whose preparation failed. It is not "no health data": the tick
         * must not dose as if the physiology were only absent. The tick throws on it at its
         * start and ends in its safe hold, as when the failed read was inside the tick.
         *
         * @param cause what failed, for the log and the reason of the safe hold.
         */
        fun failed(cause: String): AimiPhysioInput = noData().copy(failure = cause)

        /**
         * The input of a caller that has no health data: an empty snapshot that is not valid, the
         * neutral context, no heart rate, no note, no trace. With it the physiology multipliers of
         * the tick are neutral.
         *
         * Only for a caller that has no physiology adapter, and it must say so where it uses this:
         * a test of one stage of the tick, or the replay of a capture written before the input was
         * recorded. A real tick must pass what its adapter gives.
         *
         * No time in it comes from a clock: every time is 0.
         */
        fun noData(): AimiPhysioInput = AimiPhysioInput(
            snapshot = HealthContextSnapshot(timestamp = 0L),
            context = PhysioContextMTR(timestamp = 0L, validUntil = 0L),
            stepsToday = 0,
            heartRateNow = 0,
            awakeRestingHeartRateBpm = null,
            recentHypoNote = false,
            detailLog = "",
            trace = null,
        )
    }
}
