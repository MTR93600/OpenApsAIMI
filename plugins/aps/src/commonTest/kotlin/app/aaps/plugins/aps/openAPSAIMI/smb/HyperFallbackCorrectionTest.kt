package app.aaps.plugins.aps.openAPSAIMI.smb

import app.aaps.plugins.aps.openAPSAIMI.DegenerateState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The fallback proposes only where the producer has no opinion, and never more than the tick allows.
 *
 * The test that matters most is [a_producer_that_decided_zero_is_believed]: a producer which
 * answered usably and said "nothing is needed" must be believed. Everything else here guards the
 * bounds.
 */
class HyperFallbackCorrectionTest {

    private fun propose(
        producerUnits: Double = 0.0,
        producerState: DegenerateState = DegenerateState.NO_INPUT,
        bg: Double = 250.0,
        target: Double = 100.0,
        isf: Double = 50.0,
        maxSmb: Double = 2.0,
        headroom: Double = 10.0,
        delta: Double = 2.0,
        fraction: Double = HyperFallbackCorrection.DEFAULT_FRACTION_OF_CLASSIC,
    ) = HyperFallbackCorrection.propose(
        producerUnits = producerUnits,
        producerState = producerState,
        bgMgdl = bg,
        targetBgMgdl = target,
        isfMgdlPerU = isf,
        maxSmbU = maxSmb,
        iobHeadroomU = headroom,
        deltaMgdlPer5min = delta,
        fractionOfClassic = fraction,
    )

    /** The whole point: a `0` that is a decision is not a hole to fill. */
    @Test
    fun a_producer_that_decided_zero_is_believed() {
        val p = propose(producerState = DegenerateState.USABLE)
        assertFalse(p.armed)
        assertEquals("producer_decided", p.reason)
        assertEquals(0.0, p.units, 1e-9)
    }

    @Test
    fun a_producer_with_no_opinion_opens_the_fallback() {
        // (250 - 100) / 50 = 3.00 U classic, a quarter of it is 0.75 U, under both bounds.
        val p = propose()
        assertTrue(p.armed)
        assertEquals(0.75, p.units, 1e-9)
    }

    @Test
    fun it_never_competes_with_a_producer_that_asked() {
        assertFalse(propose(producerUnits = 0.3).armed)
    }

    @Test
    fun it_stays_out_below_the_band_and_on_a_fall() {
        assertFalse(propose(bg = HyperFallbackCorrection.MIN_BG_MGDL - 0.1).armed)
        assertFalse(propose(delta = HyperFallbackCorrection.FALLING_MGDL_PER_5MIN - 0.1).armed)
        assertTrue(propose(delta = HyperFallbackCorrection.FALLING_MGDL_PER_5MIN + 0.1).armed)
    }

    @Test
    fun the_ceiling_and_the_iob_headroom_both_bind() {
        assertEquals(0.40, propose(maxSmb = 0.40).units, 1e-9)
        assertEquals(0.20, propose(headroom = 0.20).units, 1e-9)
        assertFalse(propose(headroom = 0.0).armed)
        assertFalse(propose(maxSmb = 0.0).armed)
    }

    /** A child's profile: a very large ISF makes the classic correction small by itself. */
    @Test
    fun a_large_sensitivity_gives_a_small_proposal() {
        val p = propose(bg = 250.0, target = 140.0, isf = 250.0, maxSmb = 0.5)
        assertTrue(p.armed)
        // (250 - 140) / 250 = 0.44 U classic, a quarter is 0.11 U.
        assertEquals(0.11, p.units, 1e-9)
    }

    @Test
    fun broken_inputs_propose_nothing() {
        assertFalse(propose(isf = 0.0).armed)
        assertFalse(propose(isf = Double.NaN).armed)
        assertFalse(propose(target = Double.NaN).armed)
        assertFalse(propose(bg = Double.NaN).armed)
        assertFalse(propose(bg = 250.0, target = 300.0).armed)
    }
}
