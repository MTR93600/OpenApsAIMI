package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.aps.openAPSAIMI.AimiGlucoseInput
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorInput
import app.aaps.plugins.aps.openAPSAIMI.AimiTherapyNote
import app.aaps.plugins.aps.openAPSAIMI.AimiTherapyNotes
import app.aaps.plugins.aps.openAPSAIMI.AimiTickTime
import app.aaps.plugins.aps.openAPSAIMI.learning.AimiReactivityInput
import app.aaps.plugins.aps.openAPSAIMI.learning.ReactivityDaypart
import app.aaps.plugins.aps.openAPSAIMI.learning.UnifiedReactivityLearner
import app.aaps.plugins.aps.openAPSAIMI.AimiClockSource
import app.aaps.plugins.aps.openAPSAIMI.physio.AimiPhysioInput
import app.aaps.plugins.aps.openAPSAIMI.physio.HealthContextSnapshot
import app.aaps.plugins.aps.openAPSAIMI.physio.HrvMetric
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioContextMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioDecisionTraceMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioFeaturesMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioStateMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.thermal.ThermalBeliefDigest
import app.aaps.plugins.aps.openAPSAIMI.physio.thermal.ThermalHypothesis
import app.aaps.plugins.aps.openAPSAIMI.physio.thermal.ThermalSourceTier
import app.aaps.plugins.aps.openAPSAIMI.pkpd.zeroedAimiProfile
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The full arguments of a tick must hold every field the version 1 capture loses, and must come
 * back from JSON text bit for bit.
 */
class AimiReplayArgumentsTest {

    private val sum = 0.1 + 0.2
    private val negativeZero = -0.0

    private fun arguments(): AimiReplayArguments = AimiReplayArguments.copyOf(
        glucoseStatusAimi = GlucoseStatusAIMI(
            glucose = 142.0,
            noise = 1.0,
            delta = sum,
            shortAvgDelta = negativeZero,
            longAvgDelta = Double.NaN,
            date = 1_700_000_000_000L,
            duraISFminutes = 35.0,
            duraISFaverage = 139.5,
            parabolaMinutes = 25.0,
            deltaPl = 1.5,
            deltaPn = 2.5,
            bgAcceleration = 0.25,
            a0 = 140.0,
            a1 = 1.0,
            a2 = 0.125,
            corrSqu = 0.98,
            combinedDelta = 1.75,
            isNightGrowthCandidate = true,
            sourceSensor = SourceSensor.DEXCOM_G6_NATIVE,
        ),
        currentTemp = CurrentTemp(duration = 20, rate = sum, minutesrunning = 10),
        iobArray = arrayOf(
            IobTotal(time = 1_000L, iob = sum, activity = negativeZero, iobWithZeroTemp = IobTotal(time = 1_000L, iob = 0.25)),
            IobTotal(time = 2_000L, iob = Double.NaN),
        ),
        pkpdIobDataArray = arrayOf(IobTotal(time = 1_000L, iob = 0.75)),
        profile = zeroedAimiProfile().also {
            it.current_basal = sum
            it.sens = negativeZero
            it.variable_sens = Double.NaN
        },
        autosensResult = AutosensResult(
            ratio = 1.1,
            carbsAbsorbed = 12.5,
            sensResult = "sensitive",
            pastSensitivity = "+-",
            ratioLimit = "limit",
            ratioFromTdd = sum,
            ratioFromCarbs = 0.9,
        ),
        mealData = MealData(
            carbs = 45.0,
            mealCOB = sum,
            slopeFromMaxDeviation = negativeZero,
            slopeFromMinDeviation = 999.0,
            lastBolusTime = 5_000L,
            lastCarbTime = 6_000L,
            usedMinCarbsImpact = 8.0,
        ),
        microBolusAllowed = true,
        tickTime = AimiTickTime.of(1_700_000_000_500L, TimeZone.of("Europe/Paris")),
        flatBGsDetected = true,
        dynIsfMode = true,
        effectiveDiaHours = sum,
        effectivePeakMinutes = null,
        therapyNotes = therapyNotes,
        reactivity = reactivity,
        physio = physio,
        glucose = glucose,
        mealAdvisor = AimiMealAdvisorInput.none(),
        uamConfidence = 0.3 + sum,
        profileStaticIsfMgdl = 45.0 + sum,
    )

