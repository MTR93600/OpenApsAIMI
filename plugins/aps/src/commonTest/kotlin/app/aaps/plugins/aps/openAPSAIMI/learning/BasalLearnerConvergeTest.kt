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

    /** Feeds a steady, strong rise for [hours] into [l]. */
    private fun riseFor(l: BasalLearner, hours: Int) {
        var ts = 1_700_000_000_000L
        var bg = 120.0
        repeat(hours * 12) {
            bg = (bg + 3.0).coerceAtMost(260.0)
            l.process(
                currentBg = bg,
                currentDelta = 3.0,
                tdd7Days = 40.0,
                tdd30Days = 40.0,
                isBaselineWindow = false,
                insulinBlocked = false,
                nowMs = ts,
            )
            ts += 5L * 60_000
        }
    }

    /** Feeds a steady, strong rise and returns the combined multiplier after [hours]. */
    private fun afterARise(oneSided: Boolean, hours: Int): Double =
        learner(oneSided).also { riseFor(it, hours) }.getMultiplier()

    @Test
    fun theUpwardStepIsSmallerThanThePullBackToNeutral() {
        // This is the whole defect, as arithmetic. Short and medium are the two gradual branches.
        val shortStep = 0.75 * 1.0 + 0.25 * (1.0 * 1.05) - 1.0
        val mediumStep = 0.85 * 1.0 + 0.15 * (1.0 * 1.12) - 1.0
        assertTrue(shortStep < 0.02, "short step $shortStep should be under the 0.02 pull, and it is")
        assertTrue(mediumStep < 0.02, "medium step $mediumStep should be under the 0.02 pull, and it is")
    }

    /**
     * Since 2026-12-28 `converge` is called from `updateShortTerm` only, so this holds the SHORT arm
     * and not the whole learner. The medium arm is free in both directions now, and after the same
     * six hours it carries the combined multiplier to 1.00315 instead of exactly 1.0. That is the
     * two-sided configuration, which is not the default; with `oneSidedConverge` on, which is the
     * default, the ceiling was already gone from every arm.
     */
    @Test
    fun twoSidedConvergeHoldsTheShortArmAtTheProfileBasal() {
        val l = learner(oneSided = false)
        riseFor(l, hours = 6)
        assertEquals(1.0, l.statusSnapshot().shortTermMultiplier)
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
                    isBaselineWindow = false,
                    insulinBlocked = false,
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
            state = l.process(
                currentBg = bg, currentDelta = -3.0, tdd7Days = 40.0, tdd30Days = 40.0,
                isBaselineWindow = false, insulinBlocked = false, nowMs = ts,
            )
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

/**
 * The slow arm could not move, and it weighs a quarter of the combined multiplier.
 *
 * With `ALPHA_LONG` = 0.10 and two buckets each bounded to 10 %, its largest step down is
 * `0.10 x 0.19 = 0.019`, against a pull to neutral of 0.020. So every decision it took downward was
 * erased on the same update. Measured 2026-12-28 on 31 nights of one install: the rule said "lower"
 * on 23 of them and the arm stayed at exactly 1.000.
 *
 * The pull exists for the short term only - `onHypoDetected` multiplies THAT arm by 0.90 and the cut
 * would otherwise never come back. Nothing writes this arm but its own update, so there was nothing
 * here to undo.
 */
class BasalLearnerLongArmTest {

    private fun learner() = BasalLearner(NoOpAapsLogger, InMemoryAimiStorage())

    /** Runs [days] of nights that sit above target and drift down, which asks the slow arm to lower. */
    private fun nightsAboveTarget(l: BasalLearner, days: Int) {
        var ts = 1_700_000_000_000L
        repeat(days) {
            repeat(60) {                      // five hours of night, one sample every five minutes
                l.process(
                    currentBg = 150.0, currentDelta = -1.5, tdd7Days = 40.0, tdd30Days = 40.0,
                    isBaselineWindow = true, nowMs = ts,
                    insulinBlocked = false,
                )
                ts += 5L * 60_000
            }
            ts += 19L * 3_600_000             // the rest of the day, no baseline samples
        }
    }

    @Test
    fun the_slow_arm_can_now_leave_neutral() {
        val l = learner()
        nightsAboveTarget(l, 20)
        assertTrue(
            l.statusSnapshot().longTermMultiplier != 1.0,
            "the slow arm must be able to move; it stayed at ${l.statusSnapshot().longTermMultiplier}"
        )
    }

    /** The guard that keeps this honest: it must still be bounded. */
    @Test
    fun the_slow_arm_stays_inside_its_clamp() {
        val l = learner()
        nightsAboveTarget(l, 200)
        val v = l.statusSnapshot().longTermMultiplier
        assertTrue(v in 0.70..2.0, "out of its clamp: $v")
    }
}

/**
 * The medium arm had the same floor as the slow one, and for the same reason.
 *
 * Every branch of `updateMediumTerm` produces a step smaller than the pull to neutral: with
 * `ALPHA_MEDIUM = 0.15` the widest branch is `x0.90`, so the largest step down from 1.0 is
 * `0.15 x 0.10 = 0.0150` against a pull of `0.0200`. The arm could never cross below 1.0, however
 * long the evidence lasted. Replayed over a real 48.5-day corpus it wanted to be below 1.0 on 58 of
 * 188 updates and was held at exactly 1.0000 every time.
 */
class BasalLearnerMediumArmTest {

    private fun learner() = BasalLearner(NoOpAapsLogger, InMemoryAimiStorage())

    /**
     * Runs [blocks] windows of six hours of calm, low glucose. That is the `avgBg < 85` and
     * `weightedError <= 0.5` branch, so the arm is asked to lower on every update.
     */
    private fun lowAndCalm(l: BasalLearner, blocks: Int) {
        var ts = 1_700_000_000_000L
        repeat(blocks) {
            repeat(72) {                      // six hours, one sample every five minutes
                l.process(
                    currentBg = 80.0, currentDelta = -0.2, tdd7Days = 40.0, tdd30Days = 40.0,
                    isBaselineWindow = false, nowMs = ts,
                    insulinBlocked = false,
                )
                ts += 5L * 60_000
            }
        }
    }

    @Test
    fun the_medium_arm_can_now_go_below_neutral() {
        val l = learner()
        lowAndCalm(l, 20)
        val v = l.statusSnapshot().mediumTermMultiplier
        assertTrue(v < 1.0, "the medium arm must be able to lower the basal; it stayed at $v")
    }

    /** The guard that keeps this honest: it must still be bounded. */
    @Test
    fun the_medium_arm_stays_inside_its_clamp() {
        val l = learner()
        lowAndCalm(l, 400)
        val v = l.statusSnapshot().mediumTermMultiplier
        assertTrue(v in 0.70..2.0, "out of its clamp: $v")
    }

    /**
     * The pull still does its one real job. `onHypoDetected` cuts the SHORT arm by 10 % outside
     * `converge`, and that cut must come back on calm glucose, or a single low would hold the basal
     * down for ever.
     */
    @Test
    fun a_hypo_cut_on_the_short_arm_still_comes_back() {
        val l = learner()
        var ts = 1_700_000_000_000L
        l.onHypoDetected(ts)
        val afterTheCut = l.statusSnapshot().shortTermMultiplier
        assertTrue(afterTheCut < 1.0, "the cut did not happen: $afterTheCut")
        // Four hours of calm glucose, which is `adjustment = 1.0` - an algebraic no-op without the
        // pull. Started after the three-hour window that keeps post-hypo samples out of the buffers.
        ts += 4L * 3_600_000
        repeat(96) {
            l.process(
                currentBg = 110.0, currentDelta = 0.0, tdd7Days = 40.0, tdd30Days = 40.0,
                isBaselineWindow = false, nowMs = ts,
                insulinBlocked = false,
            )
            ts += 5L * 60_000
        }
        val afterTheCalm = l.statusSnapshot().shortTermMultiplier
        assertTrue(
            afterTheCalm > afterTheCut,
            "the pull no longer undoes a hypo cut: $afterTheCut -> $afterTheCalm"
        )
    }
}

/**
 * A tick the loop was not allowed to dose on teaches nothing.
 *
 * The case that made this necessary: a declared activity context can hold an exercise lockout for
 * hours, during which nothing reaches the pump whatever the basal chain asks for. The learner used
 * to read the rise that follows as "the basal is too low". It is the same shape as the post-hypo
 * window the class already had - glucose moving for a cause other than the basal.
 */
class BasalLearnerBlockedSamplesTest {

    private fun learner() = BasalLearner(NoOpAapsLogger, InMemoryAimiStorage())

    /** A long, strong rise - the signal that asks every arm to raise the basal. */
    private fun aRiseFor(l: BasalLearner, hours: Int, blocked: Boolean) {
        var ts = 1_700_000_000_000L
        var value = 150.0
        repeat(hours * 12) {
            value = (value + 1.0).coerceAtMost(260.0)
            l.process(
                currentBg = value, currentDelta = 1.0, tdd7Days = 40.0, tdd30Days = 40.0,
                isBaselineWindow = false, insulinBlocked = blocked, nowMs = ts,
            )
            ts += 5L * 60_000
        }
    }

    @Test
    fun a_rise_the_loop_could_not_dose_on_moves_nothing() {
        val l = learner()
        aRiseFor(l, hours = 8, blocked = true)
        val s = l.statusSnapshot()
        assertEquals(1.0, s.shortTermMultiplier, "the short arm learned from a blocked rise")
        assertEquals(1.0, s.mediumTermMultiplier, "the medium arm learned from a blocked rise")
        assertEquals(1.0, s.longTermMultiplier, "the slow arm learned from a blocked rise")
    }

    /** The control. The same rise, allowed to dose, must still teach the learner. */
    @Test
    fun the_same_rise_still_teaches_when_the_loop_may_dose() {
        val l = learner()
        aRiseFor(l, hours = 8, blocked = false)
        assertTrue(
            l.statusSnapshot().mediumTermMultiplier > 1.0,
            "the control failed: an allowed rise must still raise the medium arm"
        )
    }

    @Test
    fun the_blocked_ticks_are_counted() {
        val l = learner()
        aRiseFor(l, hours = 2, blocked = true)
        assertEquals(24L, l.blockedSamples)
    }
}
