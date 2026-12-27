package app.aaps.plugins.aps.openAPSAIMI.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Cases from the support package of 2026-10-20 (ISF = stack_drop_mgdl / iob_u from the export).
 *
 * Source: `dev_OAPSAIMI` @ `bef0366f4c` `BasalStackTerminalCapTest`, same cases in `kotlin.test`.
 */
class BasalStackTerminalCapTest {

    private fun eval(
        rate: Double = 4.58,
        profile: Double = 0.60,
        bg: Double = 148.0,
        iob: Double = 3.55,
        isf: Double? = 47.6,
        declaredMeal: Boolean = false,
    ) = BasalStackTerminalCap.evaluate(rate, profile, bg, iob, isf, declaredMeal)

    /** 23:27: inter-wave overlay at 4.58 U/h, stack 169 ≥ 78. */
    @Test
    fun interWaveOverlayWithStackIsCappedToProfile() {
        val v = eval()
        assertTrue(v.wouldCap)
        assertEquals(0.60, v.capUph)
        assertEquals(169.0, v.stackDropMgdl!!, absoluteTolerance = 0.1)
        assertEquals(78.0, v.bgMinusFloorMgdl!!, absoluteTolerance = 1e-9)
    }

    /** 17:47: forced early TBR at 7.0 U/h, stack 59 ≥ 53. */
    @Test
    fun forcedEarlyTbrWithStackWouldBeCapped() {
        val v = eval(rate = 7.0, bg = 123.0, iob = 1.51, isf = 39.1)
        assertTrue(v.wouldCap)
        assertEquals(0.60, v.capUph)
    }

    /** 09:57: stack 66 < 83, the rise keeps its rate. */
    @Test
    fun stackBelowFloorKeepsTheRate() {
        val v = eval(rate = 6.80, bg = 153.0, iob = 2.13, isf = 31.0)
        assertFalse(v.wouldCap)
    }

    /** 13:07: declared FCL meal, never touched. */
    @Test
    fun declaredMealIsExempt() {
        val v = eval(rate = 5.50, bg = 206.0, iob = 9.89, isf = 40.2, declaredMeal = true)
        assertFalse(v.wouldCap)
        assertTrue(v.declaredMealExempt)
        assertTrue(v.wouldCapButForMeal, "only the meal stops it")
    }

    @Test
    fun neverRaisesARateBelowProfile() {
        val v = eval(rate = 0.30, bg = 140.0, iob = 5.0, isf = 50.0)
        assertFalse(v.wouldCap)
        assertEquals(null, v.capUph, "a rate under the profile is not a candidate")
    }

    /** It never changes a rate at all: the verdict is a reading, not an action. */
    @Test
    fun theVerdictCarriesNoRateToUse() {
        val v = eval()
        assertTrue(v.wouldCap)
        assertEquals(4.58, v.rateInUph, "the rate it looked at, unchanged")
    }

    @Test
    fun missingOrBadIsfNeverCaps() {
        for (isf in listOf(null, Double.NaN, 0.0)) {
            val v = eval(isf = isf)
            assertFalse(v.wouldCap)
        }
    }

    @Test
    fun negativeIobCountsAsZero() {
        val v = eval(rate = 2.0, bg = 75.0, iob = -0.5, isf = 50.0)
        assertEquals(0.0, v.stackDropMgdl)
        assertFalse(v.wouldCap)
    }

    @Test
    fun glucoseUnderTheFloorCaps() {
        val v = eval(rate = 1.0, bg = 68.0, iob = 0.1, isf = 50.0)
        assertTrue(v.wouldCap)
    }

    @Test
    fun nonFiniteRatePassesThrough() {
        val v = eval(rate = Double.NaN)
        assertFalse(v.wouldCap)
        assertTrue(v.rateInUph.isNaN())
    }

    /**
     * The open question of this object, made countable. A declared meal is the only thing stopping
     * the cap here, and before this field a tick like it left no trace that said so.
     */
    @Test
    fun aMealExemptedTickSaysThatTheRuleWouldOtherwiseHaveCapped() {
        val v = eval(declaredMeal = true)
        assertFalse(v.wouldCap, "the meal exempts it")

        assertTrue(v.wouldCapButForMeal, "but the rule itself holds")
    }

    @Test
    fun withoutAMealTheTwoAgree() {
        val v = eval(declaredMeal = false)
        assertTrue(v.wouldCap)
        assertFalse(v.wouldCapButForMeal, "it is not 'but for the meal' when there is no meal")
    }

    /** A rate at or under the profile basal is never a candidate, meal or no meal. */
    @Test
    fun aRateUnderTheProfileIsNeverCapableOfBeingCapped() {
        val v = eval(rate = 0.40, declaredMeal = true)
        assertFalse(v.wouldCap)
        assertFalse(v.wouldCapButForMeal)
        assertEquals(null, v.capUph)
    }

    /**
     * The export gap that made the exemption unmeasurable: the cap was written only when it would
     * be taken, so an exempted tick carried nothing to compare against.
     */
    @Test
    fun theCapIsWrittenEvenWhenTheMealExemptsTheTick() {
        assertEquals(0.60, eval(declaredMeal = true).capUph)
        assertEquals(0.60, eval(declaredMeal = false).capUph)
    }
}
