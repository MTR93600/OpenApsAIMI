package app.aaps.plugins.aps.openAPSAIMI.pkpd

import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.plugins.aps.openAPSAIMI.aimiWallClockMs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FclMealMomentumTest {

    @Test
    fun fclMealInItsWindowWithTheOptionOnGivesTheSlowDecay() {
        assertEquals(FclMealMomentum.DECAY, FclMealMomentum.hybridDecay("fcl", 0L) { true })
        assertEquals(FclMealMomentum.DECAY, FclMealMomentum.hybridDecay("fcl", 119L) { true })
    }

    @Test
    fun optionOffGivesTheUsualDecay() {
        assertNull(FclMealMomentum.hybridDecay("fcl", 30L) { false })
    }

    @Test
    fun noFclMealDoesNotReadTheOption() {
        var read = false
        val option = { read = true; true }
        assertNull(FclMealMomentum.hybridDecay(null, null, option))
        assertNull(FclMealMomentum.hybridDecay("lunch", 30L, option))
        assertNull(FclMealMomentum.hybridDecay("fcl", 120L, option))
        assertNull(FclMealMomentum.hybridDecay("fcl", -1L, option))
        assertNull(FclMealMomentum.hybridDecay("fcl", null, option))
        assertFalse(read)
    }

    @Test
    fun slowDecayRaisesOnlyTheHybridCurve() {
        val profile = zeroedAimiProfile(carbRatio = 10.0, peakTime = 75.0)
        // FCL meal: a large insulin stack holds BG flat (the meal is absorbing), so the momentum is big.
        val now = aimiWallClockMs()
        val iob = arrayOf(IobTotal(time = now, iob = 7.0, activity = 0.06))
        fun curves(decay: Double?) = AdvancedPredictionEngine.predictCurves(
            currentBG = 150.0,
            nowMs = now,
            iobArray = iob,
            finalSensitivity = 90.0,
            cobG = 0.0,
            profile = profile,
            delta = -1.0,
            horizonMinutes = 60,
            hybridMomentumDecay = decay,
        )
        val usual = curves(null)
        val fcl = curves(FclMealMomentum.DECAY)

        assertTrue(fcl.hybrid[6] > usual.hybrid[6] + 5.0, "hybrid at 30 min: usual=${usual.hybrid[6]} fcl=${fcl.hybrid[6]}")
        assertTrue(usual.hybrid.min() <= 39.0 + 1e-9, "the usual curve falls to the floor: ${usual.hybrid}")
        assertEquals(usual.iob, fcl.iob)
        assertEquals(usual.cob, fcl.cob)
        assertEquals(usual.uam, fcl.uam)
        assertEquals(usual.zt, fcl.zt)
    }

    @Test
    fun noOverrideKeepsTheCurvesAsBefore() {
        val profile = zeroedAimiProfile(carbRatio = 10.0, peakTime = 75.0)
        val now = aimiWallClockMs()
        val iob = arrayOf(IobTotal(time = now, iob = 3.0, activity = 0.02))
        fun curves() = AdvancedPredictionEngine.predictCurves(
            currentBG = 140.0, nowMs = now, iobArray = iob, finalSensitivity = 50.0, cobG = 0.0, profile = profile, delta = 4.0, horizonMinutes = 60,
        )
        val a = curves()
        val b = AdvancedPredictionEngine.predictCurves(
            currentBG = 140.0, nowMs = now, iobArray = iob, finalSensitivity = 50.0, cobG = 0.0, profile = profile, delta = 4.0, horizonMinutes = 60,
            hybridMomentumDecay = null,
        )
        assertEquals(a.hybrid, b.hybrid)
    }
}
