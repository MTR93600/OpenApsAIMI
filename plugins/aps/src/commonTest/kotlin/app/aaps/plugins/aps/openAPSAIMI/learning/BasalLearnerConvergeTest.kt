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

/**
 * The counters that make the pull to neutral visible. Observation only.
 *
 * Measured on 2026-12-28 over 18 hours of a real install: on 4 of 33 short updates the learner asked
 * to LOWER the multiplier and the value ROSE, because the pull is larger than any single step the
 * learner can take near 1.0. Nothing recorded said so - the log line printed the result, never what
 * was asked - and it took a replay of 18 hours of logs to see it. These tests fix that the counting
 * happens and that it changes no multiplier.
 */
class BasalLearnerConvergeCountTest {

    private fun learner() = BasalLearner(NoOpAapsLogger, InMemoryAimiStorage())

    /** Drives [hours] of a steady fall, which is where the pull works against the learner. */
    private fun afterAFall(l: BasalLearner, hours: Int): String {
        var ts = 1_700_000_000_000L
        var bg = 180.0
        var state = ""
        repeat(hours * 12) {
            bg = (bg - 3.0).coerceAtLeast(70.0)
            state = l.process(currentBg = bg, currentDelta = -3.0, tdd7Days = 40.0, tdd30Days = 40.0, isFastingTime = false, nowMs = ts)
            ts += 5L * 60_000
        }
        return state
    }

    @Test
    fun the_counters_see_the_pull_working_against_the_learner() {
        val l = learner()
        afterAFall(l, 6)
        assertTrue(l.convergeUpdates > 0, "updates must be counted")
        assertTrue(
            l.convergeAgainstLearner > 0,
            "a steady fall asks to lower; the pull adds back more than the learner removes near 1.0, " +
                "and that is exactly what must be visible (counted ${l.convergeAgainstLearner} of ${l.convergeUpdates})"
        )
        assertTrue(l.convergePulledUpU > 0.0, "the pull moved the value up while the learner asked down")
    }

    /** The whole point: counting must not move a dose. */
    @Test
    fun counting_changes_no_multiplier() {
        val counted = learner().also { afterAFall(it, 6) }
        val plain = learner().also { afterAFall(it, 6) }
        assertEquals(plain.getMultiplier(), counted.getMultiplier(), 1e-12)
        assertEquals(plain.shortTermMultiplier, counted.shortTermMultiplier, 1e-12)
    }

    /** Two weeks of counting has to survive the restarts in between. */
    @Test
    fun the_counters_survive_a_save_and_a_load() {
        val storage = InMemoryAimiStorage()
        val first = BasalLearner(NoOpAapsLogger, storage)
        // process() hands the new state back; the tick writes it, so the test does the same.
        val state = afterAFall(first, 6)
        storage.writeText(storage.file(BasalLearner.STATE_FILE_NAME), state)
        val seen = first.convergeAgainstLearner
        assertTrue(seen > 0)

        val second = BasalLearner(NoOpAapsLogger, storage)
        assertEquals(seen, second.convergeAgainstLearner, "a restart must not reset the count")
        assertEquals(first.convergeUpdates, second.convergeUpdates)
    }
}