    @Test
    fun theProfileIsfTheShellNotedComesBackBitForBit() {
        val back = throughText(arguments())

        assertEquals((45.0 + sum).toRawBits(), assertNotNull(back.profileStaticIsfMgdl).toRawBits())
        assertNull(throughText(arguments().copy(profileStaticIsfMgdl = null)).profileStaticIsfMgdl)
    }

    @Test
    fun theUamConfidenceComesBackBitForBitAndAFileFromBeforeItStillDecodes() {
        val text = aimiReplayJson.encodeToString(AimiReplayArguments.serializer(), arguments())
        val element = aimiReplayJson.parseToJsonElement(text).jsonObject
        val oldText = JsonObject(element.filterKeys { it != "uamConfidence" }).toString()

        assertEquals((0.3 + sum).toRawBits(), assertNotNull(throughText(arguments()).uamConfidence).toRawBits())
        assertTrue("uamConfidence" in element)
        assertNull(aimiReplayJson.decodeFromString(AimiReplayArguments.serializer(), oldText).uamConfidence)
    }

    /** `uamModelPresent` is no argument of the tick any more: it is written as null, and an older file that holds a value still decodes. */
    @Test
    fun aFileWithTheOldUamModelPresentValueStillDecodes() {
        val element = aimiReplayJson.parseToJsonElement(aimiReplayJson.encodeToString(AimiReplayArguments.serializer(), arguments())).jsonObject
        assertEquals(JsonNull, element["uamModelPresent"])

        for (old in listOf(true, false)) {
            val oldText = JsonObject(element + ("uamModelPresent" to JsonPrimitive(old))).toString()
            assertEquals(old, aimiReplayJson.decodeFromString(AimiReplayArguments.serializer(), oldText).uamModelPresent)
        }
        val olderText = JsonObject(element.filterKeys { it != "uamModelPresent" }).toString()
        assertNull(aimiReplayJson.decodeFromString(AimiReplayArguments.serializer(), olderText).uamModelPresent)
    }

    @Test
    fun aFileFromBeforeTheProfileIsfStillDecodes() {
        val text = aimiReplayJson.encodeToString(AimiReplayArguments.serializer(), arguments())
        val element = aimiReplayJson.parseToJsonElement(text).jsonObject
        val oldText = JsonObject(element.filterKeys { it != "profileStaticIsfMgdl" }).toString()

        assertTrue("profileStaticIsfMgdl" in element)
        assertNull(aimiReplayJson.decodeFromString(AimiReplayArguments.serializer(), oldText).profileStaticIsfMgdl)
    }

    /** A glucose input with a smoothed row, a calibrated row, a filled gap and a plain row. */
    private val glucose: AimiGlucoseInput
        get() = AimiGlucoseInput.of(
            listOf(
                InMemoryGlucoseValue(timestamp = 1_700_000_000_000L, value = 142.0, trendArrow = TrendArrow.FORTY_FIVE_UP, smoothed = 140.0 + sum, sourceSensor = SourceSensor.DEXCOM_G6_NATIVE),
                InMemoryGlucoseValue(timestamp = 1_699_999_700_000L, value = 138.0, calibrated = 136.5, sourceSensor = SourceSensor.DEXCOM_G6_NATIVE),
                InMemoryGlucoseValue(timestamp = 1_699_999_400_000L, value = 135.0, filledGap = true),
                InMemoryGlucoseValue(timestamp = 1_699_999_100_000L, value = 39.0),
            )
        )

