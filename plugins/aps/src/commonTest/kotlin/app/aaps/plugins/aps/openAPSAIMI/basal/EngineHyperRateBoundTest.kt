package app.aaps.plugins.aps.openAPSAIMI.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Engine rates from the support package of 2026-10-20 (profile basal 0.6 U/h).
 *
 * Source: `dev_OAPSAIMI` @ `bef0366f4c` `EngineHyperRateBoundTest`, same cases in `kotlin.test`.
 *
 * [EngineHyperRateBound.evaluate] does not read [EngineHyperRateBound.Branch]; it only carries it
 * into the verdict for the journal. So a case here is never about which branch is named. What the
 * branches are wired to is pinned by `EngineHyperBoundDecisionTest`, which drives the real engine.
 */
class EngineHyperRateBoundTest {

    /** 20:43: "Slow rise" asked 199.46 U/h at BG 204 (factor 5). */
    @Test
    fun slowRiseAt199IsReportedButNotChangedWhenDisarmed() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.SLOW_RISE, 199.46, 0.6, 5.0, 204.0, armed = false)
        assertEquals(3.0, v.boundUph, absoluteTolerance = 1e-9)
        assertTrue(v.wouldBind)
        assertTrue(v.inHyper)
        assertFalse(v.applied)
        assertEquals(199.46, v.rateOutUph)
    }

    @Test
    fun slowRiseAt199IsBoundWhenArmed() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.SLOW_RISE, 199.46, 0.6, 5.0, 204.0, armed = true)
        assertTrue(v.applied)
        assertEquals(3.0, v.rateOutUph, absoluteTolerance = 1e-9)
    }

    /** 14:47: "Eventual BG>110" asked 27.80 U/h at BG 154.5 (factor 3.725). */
    @Test
    fun eventualBranchUsesASingleGlucoseFactor() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.EVENTUAL_BG_110, 27.80, 0.6, 3.725, 154.5, armed = true)
        assertEquals(2.235, v.rateOutUph, absoluteTolerance = 1e-9)
    }

    @Test
    fun rateUnderTheBoundIsUntouched() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.SLOW_RISE, 1.0, 0.6, 3.5, 160.0, armed = true)
        assertFalse(v.wouldBind)
        assertEquals(1.0, v.rateOutUph)
    }

    /**
     * The guard that makes the name honest. Under [EngineHyperRateBound.MIN_BG_MGDL] the glucose
     * factor is under 2.0 and falls under 1.0 near 93 mg/dL, so without this the "hyper" bound
     * would have cut a rising rate to less than the profile basal at normal glucose.
     */
    @Test
    fun underTheHyperThresholdTheBoundIsReportedButNeverApplied() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.MEAL_RISING_DELTA, 3.0, 0.8, 1.9625, 119.0, armed = true)
        assertTrue(v.wouldBind, "the raw rate is still over the bound")
        assertFalse(v.inHyper)
        assertFalse(v.applied)
        assertEquals(3.0, v.rateOutUph, absoluteTolerance = 1e-9)
    }

    @Test
    fun atTheHyperThresholdItselfTheBoundActs() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.MEAL_RISING_DELTA, 3.0, 0.8, 2.0, EngineHyperRateBound.MIN_BG_MGDL, armed = true)
        assertTrue(v.inHyper)
        assertTrue(v.applied)
        assertEquals(1.6, v.rateOutUph, absoluteTolerance = 1e-9)
    }

    /** An unreadable glucose must never let the bound take insulin away. */
    @Test
    fun aGlucoseThatIsNotANumberBlocksTheBound() {
        val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.SLOW_RISE, 199.46, 0.6, 5.0, Double.NaN, armed = true)
        assertFalse(v.inHyper)
        assertFalse(v.applied)
        assertEquals(199.46, v.rateOutUph)
    }

    /**
     * The bound is a ceiling, never a floor. A rate already under it must come back untouched on
     * every branch, whatever the glucose.
     */
    @Test
    fun noBranchEverRaisesARateThatIsAlreadyUnderTheBound() {
        for (branch in EngineHyperRateBound.Branch.entries) {
            for (bg in listOf(85.0, 119.0, 120.0, 260.0)) {
                val v = EngineHyperRateBound.evaluate(branch, 1.2, 0.6, 5.0, bg, armed = true)
                assertFalse(v.wouldBind, "branch $branch at $bg")
                assertFalse(v.applied, "branch $branch at $bg")
                assertEquals(1.2, v.rateOutUph, absoluteTolerance = 1e-9, "branch $branch at $bg")
            }
        }
    }

    @Test
    fun badInputsNeverBind() {
        for ((raw, profile, factor) in listOf(Triple(Double.NaN, 0.6, 5.0), Triple(10.0, 0.0, 5.0), Triple(10.0, 0.6, Double.NaN))) {
            val v = EngineHyperRateBound.evaluate(EngineHyperRateBound.Branch.SLOW_RISE, raw, profile, factor, 200.0, armed = true)
            assertFalse(v.wouldBind)
            assertFalse(v.applied)
        }
    }
}
