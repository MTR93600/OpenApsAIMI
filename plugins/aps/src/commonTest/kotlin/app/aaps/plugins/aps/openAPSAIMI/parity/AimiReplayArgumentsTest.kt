package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.plugins.aps.openAPSAIMI.AimiTherapyNote
import app.aaps.plugins.aps.openAPSAIMI.AimiTherapyNotes
import app.aaps.plugins.aps.openAPSAIMI.learning.AimiReactivityInput
import app.aaps.plugins.aps.openAPSAIMI.learning.ReactivityDaypart
import app.aaps.plugins.aps.openAPSAIMI.learning.UnifiedReactivityLearner
import app.aaps.plugins.aps.openAPSAIMI.pkpd.zeroedAimiProfile
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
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
        currentTime = 1_700_000_000_500L,
        flatBGsDetected = true,
        dynIsfMode = true,
        effectiveDiaHours = sum,
        effectivePeakMinutes = null,
        therapyNotes = therapyNotes,
        reactivity = reactivity,
    )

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