    /** A physiology input with no round number in it, with a context that has features, and with a trace. */
    private val physio: AimiPhysioInput
        get() = AimiPhysioInput(
            snapshot = HealthContextSnapshot(
                stepsLast5m = 210,
                stepsLast15m = 640,
                stepsLast60m = 1_900,
                activityState = "ACTIVE",
                hrNow = 104,
                hrAvg15m = 99,
                hrMeasuredAtMs = 1_700_000_000_100L,
                hrvRmssd = sum * 100.0,
                hrvMetric = HrvMetric.SDNN,
                hrvDepression = 1.0 / 3.0,
                hrvBaselineMean = 41.5 + sum,
                hrvBaselineSd = negativeZero,
                hrvBaselineSamples = 9,
                rhrResting = 57,
                sleepDebtMinutes = 95,
                sleepEfficiency = 0.87,
                hcSleepSessionActive = true,
                asleepLiveConfidence = sum,
                asleepLiveSource = "WEARABLE",
                bpSys = 121,
                bpDia = 78,
                thermalBelief = ThermalBeliefDigest(
                    hypothesis = ThermalHypothesis.INFLAMMATORY_DRIFT,
                    deltaVsBaselineC = sum,
                    inflammationIndex = 1.0 / 3.0,
                    confidence = 0.6,
                    narrative = "warm \"night\"",
                    wCycleHint = "luteal",
                    basalBodyTempC = 36.6 + sum,
                    sampleCount = 14,
                    dataOrigin = "ring",
                    sourceTier = ThermalSourceTier.INFERRED,
                ),
                timestamp = 1_700_000_000_400L,
                confidence = 0.7 + sum / 3.0,
                source = "Merged(Unified+HC)",
                isValid = true,
            ),
            context = PhysioContextMTR(
                state = PhysioStateMTR.STRESS_DETECTED,
                confidence = 2.0 / 3.0,
                poorSleepDetected = true,
                hrvDepressed = true,
                rhrElevated = false,
                activityReduced = true,
                sleepDeviationZ = -sum,
                hrvDeviationZ = negativeZero,
                rhrDeviationZ = 1.0 / 7.0,
                recommendReduceBasal = true,
                recommendReduceSMB = false,
                recommendIncreaseISF = true,
                timestamp = 1_699_990_000_000L,
                validUntil = 1_700_062_000_000L,
                narrative = "short night, \"tired\"",
                features = PhysioFeaturesMTR(
                    sleepDurationHours = 5.0 + sum,
                    sleepEfficiency = 0.81,
                    sleepFragmentation = 1.0 / 3.0,
                    sleepQualityScore = 0.4 + sum,
                    deepSleepPercent = 0.12,
                    hrvMeanRMSSD = 38.0 + sum,
                    hrvTrend = -sum,
                    hrvVariability = 0.21,
                    rhrMorning = 55,
                    rhrDeviation = 1.0 / 3.0,
                    stepsDailyAverage = 7_400,
                    stepsTrend = negativeZero,
                    timestamp = 1_699_990_000_000L,
                    dataQuality = 0.9 - sum,
                    hasValidData = true,
                ),
            ),
            stepsToday = 6_310,
            heartRateNow = 103,
            awakeRestingHeartRateBpm = 64,
            recentHypoNote = true,
            detailLog = "🏥 Physio Status (0m ago) | Conf: 80%\n🏃 Activity: 210 steps/5m",
            trace = PhysioDecisionTraceMTR(
                timestamp = 1_700_000_000_300L,
                physioState = "STRESS_DETECTED",
                physioConfidence = 2.0 / 3.0,
                physioDataQuality = 0.9 - sum,
                sleepQualityScore = 0.4 + sum,
                isfFactor = 1.0 / 0.9,
                basalFactor = 0.9,
                smbFactor = 0.9,
                reactivityFactor = 0.9,
                inflammationLatentIndex = 1.0 / 3.0,
                inflammationConfidence = 0.7 + sum / 3.0,
                inflammationTimescale = "CHRONIC",
                inflammationDrivers = listOf("sleep_burden", "autonomic_stress"),
                shadowOrchestratorEnabled = true,
                shadowBudgetedIsfFactor = 1.0 + sum / 3.0,
                shadowBudgetedBasalFactor = 0.9 - sum / 7.0,
                shadowBudgetedSmbFactor = 0.9,
                shadowOverlapPenalty = 0.97,
                shadowContributions = mapOf("semantic_reactivity" to 0.9, "cgate_isf" to 1.0 / 3.0 + 0.7),
                shadowNotes = listOf("overlap_penalty_applied"),
                vetoReason = null,
                finalLoopDecisionType = "smb",
                smbActionType = "smb",
                basalActionType = "tbr_up",
                decisionConflictFlags = listOf("dual_delivery", "dual_delivery_tbr_up"),
                source = "Semantic+Tactical+CGate",
            ),
        )

