// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlMealSignal
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSmbAdjuster
import app.aaps.core.interfaces.aps.ml.MlSmbAdjustment
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.aps.ml.MlSmbValue
import app.aaps.core.interfaces.aps.ml.MlValueState
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiRecentSteps
import app.aaps.plugins.aps.openAPSAIMI.effects.mlSteps
import app.aaps.plugins.aps.openAPSAIMI.orchestration.DoseTerminalSnapshot
import app.aaps.plugins.aps.openAPSAIMI.pkpd.zeroedAimiProfile
import app.aaps.plugins.aps.openAPSAIMI.scenario.ScenarioProjectionCurve
import app.aaps.plugins.aps.openAPSAIMI.scenario.ScenarioProjectionKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The AIMI host of the AIMI ML plugin in VALUE mode (spec 7 section 2.1, spec 6 rules A1, A2, A10,
 * A12 and H6-1), on [AimiMlTick]. That `finalizeAndCapSMB` no longer calls the plugin, and that
 * `calculateSMBFromModel` keeps the UAM model value without an ACTIVE answer, is tested on the real
 * engine in `ShellDecisionTraceTest`.
 */
class AimiMlTickTest {

    /** Answers [value] to each `predictValue`, or throws when [throwOnValue]. Records every call. */
    private class RecordingAdjuster(
        private val value: MlSmbValue? = null,
        private val throwOnValue: Boolean = false,
        private val throwOnReport: Boolean = false,
    ) : MlSmbAdjuster {

        val requests = mutableListOf<MlSmbRequest>()
        val adjustRequests = mutableListOf<MlSmbRequest>()
        val finals = mutableListOf<Triple<String, Long, Double?>>()

        // RESIDUAL mode: the OpenAPS SMB host only. AIMI must never call it.
        override fun adjust(request: MlSmbRequest): MlSmbAdjustment? {
            adjustRequests.add(request)
            return null
        }

        override fun predictValue(request: MlSmbRequest): MlSmbValue? {
            requests.add(request)
            if (throwOnValue) throw IllegalStateException("plugin failure")
            return value
        }

        override fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?) {
            finals.add(Triple(hostId, timestamp, finalSmbU))
            if (throwOnReport) throw IllegalStateException("report failure")
        }
    }

    private val minute = 60_000L
    private val tickTime = 1_700_000_000_000L
    private val readingTime = tickTime - minute

    private fun value(valueU: Double, state: MlValueState = MlValueState.ACTIVE) = MlSmbValue(valueU = valueU, modelId = "test", state = state)

    private fun rt() = RT(runningDynamicIsf = false, timestamp = 5L)

    private fun newTick(
        adjuster: MlSmbAdjuster,
        mealData: MealData = MealData(mealCOB = 20.0),
        uamMemory: AimiMlUamMemory = AimiMlUamMemory(),
        timestamp: Long = tickTime,
    ): AimiMlTick = AimiMlTick(adjuster, insulinEndHours = 5.0, uamMemory = uamMemory).apply {
        begin(
            timestamp = timestamp,
            glucoseStatus = GlucoseStatusAIMI(glucose = 160.0, delta = 3.0, shortAvgDelta = 2.5, longAvgDelta = 2.0, date = readingTime),
            iobU = 1.2,
            mealData = mealData,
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

    /** maxSMB 0.5 U, high BG cap 1.0 U, no meal mode, no honeymoon. */
    private fun cap(bg: Double = 160.0, honeymoon: Boolean = false, mealMode: Boolean = false, maxSmb: Double = 0.5, maxSmbHb: Double = 1.0) =
        AimiMlValueCap(maxSmbU = maxSmb, maxSmbHighBgU = maxSmbHb, bgMgdl = bg, honeymoon = honeymoon, mealModeActive = mealMode)

    private val someSteps = AimiRecentSteps(steps5 = 120, steps10 = 300, steps15 = 450, steps30 = 900, steps60 = 1500, steps180 = 4000)

    private fun liveState(
        steps: AimiRecentSteps? = someSteps,
        declaredMealAgeMin: Long? = null,
        declaredMealKeyword: String? = null,
        declaredMealActive: Boolean = false,
        rawFirstWave: Boolean = false,
        mealFieldsRead: Boolean = true,
        uamKnown: Boolean = true,
    ) = AimiMlTickState(
        targetBgMgdl = 100.0,
        sensUsedMgdlPerU = 50.0,
        iobU = 1.5,
        maxIobU = 3.0,
        predBg30Mgdl = 170.0,
        steps = steps,
        mealFieldsRead = mealFieldsRead,
        uamKnown = uamKnown,
        declaredMealAgeMin = declaredMealAgeMin,
        declaredMealKeyword = declaredMealKeyword,
        declaredMealActive = declaredMealActive,
        rawFirstWave = rawFirstWave,
    )

    private fun modelValue(
        tick: AimiMlTick,
        uamModelU: Float,
        rT: RT? = rt(),
        cap: AimiMlValueCap = cap(),
        state: () -> AimiMlTickState = { liveState() },
    ): Float = tick.modelValue(uamModelU, rT, { cap }, log, state)

    /** The request of one tick that reached calculateSMBFromModel with [state]. */
    private fun requestFor(
        state: AimiMlTickState,
        mealData: MealData = MealData(mealCOB = 20.0),
        uamMemory: AimiMlUamMemory = AimiMlUamMemory(),
        timestamp: Long = tickTime,
    ): MlSmbRequest {
        val adjuster = RecordingAdjuster()
        modelValue(newTick(adjuster, mealData, uamMemory, timestamp), 0.2f) { state }
        return adjuster.requests.single()
    }

    // --- A1, A2 --------------------------------------------------------------------------------------

    @Test
    fun hostIdentityFollowsRulesA1AndA2() {
        assertEquals("AIMI", AimiMlTick.HOST_ID)
        assertTrue(AimiMlTick.HOST_ID.length <= 16)
        assertTrue(AimiMlTick.HOST_ID.all { it.code in 0x20..0x7E })
        // Spec 7 section 2.1, point 6: the baseline is the UAM model output.
        assertEquals(3, AimiMlTick.HOST_BASELINE_VERSION)
    }

    // --- one call per tick ---------------------------------------------------------------------------

    @Test
    fun theTickAsksThePluginOnceEvenWhenTheModelIsCalledSeveralTimes() {
        val adjuster = RecordingAdjuster(value(0.3))
        val tick = newTick(adjuster)

        // calculateSMBFromModel from the UAM stage, then from neuralnetwork5 (no RT there).
        assertEquals(0.3f, modelValue(tick, 0.2f), 1e-6f)
        assertEquals(0.3f, modelValue(tick, 0.25f, rT = null), 1e-6f)
        assertEquals(0.3f, modelValue(tick, 0.1f), 1e-6f)
        tick.endOfTick(rt(), log) { liveState() }
        tick.finish(rt(), log)

        assertEquals(1, adjuster.requests.size)
        assertEquals(0.2, adjuster.requests.single().baselineSmbU, 1e-6)
        assertTrue(adjuster.adjustRequests.isEmpty())
        assertEquals(1, adjuster.finals.size)
    }

    @Test
    fun withoutAnAnswerALaterCallKeepsItsOwnUamModelValue() {
        val adjuster = RecordingAdjuster(null)
        val tick = newTick(adjuster)

        assertEquals(0.2f, modelValue(tick, 0.2f))
        // The second call recomputes the UAM model value, as before: its own value comes back.
        assertEquals(0.25f, modelValue(tick, 0.25f, rT = null))
        assertEquals(1, adjuster.requests.size)
    }

    @Test
    fun aFirstCallWithoutRtDoesNotAskThePlugin() {
        val adjuster = RecordingAdjuster(value(0.3))
        val tick = newTick(adjuster)

        assertEquals(0.2f, modelValue(tick, 0.2f, rT = null))
        assertTrue(adjuster.requests.isEmpty())
        assertEquals(0.3f, modelValue(tick, 0.2f), 1e-6f)
        assertEquals(1, adjuster.requests.size)
    }

    // --- the value rule (spec 7 section 2.1, point 3) ------------------------------------------------

    @Test
    fun everyAnswerThatIsNotAnActiveUsableValueGivesTheUamModelValueExactly() {
        val uamModelU = 0.37f
        val cases = listOf(
            RecordingAdjuster(null),
            RecordingAdjuster(value(0.9, MlValueState.SHADOW)),
            RecordingAdjuster(value(Double.NaN)),
            RecordingAdjuster(value(Double.POSITIVE_INFINITY)),
            RecordingAdjuster(value(-0.1)),
            RecordingAdjuster(throwOnValue = true),
        )
        for (adjuster in cases) {
            assertEquals(uamModelU, modelValue(newTick(adjuster), uamModelU))
            assertEquals(1, adjuster.requests.size)
        }
    }

    @Test
    fun aPluginThatThrowsIsLogged() {
        logs.clear()

        modelValue(newTick(RecordingAdjuster(throwOnValue = true)), 0.2f)

        assertTrue(logs.joinToString(" ").contains("predictValue failed"))
    }

    @Test
    fun anActiveValueIsUsedAndCappedByMaxSmb() {
        // BG 110, no meal mode: the normal cap, maxSMB 0.5.
        val normal = cap(bg = 110.0)
        assertEquals(0.3f, modelValue(newTick(RecordingAdjuster(value(0.3))), 0.1f, cap = normal), 1e-6f)
        // Above maxSMB 0.5: cut to 0.5.
        assertEquals(0.5f, modelValue(newTick(RecordingAdjuster(value(2.0))), 0.1f, cap = normal), 1e-6f)
        // An active 0 means no model SMB, even when the UAM model asked for some.
        assertEquals(0.0f, modelValue(newTick(RecordingAdjuster(value(0.0))), 0.4f, cap = normal))
    }

    @Test
    fun aCapThatThrowsOrIsNotFiniteKeepsTheUamModelValue() {
        val tick = newTick(RecordingAdjuster(value(0.3)))
        assertEquals(0.2f, tick.modelValue(0.2f, rt(), { throw IllegalStateException("no cap") }, log) { liveState() })

        // BG 110: the normal cap is the one chosen.
        assertEquals(0.2f, modelValue(newTick(RecordingAdjuster(value(0.3))), 0.2f, cap = cap(bg = 110.0, maxSmb = Double.NaN)))
        assertEquals(0.2f, modelValue(newTick(RecordingAdjuster(value(0.3))), 0.2f, cap = cap(bg = 110.0, maxSmb = -1.0)))
    }

    @Test
    fun aStateThatThrowsStillGivesOneCallAndTheAnswerIsStillUsed() {
        val adjuster = RecordingAdjuster(value(0.3))

        val result = modelValue(newTick(adjuster), 0.2f) { throw IllegalStateException("broken") }

        assertEquals(1, adjuster.requests.size)
        assertEquals(0.3f, result, 1e-6f)
        // Without the state, steps and meal signal are unknown, never 0 or "no meal".
        assertFalse(adjuster.requests.single().stepsAvailable)
        assertNull(adjuster.requests.single().mealSignalAgeMin)
    }

    @Test
    fun theCapFollowsTheExecutorChoice() {
        // BG > 120, UAM slope >= 1, no honeymoon: the high BG cap.
        assertEquals(1.0, AimiMlTick.valueCapU(cap(bg = 180.0), 1.5))
        // Honeymoon, or a slope below 1, or an unknown slope: the normal cap.
        assertEquals(0.5, AimiMlTick.valueCapU(cap(bg = 180.0, honeymoon = true), 1.5))
        assertEquals(0.5, AimiMlTick.valueCapU(cap(bg = 180.0), 0.5))
        assertEquals(0.5, AimiMlTick.valueCapU(cap(bg = 180.0), null))
        assertEquals(0.5, AimiMlTick.valueCapU(cap(bg = 180.0), Double.NaN))
        // BG 120 is not above 120.
        assertEquals(0.5, AimiMlTick.valueCapU(cap(bg = 120.0), 1.5))
        // A meal mode with BG > 100: the high BG cap, also in honeymoon.
        assertEquals(1.0, AimiMlTick.valueCapU(cap(bg = 110.0, mealMode = true, honeymoon = true), null))
        assertEquals(0.5, AimiMlTick.valueCapU(cap(bg = 100.0, mealMode = true), null))
        assertNull(AimiMlTick.valueCapU(cap(maxSmb = Double.NaN), null))
    }

    @Test
    fun theSlopeOfTheMealDataSelectsTheHighBgCap() {
        val rising = MealData(mealCOB = 0.0, slopeFromMinDeviation = 2.0)

        assertEquals(0.8f, modelValue(newTick(RecordingAdjuster(value(0.8)), rising), 0.1f, cap = cap(bg = 180.0)), 1e-6f)
        // The default slope of MealData (999) is a rise too, exactly as in the executor.
        assertEquals(0.8f, modelValue(newTick(RecordingAdjuster(value(0.8))), 0.1f, cap = cap(bg = 180.0)), 1e-6f)
        // Below 1: maxSMB 0.5.
        val flat = MealData(mealCOB = 0.0, slopeFromMinDeviation = 0.2)
        assertEquals(0.5f, modelValue(newTick(RecordingAdjuster(value(0.8)), flat), 0.1f, cap = cap(bg = 180.0)), 1e-6f)
    }

    @Test
    fun theCapOfTheFirstCallIsKeptForTheWholeTick() {
        val adjuster = RecordingAdjuster(value(2.0))
        val tick = newTick(adjuster, MealData(mealCOB = 0.0, slopeFromMinDeviation = 0.2))

        // First call: maxSMB 0.5.
        assertEquals(0.5f, modelValue(tick, 0.1f, cap = cap(maxSmb = 0.5)), 1e-6f)
        // neuralnetwork5: maxSMB raised to 30 U by the meal advisor one-shot. Same value.
        assertEquals(0.5f, modelValue(tick, 0.1f, rT = null, cap = cap(maxSmb = 30.0, maxSmbHb = 30.0)), 1e-6f)
        // A cap that throws later is not read either.
        assertEquals(0.5f, tick.modelValue(0.1f, rt(), { throw IllegalStateException("no cap") }, log) { liveState() }, 1e-6f)
        assertEquals(1, adjuster.requests.size)
        assertEquals(0.5, adjuster.requests.single().maxSmbU)
    }

    @Test
    fun aCapThatFailsOnTheFirstCallKeepsTheUamModelValueForTheWholeTick() {
        val adjuster = RecordingAdjuster(value(0.3))
        val tick = newTick(adjuster)

        assertEquals(0.2f, tick.modelValue(0.2f, rt(), { throw IllegalStateException("no cap") }, log) { liveState() })
        // A later call with a readable cap still keeps its own UAM model value.
        assertEquals(0.25f, modelValue(tick, 0.25f, rT = null))
        // The plugin was still asked, with an unknown maxSMB.
        assertEquals(1, adjuster.requests.size)
        assertNull(adjuster.requests.single().maxSmbU)
    }

    @Test
    fun theRequestCarriesTheCapOfTheTickAndNullWhenItIsNotKnown() {
        // BG 180 and a rise: the high BG cap 1.0 is the cap of the tick.
        val adjuster = RecordingAdjuster(value(0.3))
        modelValue(newTick(adjuster), 0.2f, cap = cap(bg = 180.0))
        assertEquals(1.0, adjuster.requests.single().maxSmbU)

        // Not finite: null.
        val nan = RecordingAdjuster(value(0.3))
        modelValue(newTick(nan), 0.2f, cap = cap(bg = 110.0, maxSmb = Double.NaN))
        assertNull(nan.requests.single().maxSmbU)

        // A tick that never reached the model: no cap read, null.
        val early = RecordingAdjuster(value(0.3))
        newTick(early).endOfTick(rt(), log) { liveState() }
        assertNull(early.requests.single().maxSmbU)
    }

    @Test
    fun theDirectRuleMatchesTheSpec() {
        assertEquals(0.2f, AimiMlTick.chooseValue(0.2f, null, 0.5))
        assertEquals(0.2f, AimiMlTick.chooseValue(0.2f, value(0.4, MlValueState.SHADOW), 0.5))
        assertEquals(0.4f, AimiMlTick.chooseValue(0.2f, value(0.4), 0.5), 1e-6f)
        assertEquals(0.5f, AimiMlTick.chooseValue(0.2f, value(0.9), 0.5), 1e-6f)
        assertEquals(0.2f, AimiMlTick.chooseValue(0.2f, value(0.4), null))
    }

    // --- request content -----------------------------------------------------------------------------

    @Test
    fun theRequestCarriesTheValueModeAndTheLiveTickValues() {
        val request = requestFor(liveState())

        assertEquals("AIMI", request.hostId)
        assertEquals(3, request.hostBaselineVersion)
        assertEquals(MlHeadMode.VALUE, request.headMode)
        assertEquals(0.2, request.baselineSmbU, 1e-6)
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
        assertEquals(170.0, request.predBg30Mgdl)
        assertEquals(MlPredCurve.HOST_DEFINED, request.predCurve)
        assertEquals(3.0, request.maxIobU)
        assertNull(request.smbIntervalMin)
    }

    @Test
    fun nonFiniteValuesAreSentAsNull() {
        val request = requestFor(
            AimiMlTickState(targetBgMgdl = Double.NaN, sensUsedMgdlPerU = Double.POSITIVE_INFINITY, iobU = Double.NaN, predBg30Mgdl = Double.NaN),
        )

        assertNull(request.targetBgMgdl)
        assertNull(request.sensUsedMgdlPerU)
        assertNull(request.predBg30Mgdl)
        // A NaN live IOB falls back to the IOB of the tick inputs, never 0.
        assertEquals(1.2, request.iobU)
    }

    // --- steps (spec 7 section 4) --------------------------------------------------------------------

    @Test
    fun knownStepsAreSentWithStepsAvailable() {
        val request = requestFor(liveState())

        assertTrue(request.stepsAvailable)
        assertEquals(120, request.steps5m)
        assertEquals(300, request.steps10m)
        assertEquals(450, request.steps15m)
        assertEquals(900, request.steps30m)
        assertEquals(1500, request.steps60m)
        assertEquals(4000, request.steps180m)
    }

    @Test
    fun sixMeasuredZerosAtNightAreAvailableAndStayZero() {
        val request = requestFor(liveState(steps = AimiRecentSteps(0, 0, 0, 0, 0, 0)))

        assertTrue(request.stepsAvailable)
        assertEquals(0, request.steps5m)
        assertEquals(0, request.steps10m)
        assertEquals(0, request.steps15m)
        assertEquals(0, request.steps30m)
        assertEquals(0, request.steps60m)
        assertEquals(0, request.steps180m)
    }

    @Test
    fun aPartialAnswerIsNotAvailableAndEveryWindowIsNull() {
        for (steps in listOf(AimiRecentSteps(0, 0, null, 0, 0, 0), AimiRecentSteps(-1, 20, 30, 40, 50, 60))) {
            val request = requestFor(liveState(steps = steps))

            assertFalse(request.stepsAvailable)
            assertNull(request.steps5m)
            assertNull(request.steps10m)
            assertNull(request.steps15m)
            assertNull(request.steps30m)
            assertNull(request.steps60m)
            assertNull(request.steps180m)
        }
    }

    @Test
    fun allKnownNeedsSixWindowsOfZeroOrMore() {
        assertTrue(AimiRecentSteps(0, 0, 0, 0, 0, 0).allKnown)
        assertTrue(AimiRecentSteps(1, 2, 3, 4, 5, 6).allKnown)
        assertFalse(AimiRecentSteps(1, 2, 3, 4, 5, null).allKnown)
        assertFalse(AimiRecentSteps(null, 2, 3, 4, 5, 6).allKnown)
        assertFalse(AimiRecentSteps(1, 2, -3, 4, 5, 6).allKnown)
        assertFalse(AimiRecentSteps(null, null, null, null, null, null).allKnown)
    }

    @Test
    fun missingStepsAreNullAndNotAvailableNeverZero() {
        for (steps in listOf(null, AimiRecentSteps(null, null, null, null, null, null))) {
            val request = requestFor(liveState(steps = steps))

            assertFalse(request.stepsAvailable)
            assertNull(request.steps5m)
            assertNull(request.steps10m)
            assertNull(request.steps15m)
            assertNull(request.steps30m)
            assertNull(request.steps60m)
            assertNull(request.steps180m)
        }
    }

    @Test
    fun theMlStepsUseThePhoneOnlyWhenTheWatchIsNotCompleteAndThePhoneIs() {
        val watchFull = AimiRecentSteps(10, 20, 30, 40, 50, 60)
        val watchPartial = AimiRecentSteps(steps5 = 50, steps10 = null, steps15 = null, steps30 = null, steps60 = null, steps180 = null)
        val none = AimiRecentSteps(null, null, null, null, null, null)
        val phone = AimiRecentSteps(1, 2, 3, 4, 5, 6)
        val phoneNight = AimiRecentSteps(0, 0, 0, 0, 0, 0)
        val phonePartial = AimiRecentSteps(1, 2, 3, null, 5, 6)

        // Phone mode: the loaded steps already are the phone, never read twice.
        assertEquals(none, mlSteps(watchMode = false, loaded = none) { fail("phone read twice") })
        assertEquals(phonePartial, mlSteps(watchMode = false, loaded = phonePartial) { fail("phone read twice") })
        // Watch mode with a complete watch answer: the watch, the phone is not read.
        assertEquals(watchFull, mlSteps(watchMode = true, loaded = watchFull) { fail("phone read with complete watch data") })
        // Watch not complete and phone complete: the phone answer, entirely.
        assertEquals(phone, mlSteps(watchMode = true, loaded = none) { phone })
        assertEquals(phone, mlSteps(watchMode = true, loaded = watchPartial) { phone })
        assertEquals(phoneNight, mlSteps(watchMode = true, loaded = watchPartial) { phoneNight })
        // Watch not complete and phone not complete: the watch answer is kept, never mixed window by window.
        assertEquals(watchPartial, mlSteps(watchMode = true, loaded = watchPartial) { phonePartial })
        assertEquals(none, mlSteps(watchMode = true, loaded = none) { none })
    }

    // --- meal signal (spec 7 section 5) --------------------------------------------------------------

    @Test
    fun carbsGiveACarbsSignalWithTheirAge() {
        val request = requestFor(liveState(), mealData = MealData(mealCOB = 20.0, lastCarbTime = tickTime - 30 * minute))

        assertEquals(MlMealSignal.CARBS, request.mealSignal)
        assertNull(request.mealSignalTag)
        assertEquals(30, request.mealSignalAgeMin)
    }

    @Test
    fun aLastCarbTimeOfZeroGivesNoCarbsSignal() {
        // This tests lastCarbTime = 0 only, not the carbs entries: AAPS leaves 0 g entries out of
        // MealData.lastCarbTime, but a NEGATIVE entry does set it and gives a CARBS signal (spec 7
        // section 8, open question).
        val request = requestFor(liveState(), mealData = MealData(mealCOB = 0.0, lastCarbTime = 0L))

        assertNull(request.mealSignal)
        assertNull(request.mealSignalTag)
        assertEquals(MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN, request.mealSignalAgeMin)
    }

    @Test
    fun carbsOlderThanTheWindowAreNoSignal() {
        val request = requestFor(liveState(), mealData = MealData(mealCOB = 5.0, lastCarbTime = tickTime - 120 * minute))

        assertNull(request.mealSignal)
        assertEquals(120, request.mealSignalAgeMin)
    }

    @Test
    fun aMealModeGivesItsKeywordAsTag() {
        val request = requestFor(liveState(declaredMealAgeMin = 10L, declaredMealKeyword = "lunch", declaredMealActive = true))

        assertEquals(MlMealSignal.MEAL_MODE, request.mealSignal)
        assertEquals("lunch", request.mealSignalTag)
        assertEquals(10, request.mealSignalAgeMin)
    }

    @Test
    fun theNewestSignalWins() {
        // Carbs 30 min ago, meal note 50 min ago: carbs.
        val request = requestFor(
            liveState(declaredMealAgeMin = 50L, declaredMealKeyword = "dinner"),
            mealData = MealData(mealCOB = 20.0, lastCarbTime = tickTime - 30 * minute),
        )

        assertEquals(MlMealSignal.CARBS, request.mealSignal)
        assertEquals(30, request.mealSignalAgeMin)
    }

    @Test
    fun aMealSignalNotReadIsUnknownNeverNoMeal() {
        val request = requestFor(liveState(mealFieldsRead = false), mealData = MealData(mealCOB = 20.0, lastCarbTime = tickTime - 30 * minute))

        assertNull(request.mealSignal)
        assertNull(request.mealSignalAgeMin)
    }

    @Test
    fun anUnknownMealPhaseIsAnUnknownSignalWhenAUamDetectionWasPossible() {
        // No meal phase computed, no carbs, no declared meal: a detection is unknown, never "no meal".
        val unknown = requestFor(liveState(uamKnown = false), MealData(mealCOB = 0.0))
        assertNull(unknown.mealSignal)
        assertNull(unknown.mealSignalAgeMin)

        // An older detection in memory is not sent either: a new one could be 0 minutes old.
        val memory = AimiMlUamMemory().apply { lastDetectedAtMs = tickTime - 30 * minute }
        val withMemory = requestFor(liveState(uamKnown = false), MealData(mealCOB = 0.0), memory)
        assertNull(withMemory.mealSignalAgeMin)
        assertEquals(tickTime - 30 * minute, memory.lastDetectedAtMs)

        // Carbs in the window rule out a detection: the carbs signal is known.
        val carbs = requestFor(liveState(uamKnown = false), MealData(mealCOB = 20.0, lastCarbTime = tickTime - 30 * minute))
        assertEquals(MlMealSignal.CARBS, carbs.mealSignal)
        assertEquals(30, carbs.mealSignalAgeMin)

        // A declared meal rules it out too.
        val meal = requestFor(liveState(uamKnown = false, declaredMealAgeMin = 10L, declaredMealKeyword = "lunch", declaredMealActive = true), MealData(mealCOB = 0.0))
        assertEquals(MlMealSignal.MEAL_MODE, meal.mealSignal)
        assertEquals(10, meal.mealSignalAgeMin)

        // With the meal phase known and no first wave: "no meal" (120).
        val known = requestFor(liveState(), MealData(mealCOB = 0.0))
        assertNull(known.mealSignal)
        assertEquals(MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN, known.mealSignalAgeMin)
    }

    @Test
    fun aFirstWaveWithoutMealOrCarbsIsAUamDetectionThatLasts120Minutes() {
        val memory = AimiMlUamMemory()

        val detected = requestFor(liveState(rawFirstWave = true), MealData(mealCOB = 0.0), memory)
        assertEquals(MlMealSignal.UAM_DETECTED, detected.mealSignal)
        assertEquals(0, detected.mealSignalAgeMin)
        assertEquals(tickTime, memory.lastDetectedAtMs)

        // A later tick with no first wave still sees the detection, until 120 minutes.
        val later = requestFor(liveState(), MealData(mealCOB = 0.0), memory, timestamp = tickTime + 20 * minute)
        assertEquals(MlMealSignal.UAM_DETECTED, later.mealSignal)
        assertEquals(20, later.mealSignalAgeMin)

        val tooLate = requestFor(liveState(), MealData(mealCOB = 0.0), memory, timestamp = tickTime + 120 * minute)
        assertNull(tooLate.mealSignal)
        assertEquals(120, tooLate.mealSignalAgeMin)
    }

    @Test
    fun aFirstWaveOfAnAnnouncedMealIsNotAUamDetection() {
        val memory = AimiMlUamMemory()

        requestFor(liveState(rawFirstWave = true, declaredMealActive = true), MealData(mealCOB = 0.0), memory)
        requestFor(liveState(rawFirstWave = true), MealData(mealCOB = 20.0, lastCarbTime = tickTime - 30 * minute), memory)

        assertEquals(0L, memory.lastDetectedAtMs)
        assertFalse(AimiMlTick.isUamDetection(rawFirstWave = false, declaredMealActive = false, carbsAgeMin = 120))
        assertTrue(AimiMlTick.isUamDetection(rawFirstWave = true, declaredMealActive = false, carbsAgeMin = 120))
    }

    @Test
    fun onTheSameAgeCarbsComeFirstThenTheMealMode() {
        val both = AimiMlTick.mealSignal(tickTime, carbsAgeMin = 10, declaredMealAgeMin = 10L, declaredMealKeyword = "meal", lastUamDetectedAtMs = tickTime - 10 * minute)
        assertEquals(MlMealSignal.CARBS, both.kind)

        val mealAndUam = AimiMlTick.mealSignal(tickTime, carbsAgeMin = 120, declaredMealAgeMin = 10L, declaredMealKeyword = "meal", lastUamDetectedAtMs = tickTime - 10 * minute)
        assertEquals(MlMealSignal.MEAL_MODE, mealAndUam.kind)
        assertEquals("meal", mealAndUam.tag)

        // A detection time after the tick (clock change) is ignored.
        val future = AimiMlTick.mealSignal(tickTime, carbsAgeMin = 120, declaredMealAgeMin = null, declaredMealKeyword = null, lastUamDetectedAtMs = tickTime + minute)
        assertNull(future.kind)
        assertEquals(120, future.ageMin)
    }

    // --- ticks that never reach calculateSMBFromModel ------------------------------------------------

    @Test
    fun aTickThatNeverReachesTheModelCallsOnceWithNoBaselineAndUnknownStepsAndMeal() {
        val adjuster = RecordingAdjuster(value(0.3))
        val tick = newTick(adjuster)

        tick.endOfTick(rt(), log) { AimiMlTickState() }
        tick.finish(rt(), log)

        val request = adjuster.requests.single()
        assertTrue(request.baselineSmbU.isNaN())
        assertEquals(MlHeadMode.VALUE, request.headMode)
        assertEquals(1.2, request.iobU)
        assertEquals(4.0, request.maxIobU)
        assertNull(request.targetBgMgdl)
        assertNull(request.sensUsedMgdlPerU)
        assertNull(request.predBg30Mgdl)
        assertNull(request.eventualBgMgdl)
        assertFalse(request.stepsAvailable)
        assertNull(request.mealSignalAgeMin)
    }

    @Test
    fun aFailedTickStillCallsOnceFromFinish() {
        val adjuster = RecordingAdjuster()

        newTick(adjuster).finish(rt(), log)

        assertEquals(1, adjuster.requests.size)
        assertTrue(adjuster.requests.single().baselineSmbU.isNaN())
        assertEquals(1, adjuster.finals.size)
    }

    // --- A12: a plugin that throws -------------------------------------------------------------------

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

    // --- The tick that stopped on a safety return before the publish ----------------------------------

    /** The PKPD series of the tick: 49 points from [start], one step of [step] every 5 min. Point 6 is start + 6 x step. */
    private fun series(start: Int, step: Int): List<Int> = List(49) { start + it * step }

    @Test
    fun aSafetyReturnBeforeThePublishUsesThePkpdSeriesOfTheTick() {
        // HardBrake on a fall: no snapshot, no authority. eventualBG 39 is the end of the series 135 -> 39.
        val falling = series(135, -2)

        assertEquals(123.0, AimiMlTick.predBg30(39.0, null, null, null, null, pkpdEventualSeries = falling))
        // The pipeline curve stored later is another curve: it is not read.
        assertEquals(123.0, AimiMlTick.predBg30(39.0, null, null, null, hybrid(200.0, 1.0), pkpdEventualSeries = falling))
    }

    @Test
    fun theSeriesIsUsedOnlyWhenEventualIsItsEnd() {
        // eventualBG 47 is not the end 39 of the series: eventualBG was set by something else.
        assertNull(AimiMlTick.predBg30(47.0, null, null, null, null, pkpdEventualSeries = series(135, -2)))
        assertNull(AimiMlTick.predBg30(null, null, null, null, null, pkpdEventualSeries = series(135, -2)))
        assertNull(AimiMlTick.predBg30(39.0, null, null, null, null, pkpdEventualSeries = emptyList()))
        // A fallback series shorter than 7 points.
        assertNull(AimiMlTick.predBg30(39.0, null, null, null, null, pkpdEventualSeries = listOf(60, 50, 39)))
    }

    @Test
    fun aClampLiftIsStillOnNoCurve() {
        // The clamp lifted eventualBG to 159: the PKPD series ends at 39, so it stays null.
        assertNull(AimiMlTick.predBg30(159.0, snapshot(159.0, clamp = true), 39.0, null, null, pkpdEventualSeries = series(135, -2)))
    }

    @Test
    fun theSnapshotRulesComeFirst() {
        // Scenario wins on the snapshot: the series is not read.
        val best = scenario(150, 4)
        assertEquals(174.0, AimiMlTick.predBg30(342.0, snapshot(342.0), 200.0, best, null, pkpdEventualSeries = series(300, 7)))
    }
}
