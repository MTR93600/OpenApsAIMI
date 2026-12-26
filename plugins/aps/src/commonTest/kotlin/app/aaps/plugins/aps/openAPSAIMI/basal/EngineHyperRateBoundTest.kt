package app.aaps.plugins.aps.openAPSAIMI.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Engine rates from the support package of 2026-10-20 (profile basal 0.6 U/h).
 *
 * Source: `dev_OAPSAIMI` @ `bef0366f4c` `EngineHyperRateBoundTest`, same cases in `kotlin.test`.
 */
class EngineHyperRateBoundTest {

    /** 20:43: "Slow rise" asked 199.46 U/h at BG 204 (factor 5). */
    @Test
    fun slowRiseAt199IsReportedButNotChangedWhenDisarmed() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.SLOW_RISE, 199.46, 0.6, 5.0, armed = false)
        assertEquals(3.0, v.boundUph, absoluteTolerance = 1e-9)
        assertTrue(v.wouldBind)
        assertFalse(v.applied)
        assertEquals(199.46, v.rateOutUph)
    }

    @Test
    fun slowRiseAt199IsBoundWhenArmed() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.SLOW_RISE, 199.46, 0.6, 5.0, armed = true)
        assertTrue(v.applied)
        assertEquals(3.0, v.rateOutUph, absoluteTolerance = 1e-9)
    }

    /** 14:47: "Eventual BG>110" asked 27.80 U/h at BG 154.5 (factor 3.725). */
    @Test
    fun eventualBranchUsesASingleGlucoseFactor() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.EVENTUAL_BG_110, 27.80, 0.6, 3.725, armed = true)
        assertEquals(2.235, v.rateOutUph, absoluteTolerance = 1e-9)
    }

    @Test
    fun rateUnderTheBoundIsUntouched() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.SLOW_RISE, 1.0, 0.6, 3.5, armed = true)
        assertFalse(v.wouldBind)
        assertEquals(1.0, v.rateOutUph)
    }

    /**
     * The meal window past 30 min multiplies by `delta × boost`, which has no limit of its own.
     * A final basal near its own 8 U/h cap and a delta of 5 give 37.5 U/h.
     */
    @Test
    fun mealRisingDeltaIsBoundLikeTheOtherAmplifiers() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.MEAL_RISING_DELTA, 37.5, 0.6, 5.0, armed = true)
        assertTrue(v.wouldBind)
        assertEquals(3.0, v.rateOutUph, absoluteTolerance = 1e-9)
    }

    @Test
    fun honeymoonBranchIsBoundWhenArmedAndOnlyReportedWhenNot() {
        val armed = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.HONEYMOON_BG_170, 37.5, 0.6, 5.0, armed = true)
        assertEquals(3.0, armed.rateOutUph, absoluteTolerance = 1e-9)
        val shadow = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.HONEYMOON_BG_170, 37.5, 0.6, 5.0, armed = false)
        assertTrue(shadow.wouldBind)
        assertFalse(shadow.applied)
        assertEquals(37.5, shadow.rateOutUph)
    }

    /**
     * The bound must never raise a rate. A honeymoon user with a small profile basal can land under
     * it, and that rate has to come out unchanged on every branch.
     */
    @Test
    fun noBranchEverRaisesARateThatIsAlreadyUnderTheBound() {
        for (branch in EngineHyperRateBound.Branch.entries) {
            val v = EngineHyperRateBound.evaluate(branch, 1.2, 0.6, 5.0, armed = true)
            assertFalse(v.wouldBind, "branch $branch")
            assertFalse(v.applied, "branch $branch")
            assertEquals(1.2, v.rateOutUph, absoluteTolerance = 1e-9, "branch $branch")
        }
    }

    @Test
    fun badInputsNeverBind() {
        for ((raw, profile, factor) in listOf(Triple(Double.NaN, 0.6, 5.0), Triple(10.0, 0.0, 5.0), Triple(10.0, 0.6, Double.NaN))) {
            val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.SLOW_RISE, raw, profile, factor, armed = true)
            assertFalse(v.wouldBind)
            assertFalse(v.applied)
        }
    }
}