    @Test
    fun thePhysioInputComesBackBitForBit() {
        val back = assertNotNull(throughText(arguments()).physio).toModel()

        assertEquals(physio, back)
        assertEquals(physio.snapshot.hrvRmssd.toRawBits(), back.snapshot.hrvRmssd.toRawBits())
        assertEquals(negativeZero.toRawBits(), back.snapshot.hrvBaselineSd.toRawBits())
        assertEquals(physio.snapshot.thermalBelief.deltaVsBaselineC.toRawBits(), back.snapshot.thermalBelief.deltaVsBaselineC.toRawBits())
        assertEquals(physio.context.sleepDeviationZ.toRawBits(), back.context.sleepDeviationZ.toRawBits())
        assertEquals(negativeZero.toRawBits(), back.context.hrvDeviationZ.toRawBits())
        assertEquals(negativeZero.toRawBits(), assertNotNull(back.context.features).stepsTrend.toRawBits())
        assertEquals(assertNotNull(physio.trace).isfFactor.toRawBits(), assertNotNull(back.trace).isfFactor.toRawBits())
        assertEquals(listOf("semantic_reactivity", "cgate_isf"), assertNotNull(back.trace).shadowContributions.keys.toList())
    }

    @Test
    fun aPhysioInputWithNothingOptionalComesBack() {
        val bare = physio.copy(context = physio.context.copy(features = null), awakeRestingHeartRateBpm = null, trace = null)
        val back = assertNotNull(throughText(arguments().copy(physio = bare.toReplayDto())).physio).toModel()

        assertEquals(bare, back)
        assertNull(back.context.features)
        assertNull(back.awakeRestingHeartRateBpm)
        assertNull(back.trace)
    }

    @Test
    fun theInputWithNoHealthDataComesBackAndReadsNoClock() {
        // The first use of these classes in a process reads the clock once, for their constants.
        // That is no part of the path under test, so it is done before the count starts.
        HealthContextSnapshot.EMPTY
        PhysioContextMTR.NEUTRAL
        var clockReads = 0
        AimiClockSource.overrideSource = {
            clockReads++
            1_700_000_000_000L
        }
        try {
            val noData = AimiPhysioInput.noData()
            val back = aimiReplayJson.decodeFromString(AimiPhysioInputDto.serializer(), aimiReplayJson.encodeToString(AimiPhysioInputDto.serializer(), noData.toReplayDto())).toModel()

            assertEquals(noData, back)
            assertEquals(0L, back.snapshot.timestamp)
            assertEquals(0L, back.context.timestamp)
            assertFalse(back.snapshot.isValid)
            assertEquals(0, clockReads)
        } finally {
            AimiClockSource.overrideSource = null
        }
    }

    @Test
    fun aFailedPhysioInputComesBackAsAFailedInput() {
        val failed = AimiPhysioInput.failed("physiology input: IllegalStateException: store down")
        val back = assertNotNull(throughText(arguments().copy(physio = failed.toReplayDto())).physio).toModel()

        assertEquals(failed, back)
        assertEquals("physiology input: IllegalStateException: store down", back.failure)
        assertNull(assertNotNull(throughText(arguments()).physio).toModel().failure)
    }

