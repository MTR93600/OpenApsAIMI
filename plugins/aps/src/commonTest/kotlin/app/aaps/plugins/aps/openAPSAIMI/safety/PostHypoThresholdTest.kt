package app.aaps.plugins.aps.openAPSAIMI.safety

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * In pregnancy (range 65-140) a past value of 65-75 is not a hypo for the post-hypo guards.
 * Without the pregnancy mode nothing changes.
 */
class PostHypoThresholdTest {

    @Test
    fun theThresholdOnlyGoesDownAndOnlyInPregnancy() {
        assertEquals(70.0, PostHypoThreshold.mgdl(70.0, pregnancyApplied = false))
        assertEquals(75.0, PostHypoThreshold.mgdl(75.0, pregnancyApplied = false))
        assertEquals(65.0, PostHypoThreshold.mgdl(70.0, pregnancyApplied = true))
        assertEquals(65.0, PostHypoThreshold.mgdl(75.0, pregnancyApplied = true))
        assertEquals(60.0, PostHypoThreshold.mgdl(60.0, pregnancyApplied = true))
    }

    private fun classify(firstBg: Float, hypoBelowMgdl: Double) = AimiPostHypoClassifier.classify(
        recentBGs = listOf(firstBg) + List(11) { 110f },
        cob = 0.0,
        explicitMealMode = false,
        shortAvgDelta = 1f,
        delta = 1f,
        slopeFromMinDeviation = 0.2,
        estimatedCarbs = 0.0,
        estimatedCarbsAgeMs = 0L,
        localHour = 12,
        targetBg = 100.0,
        lastHypoBelow70At = 0L,
        now = 1_000_000L,
        uamConfidence = { 0.0 },
        hypoBelowMgdl = hypoBelowMgdl,
    )

    @Test
    fun aReadingOf68StartsThePostHypoWindowOnlyOutsidePregnancy() {
        val usual = classify(68f, PostHypoThreshold.mgdl(AimiPostHypoClassifier.DEFAULT_HYPO_BELOW_MGDL, pregnancyApplied = false))
        assertTrue(usual.lastHypoBelow70At > 0L)
        val pregnancy = classify(68f, PostHypoThreshold.mgdl(AimiPostHypoClassifier.DEFAULT_HYPO_BELOW_MGDL, pregnancyApplied = true))
        assertIs<AimiPostHypoState.None>(pregnancy.state)
        assertEquals(0L, pregnancy.lastHypoBelow70At)
    }

    @Test
    fun aReadingOf62IsStillAHypoInPregnancy() {
        val pregnancy = classify(62f, PostHypoThreshold.mgdl(AimiPostHypoClassifier.DEFAULT_HYPO_BELOW_MGDL, pregnancyApplied = true))
        assertTrue(pregnancy.lastHypoBelow70At > 0L)
    }

    private fun gateInput(minBg75: Double, pregnancy: Boolean) = CorrectionAggressionGate.Input(
        bg = 95.0,
        targetBg = 100.0,
        deltaMgdl5m = 1.0,
        shortAvgDelta = 1.0,
        combinedDelta = 1.0,
        cob = 0.0,
        minBgLookback75m = minBg75,
        estimatedCarbs = 0.0,
        estimatedCarbsAgeMin = Double.MAX_VALUE,
        uamConfidence = 0.0,
        estimatedRa = 0.0,
        explicitMealMode = false,
        hasRecentMealEstimate = false,
        isConfirmedHighRise = false,
        reboundLowMgdl = PostHypoThreshold.mgdl(CorrectionAggressionGate.REBOUND_MIN_BG_LOOKBACK_MGDL, pregnancy),
    )

    @Test
    fun aMinimumOf68IsAReboundOnlyOutsidePregnancy() {
        assertEquals(
            CorrectionAggressionGate.Tier.REBOUND_GUARD,
            CorrectionAggressionGate.evaluate(gateInput(minBg75 = 68.0, pregnancy = false)).tier,
        )
        assertFalse(CorrectionAggressionGate.evaluate(gateInput(minBg75 = 68.0, pregnancy = true)).tier == CorrectionAggressionGate.Tier.REBOUND_GUARD)
    }

    @Test
    fun aMinimumOf60IsStillAReboundInPregnancy() {
        assertEquals(
            CorrectionAggressionGate.Tier.REBOUND_GUARD,
            CorrectionAggressionGate.evaluate(gateInput(minBg75 = 60.0, pregnancy = true)).tier,
        )
    }

    @Test
    fun theProjectionCapFollowsTheSameThreshold() {
        fun cap(pregnancy: Boolean) = PostHypoProjectionCap.capTerminalMgdl(
            bgMgdl = 95.0,
            targetBgMgdl = 100.0,
            deltaMgdl5m = 1.0,
            terminalMgdl = 250.0,
            minBgLookback75m = 68.0,
            hasIndependentMealEvidence = false,
            reboundLowMgdl = PostHypoThreshold.mgdl(CorrectionAggressionGate.REBOUND_MIN_BG_LOOKBACK_MGDL, pregnancy),
        )
        assertTrue(cap(pregnancy = false).wasCapped)
        assertFalse(cap(pregnancy = true).wasCapped)
    }
}
