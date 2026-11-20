// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSmbAdjuster
import app.aaps.core.interfaces.aps.ml.MlSmbAdjustment
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.plugins.aps.openAPSAIMI.orchestration.DoseTerminalSnapshot
import app.aaps.plugins.aps.openAPSAIMI.pkpd.zeroedAimiProfile
import app.aaps.plugins.aps.openAPSAIMI.scenario.ScenarioProjectionCurve
import app.aaps.plugins.aps.openAPSAIMI.scenario.ScenarioProjectionKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rules of the AIMI host of the AIMI ML plugin (spec 6, rules A1 to A12, H6-1), on [AimiMlTick].
 * That a tick without a plugin, or with a null answer, gives the same SMB as before is tested through
 * `finalizeAndCapSMB` in `ShellDecisionTraceTest`.
 */
class AimiMlTickTest {

    /** Answers [answer] to each `adjust`, or throws when [throwOnAdjust]. Records every call. */
    private class RecordingAdjuster(
        private val answer: MlSmbAdjustment? = null,
        private val throwOnAdjust: Boolean = false,
        private val throwOnReport: Boolean = false,
    ) : MlSmbAdjuster {

        val requests = mutableListOf<MlSmbRequest>()
        val finals = mutableListOf<Triple<String, Long, Double?>>()

        override fun adjust(request: MlSmbRequest): MlSmbAdjustment? {
            requests.add(request)
            if (throwOnAdjust) throw IllegalStateException("plugin failure")
            return answer
        }

        override fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?) {
            finals.add(Triple(hostId, timestamp, finalSmbU))
            if (throwOnReport) throw IllegalStateException("report failure")
        }
    }

    private val tickTime = 1_000_000L
    private val readingTime = 940_000L

    private fun answer(adjustmentU: Double, capU: Double) = MlSmbAdjustment(adjustmentU = adjustmentU, capU = capU, modelId = "test")

    private fun rt() = RT(runningDynamicIsf = false, timestamp = 5L)

    private fun newTick(adjuster: MlSmbAdjuster): AimiMlTick = AimiMlTick(adjuster, insulinEndHours = 5.0).apply {
        begin(
            timestamp = tickTime,
            glucoseStatus = GlucoseStatusAIMI(glucose = 160.0, delta = 3.0, shortAvgDelta = 2.5, longAvgDelta = 2.0, date = readingTime),
            iobU = 1.2,
            mealData = MealData(mealCOB = 20.0),
            autosensRatio = 1.1,
            profile = zeroedAimiProfile(carbRatio = 10.0).apply {
                sens = 45.0
                current_basal = 0.8
                max_iob = 4.0
            },
        )
    }

    private val logs = mutableListOf<String>()
    private val log: (String) -> Unit = { logs.add(it) }
    private val liveState = { AimiMlTickState(targetBgMgdl = 100.0, sensUsedMgdlPerU = 50.0, iobU = 1.5, maxIobU = 3.0, predBg30Mgdl = 170.0) }

    private fun refine(tick: AimiMlTick, baselineU: Double): Double =
        tick.refineSmb(baselineU, rt(), log, liveState)

    // --- A1, A2 --------------------------------------------------------------------------------------

    @Test
    fun hostIdentityFollowsRulesA1AndA2() {
        assertEquals("AIMI", AimiMlTick.HOST_ID)
        assertTrue(AimiMlTick.HOST_ID.length <= 16)
        assertTrue(AimiMlTick.HOST_ID.all { it.code in 0x20..0x7E })
        // Pre-L6 capture. Spec 6 section 3.5 gives 2 only to the post-L6 executor baseline.
        assertEquals(1, AimiMlTick.HOST_BASELINE_VERSION)
    }

    // --- request content (section 3.2) --------------------------------------------------------------

    @Test
    fun theRequestCarriesTheLiveTickValues() {
        val adjuster = RecordingAdjuster()

        refine(newTick(adjuster), baselineU = 0.40)

        val request = adjuster.requests.single()
        assertEquals("AIMI", request.hostId)
        assertEquals(1, request.hostBaselineVersion)
        assertEquals(tickTime, request.timestamp)
        assertEquals(readingTime, request.bgTimestamp)
        assertEquals(160.0, request.bgMgdl)
        assertEquals(3.0, request.deltaMgdl5m)
        assertEquals(1.5, request.iobU)
        assertEquals(20.0, request.cobG)
        assertEquals(100.0, request.targetBgMgdl)
        assertEquals(50.0, request.sensUsedMgdlPerU)
        assertEquals(1.1, request.sensitivityRatio)
        assertEquals(45.0, request.profileIsfMgdlPerU)
        assertEquals(10.0, request.profileIcGPerU)
        assertEquals(0.8, request.profileBasalUPerH)
        assertEquals(5.0, request.insulinEndHours)
        assertEquals(0.40, request.baselineSmbU)
        assertEquals(170.0, request.predBg30Mgdl)
        assertEquals(MlPredCurve.HOST_DEFINED, request.predCurve)
        assertEquals(3.0, request.maxIobU)
        assertNull(request.smbIntervalMin)
    }

    @Test
    fun withoutLiveValuesTheTickInputsAreUsedAndNothingIsZeroForUnknown() {
        val adjuster = RecordingAdjuster()
        val rT = rt()

        newTick(adjuster).endOfTick(rT, log) { AimiMlTickState() }

        val request = adjuster.requests.single()
        assertEquals(1.2, request.iobU)
        assertEquals(4.0, request.maxIobU)
        assertNull(request.targetBgMgdl)
        assertNull(request.sensUsedMgdlPerU)
        assertNull(request.predBg30Mgdl)
        assertNull(request.eventualBgMgdl)
        assertEquals(0.0, request.baselineSmbU)
    }

    @Test
    fun nonFiniteValuesAreSentAsNull() {
        val adjuster = RecordingAdjuster()

        newTick(adjuster).refineSmb(0.40, rt(), log) {
            AimiMlTickState(targetBgMgdl = Double.NaN, sensUsedMgdlPerU = Double.POSITIVE_INFINITY, iobU = Double.NaN, predBg30Mgdl = Double.NaN)
        }

        val request = adjuster.requests.single()
        assertNull(request.targetBgMgdl)
        assertNull(request.sensUsedMgdlPerU)
        assertNull(request.predBg30Mgdl)
        // A NaN live IOB falls back to the IOB of the tick inputs, never 0.
        assertEquals(1.2, request.iobU)
    }

    @Test
    fun aStateThatThrowsStillGivesOneCallAndTheAnswerIsStillChecked() {
        val adjuster = RecordingAdjuster(answer(-0.05, 0.15))

        val refinedU = newTick(adjuster).refineSmb(0.40, rt(), log) { throw IllegalStateException("broken") }

        assertEquals(1, adjuster.requests.size)
        // The answer is still checked and used: the state only feeds the request.
        assertEquals(0.35, refinedU, 1e-12)
    }

    // --- A5: no SMB wanted ---------------------------------------------------------------------------

    @Test
    fun aZeroOrNegativeOrBrokenBaselineIsSentAsZeroAndNeverGivesADose() {
        for (baselineU in listOf(0.0, -0.3, Double.NaN)) {
            val adjuster = RecordingAdjuster(answer(0.15, 0.15))

            val refinedU = refine(newTick(adjuster), baselineU)

            assertEquals(0.0, adjuster.requests.single().baselineSmbU)
            // The baseline comes back unchanged, so the tick behaves exactly as without the plugin.
            assertTrue(refinedU == baselineU || (refinedU.isNaN() && baselineU.isNaN()))
        }
    }

    // --- A6: one call per tick -----------------------------------------------------------------------

    @Test
    fun aSecondFinalizeOfTheSameTickIsNotAdjusted() {
        val adjuster = RecordingAdjuster(answer(-0.05, 0.15))
        val tick = newTick(adjuster)

        assertEquals(0.35, refine(tick, 0.40), 1e-12)
        assertEquals(0.30, refine(tick, 0.30))
        tick.endOfTick(rt(), log, liveState)
        tick.finish(rt(), log)

        assertEquals(1, adjuster.requests.size)
    }

    @Test
    fun aTickThatNeverReachesTheTerminalCallsOnceWithBaselineZero() {
        val adjuster = RecordingAdjuster()
        val tick = newTick(adjuster)

        tick.endOfTick(rt(), log, liveState)
        tick.finish(rt(), log)

        assertEquals(1, adjuster.requests.size)
        assertEquals(0.0, adjuster.requests.single().baselineSmbU)
    }

    @Test
    fun aFailedTickStillCallsOnceFromFinish() {
        val adjuster = RecordingAdjuster()

        newTick(adjuster).finish(rt(), log)

        assertEquals(1, adjuster.requests.size)
        assertEquals(0.0, adjuster.requests.single().baselineSmbU)
        assertEquals(1, adjuster.finals.size)
    }

    // --- A7: host barrier ----------------------------------------------------------------------------

    @Test
    fun anAnswerOutsideRuleA7IsIgnoredAndLogged() {
        // Cap above 0.15 U, above its own cap, above 50 % of the baseline.
        for (bad in listOf(answer(0.30, 0.30), answer(0.06, 0.05), answer(0.15, 0.15), answer(Double.NaN, 0.05))) {
            logs.clear()

            assertEquals(0.20, refine(newTick(RecordingAdjuster(bad)), 0.20))
            assertTrue(logs.joinToString(" ").contains("ignored"))
        }
    }

    @Test
    fun aLowerAnswerWithinRuleA7IsAddedBeforeTheCaps() {
        assertEquals(0.35, refine(newTick(RecordingAdjuster(answer(-0.05, 0.15))), 0.40), 1e-12)
        assertEquals(0.40, refine(newTick(RecordingAdjuster(answer(0.0, 0.15))), 0.40), 1e-12)
    }

    // --- A8 before lot L6: only lower doses ----------------------------------------------------------

    @Test
    fun aPositiveAnswerIsRecordedButNeverApplied() {
        logs.clear()
        val adjuster = RecordingAdjuster(answer(0.05, 0.15))

        // Some AIMI caps run before the baseline and are not applied again: a higher dose could pass them.
        assertEquals(0.40, refine(newTick(adjuster), 0.40))
        assertEquals(0.40, adjuster.requests.single().baselineSmbU)
        assertTrue(logs.joinToString(" ").contains("not applied"))
    }

    @Test
    fun aLowerDoseIsNeverClippedToTheMaxIobHeadroom() {
        // AIMI applies (and may relax) max IOB itself, after this point. The host does not cut the baseline.
        assertEquals(2.90, refine(newTick(RecordingAdjuster(answer(-0.10, 0.15))), 3.0), 1e-12)
    }

    // --- A11: null answer ----------------------------------------------------------------------------

    @Test
    fun aNullAnswerKeepsTheBaseline() {
        assertEquals(3.0, refine(newTick(RecordingAdjuster(null)), 3.0))
    }

    // --- A12: a plugin that throws -------------------------------------------------------------------

    @Test
    fun anAdjustThatThrowsKeepsTheBaseline() {
        logs.clear()

        assertEquals(0.40, refine(newTick(RecordingAdjuster(throwOnAdjust = true)), 0.40))
        assertTrue(logs.joinToString(" ").contains("adjust failed"))
    }

    @Test
    fun aReportFinalThatThrowsDoesNotBreakTheTick() {
        val adjuster = RecordingAdjuster(throwOnReport = true)
        logs.clear()

        newTick(adjuster).finish(rt().apply { units = 0.2 }, log)

        assertEquals(1, adjuster.finals.size)
        assertTrue(logs.joinToString(" ").contains("reportFinal failed"))
    }

    // --- A10: final SMB ------------------------------------------------------------------------------

    @Test
    fun finishReportsTheDecidedSmbOnce() {
        val adjuster = RecordingAdjuster()
        val tick = newTick(adjuster)

        tick.finish(rt().apply { units = 0.25 }, log)
        tick.finish(rt().apply { units = 0.50 }, log)

        val (hostId, timestamp, finalSmbU) = adjuster.finals.single()
        assertEquals("AIMI", hostId)
        assertEquals(tickTime, timestamp)
        assertEquals(0.25, finalSmbU)
    }

    @Test
    fun finishReportsZeroWhenThereIsNoSmb() {
        val adjuster = RecordingAdjuster()

        newTick(adjuster).finish(rt(), log)

        assertEquals(0.0, adjuster.finals.single().third)
    }

    @Test
    fun finishReportsNullForANonFiniteSmb() {
        val adjuster = RecordingAdjuster()

        newTick(adjuster).finish(rt().apply { units = Double.NaN }, log)

        assertNull(adjuster.finals.single().third)
    }

    // --- H6-1: the +30 min prediction ----------------------------------------------------------------

    private fun snapshot(eventual: Double, clamp: Boolean = false, plateau: Boolean = false) = DoseTerminalSnapshot(
        eventualMgdl = eventual,
        minPredMgdl = 80.0,
        source = "test",
        authorityApplied = false,
        clampReconciled = clamp,
        clampReason = null,
        predBGsRemapped = false,
        plateauFloorLifted = plateau,
    )

    /** 49 points from [start], one step of [step] mg/dL every 5 min. Point 6 is start + 6 x step. */
    private fun scenario(start: Int, step: Int): ScenarioProjectionCurve {
        val points = List(49) { start + it * step }
        return ScenarioProjectionCurve(
            kind = ScenarioProjectionKind.SCENARIO_BEST,
            pointsMgdl = points,
            terminalMgdl = points.last().toDouble(),
            pathMinMgdl = points.min().toDouble(),
            pathMinHitFloor = false,
        )
    }

    private fun hybrid(start: Double, step: Double): List<Double> = List(49) { start + it * step }

    @Test
    fun theScenarioWinsWhenEventualIsItsEndAndAbovePkpd() {
        // Scenario 150 -> 342, PKPD 200. Eventual 342 is the scenario end.
        val best = scenario(150, 4)

        assertEquals(174.0, AimiMlTick.predBg30(342.0, snapshot(342.0), 200.0, best, hybrid(150.0, 1.0)))
        // 0.4 mg/dL away is the same terminal.
        assertEquals(174.0, AimiMlTick.predBg30(342.4, snapshot(342.4), 200.0, best, hybrid(150.0, 1.0)))
    }

    @Test
    fun theHybridIsUsedWhenEventualIsThePkpdEventual() {
        // Hybrid 150 -> 198, PKPD 198, scenario somewhere else.
        val curve = hybrid(150.0, 1.0)

        assertEquals(156.0, AimiMlTick.predBg30(198.0, snapshot(198.0), 198.0, scenario(150, 4), curve))
        assertEquals(156.0, AimiMlTick.predBg30(198.0, snapshot(198.0), 198.0, null, curve))
    }

    @Test
    fun aScenarioEqualToPkpdIsNotTheScenarioCase() {
        // Scenario end 198 equals PKPD 198: "> PKPD" fails, so the hybrid rule decides.
        val equalScenario = scenario(150, 1)

        assertEquals(156.0, AimiMlTick.predBg30(198.0, snapshot(198.0), 198.0, equalScenario, hybrid(150.0, 1.0)))
        assertNull(AimiMlTick.predBg30(198.0, snapshot(198.0), 198.0, equalScenario, hybrid(150.0, 2.0)))
    }

    @Test
    fun aClampOrPlateauLiftGivesNull() {
        val best = scenario(150, 4)

        assertNull(AimiMlTick.predBg30(342.0, snapshot(342.0, clamp = true), 200.0, best, null))
        assertNull(AimiMlTick.predBg30(198.0, snapshot(198.0, plateau = true), 198.0, null, hybrid(150.0, 1.0)))
    }

    @Test
    fun anEventualOnNoCurveGivesNull() {
        // 250 is neither the scenario end (342) nor the PKPD eventual (198).
        assertNull(AimiMlTick.predBg30(250.0, snapshot(250.0), 198.0, scenario(150, 4), hybrid(150.0, 1.0)))
        // Hybrid end 198 is not the PKPD eventual 210.
        assertNull(AimiMlTick.predBg30(210.0, snapshot(210.0), 210.0, null, hybrid(150.0, 1.0)))
    }

    @Test
    fun anEventualChangedAfterThePublishGivesNull() {
        assertNull(AimiMlTick.predBg30(199.0, snapshot(198.0), 198.0, null, hybrid(150.0, 1.0)))
        assertNull(AimiMlTick.predBg30(null, snapshot(198.0), 198.0, null, hybrid(150.0, 1.0)))
    }

    @Test
    fun missingInputsGiveNull() {
        assertNull(AimiMlTick.predBg30(198.0, null, 198.0, null, hybrid(150.0, 1.0)))
        assertNull(AimiMlTick.predBg30(198.0, snapshot(198.0), null, null, hybrid(150.0, 1.0)))
        assertNull(AimiMlTick.predBg30(198.0, snapshot(198.0), 198.0, null, null))
    }

    @Test
    fun aCurveShorterThanSevenPointsGivesNull() {
        // Fallback series of 1 or 3 points (spec 6, H6-3).
        val shortHybrid = listOf(150.0, 160.0, 198.0)
        val shortScenario = ScenarioProjectionCurve(
            kind = ScenarioProjectionKind.SCENARIO_BEST,
            pointsMgdl = listOf(150, 300),
            terminalMgdl = 300.0,
            pathMinMgdl = 150.0,
            pathMinHitFloor = false,
        )

        assertNull(AimiMlTick.predBg30(198.0, snapshot(198.0), 198.0, null, shortHybrid))
        assertNull(AimiMlTick.predBg30(300.0, snapshot(300.0), 200.0, shortScenario, null))
    }
}