    @Test
    fun aFailedReactivityInputComesBackAsAFailedInput() {
        val failed = AimiReactivityInput.failed("reactivity input: NullPointerException: ")
        val back = assertNotNull(throughText(arguments().copy(reactivity = failed)).reactivity)

        assertEquals(failed, back)
        assertEquals("reactivity input: NullPointerException: ", back.failure)
        assertNull(assertNotNull(throughText(arguments()).reactivity).failure)
    }

    @Test
    fun aReactivityInputFromBeforeTheFailureFieldStillDecodes() {
        val text = aimiReplayJson.encodeToString(AimiReplayArguments.serializer(), arguments())
        val element = aimiReplayJson.parseToJsonElement(text).jsonObject
        val oldReactivity = JsonObject(element.getValue("reactivity").jsonObject.filterKeys { it != "failure" })
        val oldText = JsonObject(element + ("reactivity" to oldReactivity)).toString()

        assertTrue("failure" in element.getValue("reactivity").jsonObject)
        assertNull(assertNotNull(aimiReplayJson.decodeFromString(AimiReplayArguments.serializer(), oldText).reactivity).failure)
    }

    @Test
    fun aFileFromBeforeThePhysioInputStillDecodes() {
        val text = aimiReplayJson.encodeToString(AimiReplayArguments.serializer(), arguments())
        val element = aimiReplayJson.parseToJsonElement(text).jsonObject
        val oldText = JsonObject(element.filterKeys { it != "physio" }).toString()

        assertTrue("physio" in element)
        assertNull(aimiReplayJson.decodeFromString(AimiReplayArguments.serializer(), oldText).physio)
    }

    @Test
    fun theGlucoseInputComesBackRowForRow() {
        val back = assertNotNull(throughText(arguments()).glucose).toModel()

        assertEquals(glucose, back)
        assertNull(back.failure)
        assertEquals(listOf(140.0 + sum, 136.5, 135.0, 39.0), back.rows.map { it.recalculated })
    }

    @Test
    fun theRowsOfTheGlucoseInputAreCopies() {
        val table = listOf(InMemoryGlucoseValue(timestamp = 1_000L, value = 120.0))
        val input = AimiGlucoseInput.of(table)

        table[0].smoothed = 99.0

        assertEquals(120.0, input.rows.single().recalculated)
    }

    @Test
    fun noTableAndAnEmptyTableAreAnInputWithNoRowsAndNoFailure() {
        assertEquals(AimiGlucoseInput(rows = emptyList()), AimiGlucoseInput.of(null))
        assertEquals(AimiGlucoseInput(rows = emptyList()), AimiGlucoseInput.of(emptyList()))
        assertNull(AimiGlucoseInput.of(null).failure)
    }

    @Test
    fun aFailedGlucoseInputComesBackAsAFailedInput() {
        val failed = AimiGlucoseInput.failed("glucose input: IllegalStateException: store down")
        val back = assertNotNull(throughText(arguments().copy(glucose = failed.toReplayDto())).glucose).toModel()

        assertEquals(failed, back)
        assertEquals("glucose input: IllegalStateException: store down", back.failure)
    }

    @Test
    fun aFileFromBeforeTheGlucoseInputStillDecodes() {
        val text = aimiReplayJson.encodeToString(AimiReplayArguments.serializer(), arguments())
        val element = aimiReplayJson.parseToJsonElement(text).jsonObject
        val oldText = JsonObject(element.filterKeys { it != "glucose" }).toString()

        assertTrue("glucose" in element)
        assertNull(aimiReplayJson.decodeFromString(AimiReplayArguments.serializer(), oldText).glucose)
    }

