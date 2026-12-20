package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.plugins.aps.openAPSAIMI.DegenerateState
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.Test

class HyperClampTubeBoundTest {

    private fun eval(
        minPred: Double = 80.0,
        bg: Double = 174.0,
        iob: Double = 1.0,
        tubeIsf: Double = 25.0,
        doseIsf: Double? = 25.0,
        floor: Double = 76.0,
        clampPossible: Boolean = true,
        armed: Boolean = true,
    ) = HyperClampTubeBound.evaluate(minPred, bg, iob, tubeIsf, doseIsf, floor, clampPossible, armed)

    /** Field case shape (2026-10-05 15:36): rising meal, little insulin on board → real room. */
    @Test
    fun lowStackOnARiseGivesTheTubeRealRoom() {
        val v = eval(bg = 174.0, iob = 2.0, tubeIsf = 25.0, doseIsf = 25.0)
        assertTrue(v.clampDetected)
        assertTrue(v.applied)
        assertEquals(124.0, v.minPredForTubeMgdl, 1e-9)
        assertEquals(false, v.stackCanBreachFloor)
    }

    /** Field case (2026-10-06 14:54): BG 160.4 with 10.8 U on board → the bound sits under the floor. */
    @Test
    fun largeStackIsVetoedInsteadOfReleasedAt160() {
        val v = eval(bg = 160.4, iob = 10.8, tubeIsf = 42.0, doseIsf = 42.0, floor = 70.0)
        assertTrue(v.applied)
        assertEquals(true, v.stackCanBreachFloor)
        assertTrue(v.minPredForTubeMgdl < 70.0)
    }

    /** Sensitivity comes back as glucose falls: the larger ISF is the cautious one. */
    @Test
    fun usesTheLargerIsfAndExportsTheDoseIsfVariant() {
        val v = eval(bg = 174.0, iob = 1.5, tubeIsf = 60.0, doseIsf = 25.0)
        assertEquals(60.0, v.isfUsedMgdlPerU)
        assertEquals(84.0, v.minPredForTubeMgdl, 1e-9)
        assertEquals(136.5, v.physicalMinDoseIsfMgdl!!, 1e-9)
    }

    @Test
    fun belowHyperLevelOrNotTheClampValueIsLeftAlone() {
        assertFalse(eval(bg = 159.9).clampDetected)
        assertFalse(eval(minPred = 95.0).clampDetected)
        assertEquals(39.0, eval(minPred = 39.0).minPredForTubeMgdl)
        assertFalse(eval(clampPossible = false).clampDetected)
    }

    /** Disarmed: the bound is computed and exported, the tube keeps the old value. */
    @Test
    fun disarmedOnlyReports() {
        val v = eval(iob = 2.0, armed = false)
        assertTrue(v.clampDetected)
        assertFalse(v.applied)
        assertEquals(80.0, v.minPredForTubeMgdl)
        assertNotNull(v.physicalMinMgdl)
    }

    /** Fail closed: no usable IOB or ISF → keep the clamp value the tube used before this rule. */
    @Test
    fun missingInputsKeepTheOldValue() {
        val noIsf = eval(tubeIsf = Double.NaN, doseIsf = null)
        assertTrue(noIsf.clampDetected)
        assertFalse(noIsf.applied)
        assertEquals(80.0, noIsf.minPredForTubeMgdl)
        assertFalse(eval(iob = Double.NaN).applied)
    }

    /** A negative IOB (net low temp) must not raise the bound above glucose itself. */
    @Test
    fun negativeIobCountsAsZero() {
        assertEquals(200.0, eval(bg = 200.0, iob = -0.8).minPredForTubeMgdl)
    }

    /**
     * The bound must say when it has left the range a glucose can take.
     *
     * `BG − IOB × ISF` has no floor, so with a real stack in hyperglycaemia it goes negative.
     * Measured on one phone over 2026-11-11 to 2026-12-20, on the 523 ticks where the clamp was
     * detected: below zero on 82.4 %, median −130.7 mg/dL. That number is not a low forecast, and a
     * reader must be able to tell.
     */
    @Test
    fun a_bound_below_zero_says_it_is_out_of_domain() {
        val v = eval(bg = 191.0, iob = 6.9, tubeIsf = 47.0, doseIsf = 47.0, floor = 70.0)
        assertTrue(v.minPredForTubeMgdl < 0.0)
        assertEquals(DegenerateState.OUT_OF_DOMAIN, v.boundState)
        // The dose path is untouched: the veto still rests on the same number as before.
        assertEquals(true, v.stackCanBreachFloor)
    }

    @Test
    fun a_bound_inside_the_range_stays_usable() {
        val v = eval(bg = 174.0, iob = 1.0, tubeIsf = 25.0, doseIsf = 25.0)
        assertEquals(DegenerateState.USABLE, v.boundState)
    }

    @Test
    fun a_bound_at_or_under_the_prediction_floor_is_on_a_rail() {
        // 174 − 4.0 × 34.0 = 38.0, under the engine's own 39 mg/dL floor but still a glucose.
        val v = eval(bg = 174.0, iob = 4.0, tubeIsf = 34.0, doseIsf = 34.0, floor = 70.0)
        assertTrue(v.minPredForTubeMgdl in 0.0..39.0)
        assertEquals(DegenerateState.ON_A_RAIL, v.boundState)
    }

    /** No clamp detected means no bound, so there is nothing to label. */
    @Test
    fun an_undetected_clamp_reports_a_usable_state_and_no_bound() {
        val v = eval(minPred = 120.0)
        assertFalse(v.clampDetected)
        assertEquals(DegenerateState.USABLE, v.boundState)
        assertEquals(null, v.physicalMinMgdl)
    }
}
