package app.aaps.plugins.aps.openAPSAIMI.smb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The confirmed-rise branch must not fire when the direct measure says the rise is over.
 *
 * Observed on 2026-12-20 at 02:14: glucose had turned, the 15 minute average delta was
 * -1.76 mg/dL per 5 min, and `slopeFromMinDeviation` was still 1.54 because it is smoothed over
 * 20 to 40 minutes. The ladder answered [MaxSmbLadder.LADDER_CONFIRMED_RISE_HIGH] and the full
 * high-BG ceiling, about glucose that was falling.
 *
 * These tests pin the refusal and every opening it must not take away.
 */
class MaxSmbLadderRiseIsOverTest {

    private val maxSmb = 0.60
    private val maxSmbHighBg = 2.70

    private fun decide(
        bg: Double,
        combinedDelta: Double,
        slope: Double,
        shortAvgDelta: Double,
        honeymoon: Boolean = false,
    ) = MaxSmbLadder.decide(
        bgMgdl = bg,
        combinedDelta = combinedDelta,
        slopeFromMinDeviation = slope,
        shortAvgDeltaMgdl5m = shortAvgDelta,
        honeymoon = honeymoon,
        maxSmb = maxSmb,
        maxSmbHighBg = maxSmbHighBg,
    )

    @Test
    fun `the tick of 02h14 no longer reads as a confirmed rise`() {
        val decision = decide(bg = 230.4, combinedDelta = 0.6, slope = 1.544, shortAvgDelta = -1.76)

        assertFalse(decision.branch.startsWith("CONFIRMED_RISE"), "branch was ${decision.branch}")
        // BG 200 to 250 with a small delta: the moderate plateau branch takes it from here.
        assertEquals(MaxSmbLadder.LADDER_PLATEAU_MODERATE_75, decision.branch)
    }

    /**
     * A flat 15 minute average with a positive `combinedDelta` is a rise that is starting: the
     * window still holds the flat minutes before it. Refusing there would cost the early start the
     * delta criterion was added to win back, so the refusal is strictly below zero.
     */
    @Test
    fun `a flat 15 minute average still opens the branch`() {
        val decision = decide(bg = 190.0, combinedDelta = 1.0, slope = 3.0, shortAvgDelta = 0.0)

        assertEquals(MaxSmbLadder.LADDER_CONFIRMED_RISE_HIGH, decision.branch)
        assertEquals(maxSmbHighBg, decision.ceilingU, absoluteTolerance = 1e-9)
    }

    /** The slope may legitimately see a rise the 15 minute average has not caught yet. */
    @Test
    fun `a small but positive delta still opens the branch`() {
        val decision = decide(bg = 190.0, combinedDelta = 1.0, slope = 3.0, shortAvgDelta = 0.1)

        assertEquals(MaxSmbLadder.LADDER_CONFIRMED_RISE_HIGH, decision.branch)
        assertEquals(maxSmbHighBg, decision.ceilingU, absoluteTolerance = 1e-9)
    }

    /** Missing data refuses nothing, as every other guard in this ladder does. */
    @Test
    fun `a delta that is not a number refuses nothing`() {
        assertEquals(
            MaxSmbLadder.LADDER_CONFIRMED_RISE_HIGH,
            decide(bg = 190.0, combinedDelta = 1.0, slope = 3.0, shortAvgDelta = Double.NaN).branch,
        )
    }

    @Test
    fun `the delta opening is untouched`() {
        val decision = decide(bg = 141.0, combinedDelta = 2.0, slope = 0.85, shortAvgDelta = 9.0)

        assertEquals(MaxSmbLadder.LADDER_CONFIRMED_RISE_HIGH_BY_DELTA, decision.branch)
        assertEquals(maxSmbHighBg, decision.ceilingU, absoluteTolerance = 1e-9)
    }

    @Test
    fun `the honeymoon opening gets the same refusal`() {
        assertFalse(
            decide(bg = 200.0, combinedDelta = 1.0, slope = 2.0, shortAvgDelta = -2.0, honeymoon = true)
                .branch.startsWith("CONFIRMED_RISE"),
        )
        assertEquals(
            MaxSmbLadder.LADDER_CONFIRMED_RISE_HIGH,
            decide(bg = 200.0, combinedDelta = 1.0, slope = 2.0, shortAvgDelta = 1.0, honeymoon = true).branch,
        )
    }

    @Test
    fun `riseIsOver reads only the direct measure`() {
        assertTrue(MaxSmbLadder.riseIsOver(-0.1))
        assertFalse(MaxSmbLadder.riseIsOver(0.0))
        assertFalse(MaxSmbLadder.riseIsOver(0.1))
        assertFalse(MaxSmbLadder.riseIsOver(Double.NaN))
        assertFalse(MaxSmbLadder.riseIsOver(Double.NEGATIVE_INFINITY))
        assertFalse(MaxSmbLadder.riseIsOver(Double.POSITIVE_INFINITY))
    }
}