    /** A learner state with no round number in it, with an analysis, and with one day part missing. */
    private val reactivity: AimiReactivityInput
        get() {
            val analysis = UnifiedReactivityLearner.AnalysisSnapshot(
                timestamp = 1_699_999_800_000L,
                tir70_180 = 100.0 / 3.0,
                cv_percent = sum * 100.0,
                hypo_count = 2,
                globalFactor = 0.9 + sum,
                shortTermFactor = 1.0 / 3.0 + 0.5,
                segmentFactor = 0.7 + sum / 7.0,
                segmentDaypart = ReactivityDaypart.EVENING_16_24,
                previousFactor = 1.1,
                adjustmentReason = "Hypo burden 2.1% (2 ep, new) → factor ×0.88, \"quoted\"",
                floorLocked = true,
                floorLockReason = "Recent hypo burden",
                floorReleased = false,
                totalReadings = 287,
            )
            return AimiReactivityInput(
                globalFactor = 0.9 + sum,
                shortTermFactor = 1.0 / 3.0 + 0.5,
                segmentFactors = mapOf(
                    ReactivityDaypart.NIGHT_0_6 to 0.7 + sum / 7.0,
                    ReactivityDaypart.MORNING_6_11 to 1.5,
                    ReactivityDaypart.EVENING_16_24 to 0.5,
                ),
                nightHeartRateAlert = true,
                status = AimiReactivityInput.neutral().status.copy(
                    globalFactor = 0.9 + sum,
                    lastAnalysis = analysis,
                    last24hSampleCount = 287,
                    lastAnalysisTime = 1_699_999_800_000L,
                    updatedAt = 1_699_999_800_000L,
                ),
            )
        }

    @Test
    fun theReactivityInputComesBackBitForBit() {
        val back = assertNotNull(throughText(arguments()).reactivity)

        assertEquals(reactivity, back)
        assertEquals(reactivity.globalFactor.toRawBits(), back.globalFactor.toRawBits())
        assertEquals(reactivity.shortTermFactor.toRawBits(), back.shortTermFactor.toRawBits())
        assertEquals(reactivity.segmentFactors.getValue(ReactivityDaypart.NIGHT_0_6).toRawBits(), back.segmentFactors.getValue(ReactivityDaypart.NIGHT_0_6).toRawBits())
        assertNull(back.segmentFactors[ReactivityDaypart.MIDDAY_11_16])
        for (hour in 0..23) assertEquals(reactivity.combinedFactor(hour).toRawBits(), back.combinedFactor(hour).toRawBits(), "hour $hour")
    }

    @Test
    fun aFileFromBeforeTheReactivityInputStillDecodes() {
        val text = aimiReplayJson.encodeToString(AimiReplayArguments.serializer(), arguments())
        val element = aimiReplayJson.parseToJsonElement(text).jsonObject
        val oldText = JsonObject(element.filterKeys { it != "reactivity" }).toString()

        assertTrue("reactivity" in element)
        assertNull(aimiReplayJson.decodeFromString(AimiReplayArguments.serializer(), oldText).reactivity)
    }

    private val therapyNotes = AimiTherapyNotes(
        events = listOf(
            AimiTherapyNote(timestamp = 1_699_999_000_000L, duration = 3_600_000L, type = TE.Type.NOTE, note = "lunch"),
            AimiTherapyNote(timestamp = 1_699_999_500_000L, duration = 0L, type = TE.Type.FINGER_STICK_BG_VALUE, note = null),
        ),
        readAtMs = 1_700_000_000_500L,
        readFailed = false,
    )

    @Test
    fun theTherapyNotesComeBack() {
        val back = throughText(arguments())

        assertEquals(therapyNotes, assertNotNull(back.therapyNotes).toModel())
    }

