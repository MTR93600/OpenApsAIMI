package app.aaps.plugins.aps.openAPSAIMI.learning

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The reactivity factor of a tick is a pure function of [AimiReactivityInput] and the hour of the
 * tick. These tests pin that function: the day part that is chosen at each edge, a day part that
 * is missing, the night alert, the bounds, and the neutral input.
 */
class AimiReactivityInputTest {

    private val global = 0.9
    private val short = 1.2
    private val night = 0.6
    private val morning = 0.8
    private val midday = 1.1
    private val evening = 1.4

    private fun input(
        segmentFactors: Map<ReactivityDaypart, Double> = mapOf(
            ReactivityDaypart.NIGHT_0_6 to night,
            ReactivityDaypart.MORNING_6_11 to morning,
            ReactivityDaypart.MIDDAY_11_16 to midday,
            ReactivityDaypart.EVENING_16_24 to evening,
        ),
        nightHeartRateAlert: Boolean = false,
        shortTermFactor: Double = short,
    ): AimiReactivityInput = AimiReactivityInput.neutral().copy(
        globalFactor = global,
        shortTermFactor = shortTermFactor,
        segmentFactors = segmentFactors,
        nightHeartRateAlert = nightHeartRateAlert,
    )

    /** 40 % global, 30 % short term, 30 % segment, written out so the test does not lean on the code it checks. */
    private fun usual(segment: Double, shortTermFactor: Double = short): Double = global * 0.40 + shortTermFactor * 0.30 + segment * 0.30

    @Test
    fun eachHourTakesTheFactorOfItsDayPart() {
        val expected = mapOf(
            0 to night, 5 to night,
            6 to morning, 10 to morning,
            11 to midday, 15 to midday,
            16 to evening, 23 to evening,
        )

        for ((hour, segment) in expected) assertEquals(usual(segment).toRawBits(), input().combinedFactor(hour).toRawBits(), "hour $hour")
    }

    @Test
    fun anHourOutsideTheDayCountsAsTheNearestHour() {
        assertEquals(input().combinedFactor(0), input().combinedFactor(-1))
        assertEquals(input().combinedFactor(23), input().combinedFactor(24))
    }

    @Test
    fun aDayPartThatIsMissingCountsAsTheGlobalFactor() {
        val noMidday = input(segmentFactors = mapOf(ReactivityDaypart.NIGHT_0_6 to night))

        assertNull(noMidday.segmentFactors[ReactivityDaypart.MIDDAY_11_16])
        assertEquals(usual(global).toRawBits(), noMidday.combinedFactor(12).toRawBits())
        assertEquals(usual(night).toRawBits(), noMidday.combinedFactor(3).toRawBits())
    }

    @Test
    fun theNightAlertAddsTwentyPercentOfTheDistanceOfTheShortTermFactorFromNeutral() {
        val withAlert = input(nightHeartRateAlert = true)

        assertEquals(usual(morning) + 0.20 * (short - 1.0), withAlert.combinedFactor(8), 1e-12)
        assertEquals(
            ReactivityDaypart.combineFactors(global, short, morning, ReactivityDaypart.NIGHT_ALERT_EXTRA_SHORT_WEIGHT).toRawBits(),
            withAlert.combinedFactor(8).toRawBits(),
        )
    }

    @Test
    fun theNightAlertChangesNothingWhenTheShortTermFactorIsNeutral() {
        val calm = input(shortTermFactor = 1.0)
        val calmWithAlert = input(shortTermFactor = 1.0, nightHeartRateAlert = true)

        for (hour in 0..23) assertEquals(calm.combinedFactor(hour).toRawBits(), calmWithAlert.combinedFactor(hour).toRawBits(), "hour $hour")
    }

    @Test
    fun theFactorStaysInsideTheBounds() {
        val high = AimiReactivityInput.neutral().copy(globalFactor = 3.0, shortTermFactor = 3.0, segmentFactors = emptyMap(), nightHeartRateAlert = true)
        val low = AimiReactivityInput.neutral().copy(globalFactor = 0.1, shortTermFactor = 0.1, segmentFactors = emptyMap(), nightHeartRateAlert = true)

        assertEquals(ReactivityDaypart.FACTOR_MAX, high.combinedFactor(12))
        assertEquals(ReactivityDaypart.FACTOR_MIN, low.combinedFactor(12))
    }

    @Test
    fun theNeutralInputGivesExactlyOneAtEveryHour() {
        val neutral = AimiReactivityInput.neutral()

        for (hour in 0..23) {
            assertEquals(1.0.toRawBits(), neutral.combinedFactor(hour).toRawBits(), "hour $hour")
            assertEquals(1.0.toRawBits(), neutral.copy(nightHeartRateAlert = true).combinedFactor(hour).toRawBits(), "hour $hour with the alert")
        }
    }

    @Test
    fun theNeutralInputHasNoAnalysisAndEveryDayPart() {
        val neutral = AimiReactivityInput.neutral()

        assertNull(neutral.status.lastAnalysis)
        assertNull(neutral.status.updatedAt)
        assertEquals(ReactivityDaypart.entries.toSet(), neutral.segmentFactors.keys)
        assertEquals(ReactivityDaypart.entries, neutral.status.segmentFactors.map { it.daypart })
        assertEquals(false, neutral.nightHeartRateAlert)
    }

    @Test
    fun theSharedFunctionGivesTheSameAsTheInput() {
        val value = input(nightHeartRateAlert = true)

        for (hour in 0..23) {
            assertEquals(
                ReactivityDaypart.combinedFactorAt(hour, value.globalFactor, value.shortTermFactor, value.segmentFactors, value.nightHeartRateAlert).toRawBits(),
                value.combinedFactor(hour).toRawBits(),
                "hour $hour",
            )
        }
    }
}
