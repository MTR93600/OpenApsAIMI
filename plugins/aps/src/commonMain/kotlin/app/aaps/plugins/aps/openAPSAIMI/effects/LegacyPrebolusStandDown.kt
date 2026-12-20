package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.plugins.aps.openAPSAIMI.orchestration.DoseTerminalSnapshot

/**
 * Holds the prebolus of a declared meal for one tick, when the glucose of now is falling hard and
 * the last prediction that really drove a dose says the person ends under the low-glucose-suspend
 * line.
 *
 * Why this exists: the legacy meal modes run in the prefix of the tick and return before the
 * prediction stage, so the prebolus was decided on a tick where no curve was ever computed. Its
 * four blocks (the one-shot latch, `iob > maxIob`, post-hypo below 54 mg/dL, hypo recovery) look at
 * no prediction at all. A child with a 18 U total daily dose got a breakfast prebolus at 102 mg/dL
 * and falling, and reached 44 mg/dL 100 minutes later.
 *
 * What it is **not**: it is not a glucose gate on a declared meal, and it never cancels. A declared
 * meal keeps its insulin lead. Nothing is latched when it holds, so the same prebolus is proposed
 * again on the next tick of its window as soon as one of the two conditions goes away. The hold
 * costs at most the 5 minutes of one tick each time.
 *
 * The two conditions are deliberately joined with "and":
 * - the **fall** is a measurement of now, and on its own it is a glucose gate, which was decided
 *   against on 2026-10-03;
 * - the **prediction** is one tick (about 5 minutes) old, and on its own it is too often wrong. The
 *   curve is clipped at [DoseTerminalSnapshot.NUMERIC_FLOOR_MGDL], and that clip carries no
 *   information, so a terminal at the floor is read as "no answer", not as "low".
 */
internal object LegacyPrebolusStandDown {

    /** A fall of this much, or more, over the last 5 minutes. */
    const val HARD_FALL_MGDL_PER_5MIN = -3.0

    /** Older than this, the prediction of the earlier tick says nothing about now. */
    const val MAX_PREDICTION_AGE_MS = 10 * 60_000L

    /** How far above the curve floor a terminal must be to count as an answer. */
    const val FLOOR_TOLERANCE_MGDL = 0.5

    /** The dose-facing terminal of the tick before, and the time of that tick. */
    data class Previous(val eventualMgdl: Double, val atMs: Long)

    /**
     * True when the prebolus is held for this tick.
     *
     * @param deltaMgdl glucose change over the last 5 minutes.
     * @param previous the dose-facing terminal of the tick before, or null when there is none.
     * @param nowMs the time of this tick.
     * @param lgsThresholdMgdl the low-glucose-suspend line of the profile.
     */
    fun held(deltaMgdl: Double, previous: Previous?, nowMs: Long, lgsThresholdMgdl: Double): Boolean {
        if (!deltaMgdl.isFinite() || deltaMgdl > HARD_FALL_MGDL_PER_5MIN) return false
        if (previous == null) return false
        val age = nowMs - previous.atMs
        if (age < 0L || age > MAX_PREDICTION_AGE_MS) return false
        val eventual = previous.eventualMgdl
        if (!eventual.isFinite()) return false
        // The curve stops here, it does not predict here: read it as no answer.
        if (eventual <= DoseTerminalSnapshot.NUMERIC_FLOOR_MGDL + FLOOR_TOLERANCE_MGDL) return false
        if (!lgsThresholdMgdl.isFinite()) return false
        return eventual < lgsThresholdMgdl
    }
}