    @Test
    fun aFileFromBeforeTheTherapyNotesStillDecodes() {
        val text = aimiReplayJson.encodeToString(AimiReplayArguments.serializer(), arguments())
        val element = aimiReplayJson.parseToJsonElement(text).jsonObject
        val oldText = JsonObject(element.filterKeys { it != "therapyNotes" }).toString()

        assertTrue("therapyNotes" in element)
        assertNull(aimiReplayJson.decodeFromString(AimiReplayArguments.serializer(), oldText).therapyNotes)
    }

    private fun throughText(arguments: AimiReplayArguments): AimiReplayArguments =
        aimiReplayJson.decodeFromString(AimiReplayArguments.serializer(), aimiReplayJson.encodeToString(AimiReplayArguments.serializer(), arguments))

    @Test
    fun theFieldsVersionOneLosesComeBack() {
        val back = throughText(arguments())

        assertEquals(35.0, back.glucoseStatus.duraISFminutes)
        assertEquals(0.98, back.glucoseStatus.corrSqu)
        assertEquals(1_700_000_000_000L, back.glucoseStatus.date)
        assertTrue(back.glucoseStatus.isNightGrowthCandidate)
        assertEquals(SourceSensor.DEXCOM_G6_NATIVE, back.glucoseStatus.sourceSensor)
        assertEquals(10, back.currentTemp.minutesrunning)
        assertEquals(AutosensResult(1.1, 12.5, "sensitive", "+-", "limit", sum, 0.9), back.autosens)
        assertEquals(45.0, back.mealData.carbs)
        assertEquals(8.0, back.mealData.usedMinCarbsImpact)
        assertTrue(back.microBolusAllowed)
        assertEquals(1_700_000_000_500L, back.currentTime)
        assertEquals("Europe/Paris", back.tickZoneId)
        assertTrue(back.flatBGsDetected)
        assertTrue(back.dynIsfMode)
        assertNull(back.effectivePeakMinutes)
        assertEquals(listOf(IobTotal(time = 1_000L, iob = 0.75)), back.pkpdIobArray)
    }

    @Test
    fun doublesKeepTheirBitsWithNanAndNegativeZero() {
        val back = throughText(arguments())

        assertEquals(sum.toRawBits(), back.glucoseStatus.delta.toRawBits())
        assertEquals(negativeZero.toRawBits(), back.glucoseStatus.shortAvgDelta.toRawBits())
        assertEquals(Double.NaN.toRawBits(), back.glucoseStatus.longAvgDelta.toRawBits())
        assertEquals(sum.toRawBits(), back.currentTemp.rate.toRawBits())
        assertEquals(sum.toRawBits(), back.iobArray[0].iob.toRawBits())
        assertEquals(negativeZero.toRawBits(), back.iobArray[0].activity.toRawBits())
        assertEquals(0.25, back.iobArray[0].iobWithZeroTemp?.iob)
        assertEquals(Double.NaN.toRawBits(), back.iobArray[1].iob.toRawBits())
        assertEquals(sum.toRawBits(), back.profile.current_basal.toRawBits())
        assertEquals(negativeZero.toRawBits(), back.profile.sens.toRawBits())
        assertEquals(Double.NaN.toRawBits(), back.profile.variable_sens.toRawBits())
        assertEquals(sum.toRawBits(), back.mealData.mealCOB.toRawBits())
        assertEquals(negativeZero.toRawBits(), back.mealData.slopeFromMaxDeviation.toRawBits())
        assertEquals(sum.toRawBits(), assertNotNull(back.effectiveDiaHours).toRawBits())
    }

    @Test
    fun theSecondTripGivesTheSameText() {
        val text = aimiReplayJson.encodeToString(AimiReplayArguments.serializer(), arguments())
        val again = aimiReplayJson.encodeToString(AimiReplayArguments.serializer(), aimiReplayJson.decodeFromString(AimiReplayArguments.serializer(), text))

        assertEquals(text, again)
    }

    @Test
    fun noArrayOfIobIsKeptAsNull() {
        val source = arguments()
        val back = throughText(source.copy(pkpdIobArray = null))

        assertNull(back.pkpdIobArray)
    }
}
