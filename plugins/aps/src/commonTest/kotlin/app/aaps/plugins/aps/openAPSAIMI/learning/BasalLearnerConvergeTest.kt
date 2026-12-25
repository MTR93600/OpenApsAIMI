package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.plugins.aps.openAPSAIMI.NoOpAapsLogger
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The ceiling that [BasalLearner.oneSidedConverge] removes.
 *
 * `converge` pulls a multiplier toward 1.0 by `NEUTRAL_CONVERGENCE_STEP` on every update, in both
 * directions. The step is smaller than what the learner can take off in one update, but it is LARGER
 * than what the learner can add: the biggest upward step is the medium branch,
 * `ema(1.0, 1.0 x 1.12, 0.15) = 1.018`, against a pull of 0.02. So a rising signal, however long it
 * lasts, returns exactly 1.0 and the learner can lower the basal but not raise it.
 *
 * These tests fix the arithmetic rather than the behaviour of a long run, because the arithmetic is
 * what decides the ceiling and it is readable. The field measurement is in the KDoc of the flag and
 * in `BasalLearnerConvergeBench`.
 */
class BasalLearnerConvergeTest {

    private fun learner(oneSided: Boolean) =
        BasalLearner(NoOpAapsLogger, InMemoryAimiStorage()).also { it.oneSidedConverge = oneSided }

    /** Feeds a steady, strong rise and returns the multiplier after [hours]. */
    private fun afterARise(oneSided: Boolean, hours: Int): Double {
        val l = learner(oneSided)
        var ts = 1_700_000_000_000L
        var bg = 120.0
        repeat(hours * 12) {
            bg = (bg + 3.0).coerceAtMost(260.0)
            l.process(
                currentBg = bg,
                currentDelta = 3.0,
                tdd7Days = 40.0,
                tdd30Days = 40.0,
                isFastingTime = false,
                nowMs = ts,
            )
            ts += 5L * 60_000
        }
        return l.getMultiplier()
    }

    @Test
    fun theUpwardStepIsSmallerThanThePullBackToNeutral() {
        // This is the whole defect, as arithmetic. Short and medium are the two gradual branches.
        val shortStep = 0.75 * 1.0 + 0.25 * (1.0 * 1.05) - 1.0
        val mediumStep = 0.85 * 1.0 + 0.15 * (1.0 * 1.12) - 1.0
        assertTrue(shortStep < 0.02, "short step $shortStep should be under the 0.02 pull, and it is")
        assertTrue(mediumStep < 0.02, "medium step $mediumStep should be under the 0.02 pull, and it is")
    }

    @Test
    fun twoSidedConvergeHoldsTheLearnerAtTheProfileBasal() {
        // Six hours of a steady strong rise still leave the gradual path at exactly 1.0.
        assertEquals(1.0, afterARise(oneSided = false, hours = 6))
    }

    @Test
    fun oneSidedConvergeLetsTheSameRiseAskForMore() {
        assertTrue(afterARise(oneSided = true, hours = 6) > 1.0)
    }

    @Test
    fun theFlagNeverLowersAMultiplier() {
        // The point of the change, and the property that makes it safe to default on: it only removes a
        // ceiling. A cut after a low must still come back up, which is what converge was added for.
        val two = learner(false)
        val one = learner(true)
        var ts = 1_700_000_000_000L
        two.onHypoDetected(ts)
        one.onHypoDetected(ts)
        repeat(12 * 12) {
            listOf(two, one).forEach { l ->
                l.process(
                    currentBg = 110.0,
                    currentDelta = 0.0,
                    tdd7Days = 40.0,
                    tdd30Days = 40.0,
                    isFastingTime = false,
                    nowMs = ts,
                )
            }
            ts += 5L * 60_000
            assertTrue(
                one.getMultiplier() >= two.getMultiplier() - 1e-9,
                "one-sided ${one.getMultiplier()} must never sit under two-sided ${two.getMultiplier()}",
            )
        }
        // And the cut still heals: that is the stated purpose of converge, kept intact.
        assertTrue(one.getMultiplier() >= 1.0 - 1e-9)
    }
}
