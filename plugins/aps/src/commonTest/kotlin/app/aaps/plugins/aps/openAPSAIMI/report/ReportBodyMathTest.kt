package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.HR
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.TE
import app.aaps.plugins.aps.openAPSAIMI.physio.SleepNights
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant

/** Synthetic data only. Expected values are worked out by hand. */
class ReportBodyMathTest {

    private val paris = TimeZone.of("Europe/Paris")
    private val day = LocalDate(2026, 6, 10)
    private val midnight = DayAggregator.dayBounds(day, paris).startMs
    private val slots = ReportBodyMath.hourSlots(day, paris)

    private fun at(hour: Int, minute: Int = 0): Long = midnight + hour * HOUR + minute * MIN

    private fun stepsRow(timeMs: Long, steps5: Int, device: String = "phone", valid: Boolean = true) = SC(
        duration = 5 * MIN, timestamp = timeMs, steps5min = steps5, steps10min = steps5, steps15min = steps5,
        steps30min = steps5, steps60min = steps5, steps180min = steps5, device = device, isValid = valid
    )

    private fun heartRow(timeMs: Long, bpm: Double) = HR(duration = 5 * MIN, timestamp = timeMs, beatsPerMinute = bpm, device = "watch")

    private fun contextNote(startMs: Long, durationMs: Long, json: String, id: String = "1", valid: Boolean = true) = TE(
        timestamp = startMs, duration = durationMs, type = TE.Type.NOTE, note = "AIMI_CONTEXT:$id:$json",
        glucoseUnit = GlucoseUnit.MGDL, isValid = valid
    )

    // HOURS

    @Test
    fun hourSlots_followTheClockChanges() {
        assertEquals(24, slots.size)
        assertEquals((0..23).toList(), slots.map { it.localHour })
        assertEquals(23, ReportBodyMath.hourSlots(LocalDate(2026, 3, 29), paris).size)
        val longDay = ReportBodyMath.hourSlots(LocalDate(2026, 10, 25), paris)
        assertEquals(25, longDay.size)
        assertEquals(listOf(0, 1, 2, 2, 3), longDay.take(5).map { it.localHour })
    }

    @Test
    fun unknownDay_hasEveryHourAndNoValue() {
        val unknown = ReportBodyDay.unknown(day, paris)
        assertEquals(24, unknown.hours.size)
        assertTrue(unknown.hours.all { it.hasNoData })
        assertNull(unknown.night)
        assertEquals(ReportDailyVitals.UNKNOWN, unknown.vitals)
        assertNull(unknown.contexts)
    }

    // STEPS FROM THE DATABASE

    @Test
    fun steps_addTheFiveMinuteRowsOfTheHour() {
        val steps = ReportBodyMath.stepsFromCountRows(slots, listOf(stepsRow(at(8, 5), 100), stepsRow(at(8, 10), 50)))
        assertEquals(150, steps[8])
    }

    @Test
    fun steps_hourWithoutRowIsUnknownNotZero() {
        val steps = ReportBodyMath.stepsFromCountRows(slots, listOf(stepsRow(at(8, 5), 100)))
        assertNull(steps[7])
        assertNull(steps[9])
    }

    @Test
    fun steps_twoDevicesForTheSameWalkAreNotAdded() {
        val rows = listOf(
            stepsRow(at(8, 5), 100, "phone"), stepsRow(at(8, 10), 50, "phone"),
            stepsRow(at(8, 5), 120, "watch"), stepsRow(at(8, 10), 60, "watch")
        )
        assertEquals(180, ReportBodyMath.stepsFromCountRows(slots, rows)[8])
    }

    @Test
    fun steps_twoRowsInOneSlotCountOnce() {
        // 08:05 and 08:06 hold almost the same five minutes; only the newer one is kept.
        val rows = listOf(stepsRow(at(8, 5), 100), stepsRow(at(8, 6), 40), stepsRow(at(8, 10), 50))
        assertEquals(90, ReportBodyMath.stepsFromCountRows(slots, rows)[8])
    }

    @Test
    fun steps_rowBelongsToTheHourItMostlyCovers() {
        // A row at 09:01 holds 08:56 to 09:01: it belongs to 8 o'clock.
        val steps = ReportBodyMath.stepsFromCountRows(slots, listOf(stepsRow(at(9, 1), 70)))
        assertEquals(70, steps[8])
        assertNull(steps[9])
    }

    @Test
    fun steps_invalidRowIsIgnored() {
        assertNull(ReportBodyMath.stepsFromCountRows(slots, listOf(stepsRow(at(8, 5), 100, valid = false)))[8])
    }

    // HEART RATE FROM THE DATABASE

    @Test
    fun heartRate_isTheMeanOfTheHour() {
        val heart = ReportBodyMath.heartRateFromRows(slots, listOf(heartRow(at(10, 10), 60.0), heartRow(at(10, 20), 80.0), heartRow(at(10, 30), 0.0)))
        assertEquals(70.0, heart[10])
        assertNull(heart[11])
    }

    // POINTS FROM A HEALTH STORE

    @Test
    fun points_sumAndMeanPerHour() {
        val points = listOf(ReportPoint(at(3), 0.0), ReportPoint(at(4), 250.0), ReportPoint(at(4, 30), 10.0))
        val sums = ReportBodyMath.sumPerHour(slots, points)
        assertEquals(0, sums[3])
        assertEquals(260, sums[4])
        assertNull(sums[5])
        val means = ReportBodyMath.meanPerHour(slots, points)
        assertNull(means[3])
        assertEquals(130.0, means[4])
    }

    @Test
    fun hoursOf_keepsTheFlagForAnEmptyHour() {
        val hours = ReportBodyMath.hoursOf(slots, slots.map { null }, slots.mapIndexed { index, _ -> if (index == 2) 55.0 else null })
        assertTrue(hours[1].hasNoData)
        assertEquals(55.0, hours[2].meanHeartRate)
        assertTrue(!hours[2].hasNoData)
    }

    // NIGHT

    @Test
    fun night_countsTheSleepButNotTheWaking() {
        val spans = listOf(SleepNights.Span(at(-1), at(3)), SleepNights.Span(at(3, 30), at(7)))
        val night = assertNotNull(ReportBodyMath.nightFrom(spans, day, paris))
        assertEquals(at(-1), night.startMs)
        assertEquals(at(7), night.endMs)
        assertEquals(450, night.minutesAsleep)
    }

    @Test
    fun night_twoAppsForTheSameSleepCountOnce() {
        val spans = listOf(SleepNights.Span(at(0), at(6)), SleepNights.Span(at(1), at(2)))
        assertEquals(360, ReportBodyMath.nightFrom(spans, day, paris)?.minutesAsleep)
    }

    @Test
    fun night_afternoonNapAndPreviousNightAreNotThisNight() {
        val spans = listOf(
            SleepNights.Span(at(-23), at(-17)), // the night before, ended the morning before
            SleepNights.Span(at(15), at(16))    // a nap after 14:00
        )
        assertNull(ReportBodyMath.nightFrom(spans, day, paris))
    }

    @Test
    fun night_eveningNapBeforeMidnightIsNotTheNight() {
        val spans = listOf(SleepNights.Span(at(-5), at(-4, -30)), SleepNights.Span(at(0), at(6)))
        val night = assertNotNull(ReportBodyMath.nightFrom(spans, day, paris))
        assertEquals(at(0), night.startMs)
        assertEquals(360, night.minutesAsleep)
    }

    @Test
    fun night_onTheClockChangeDaysCountsRealMinutesAndBelongsToTheMorning() {
        fun local(date: LocalDate, hour: Int, zone: TimeZone = paris): Long = date.atTime(hour, 0).toInstant(zone).toEpochMilliseconds()
        // 23:00 to 07:00 on the clock is 7 real hours when the clock goes forward, and 9 when it goes back.
        val spring = LocalDate(2026, 3, 29)
        val springSpans = listOf(SleepNights.Span(local(LocalDate(2026, 3, 28), 23), local(spring, 7)))
        assertEquals(420, ReportBodyMath.nightFrom(springSpans, spring, paris)?.minutesAsleep)
        assertNull(ReportBodyMath.nightFrom(springSpans, LocalDate(2026, 3, 28), paris), "the night belongs to the morning it ends on")
        val autumn = LocalDate(2026, 10, 25)
        val autumnSpans = listOf(SleepNights.Span(local(LocalDate(2026, 10, 24), 23), local(autumn, 7)))
        assertEquals(540, ReportBodyMath.nightFrom(autumnSpans, autumn, paris)?.minutesAsleep)
        // The zone sets the window: the same local night in New York belongs to the same local morning.
        val newYork = TimeZone.of("America/New_York")
        val nySpans = listOf(SleepNights.Span(local(LocalDate(2026, 6, 9), 22, newYork), local(day, 6, newYork)))
        val nyNight = assertNotNull(ReportBodyMath.nightFrom(nySpans, day, newYork))
        assertEquals(480, nyNight.minutesAsleep)
        assertNull(ReportBodyMath.nightFrom(nySpans, LocalDate(2026, 6, 9), newYork))
    }

    @Test
    fun night_noSleepIsUnknown() {
        assertNull(ReportBodyMath.nightFrom(emptyList(), day, paris))
    }

    // RESTING HEART RATE AND HRV

    @Test
    fun vitals_dropValuesThatAreNotMeasurements() {
        assertEquals(55.0, ReportBodyMath.restingHeartRateOf(listOf(50.0, 60.0, 0.0, 250.0)))
        assertNull(ReportBodyMath.restingHeartRateOf(emptyList()))
        assertEquals(40.0, ReportBodyMath.hrvOf(listOf(30.0, 50.0, 0.0, Double.NaN)))
        assertNull(ReportBodyMath.hrvOf(listOf(0.0)))
    }

    // DECLARED CONTEXTS

    @Test
    fun contexts_keepKindAndTimes() {
        val events = listOf(
            contextNote(at(17), 2 * HOUR, """{"type":"Activity","act":"RUN","int":"HIGH","dur":7200000,"start":0,"conf":1.0}"""),
            TE(timestamp = at(18), duration = 0, type = TE.Type.NOTE, note = "AIMI_CONTEXT:2:PIN:1234:{\"type\":\"Stress\",\"dur\":3600000}", glucoseUnit = GlucoseUnit.MGDL)
        )
        val contexts = ReportBodyMath.contextsFrom(events, midnight, at(24))
        assertEquals(
            listOf(
                ReportContextInterval(ReportContextKind.ACTIVITY, at(17), at(19)),
                ReportContextInterval(ReportContextKind.STRESS, at(18), at(19))
            ),
            contexts
        )
    }

    @Test
    fun contexts_leaveOutTheCycleAndUnknownKinds() {
        val events = listOf(
            contextNote(at(8), HOUR, """{"type":"MenstrualCycle","phase":"LUTEAL","dur":3600000}"""),
            contextNote(at(9), HOUR, """{"type":"UnannouncedMeal","dur":3600000}"""),
            contextNote(at(10), HOUR, "not json"),
            contextNote(at(11), HOUR, """{"type":"Custom","desc":"private text","dur":3600000}""")
        )
        assertEquals(listOf(ReportContextInterval(ReportContextKind.CUSTOM, at(11), at(12))), ReportBodyMath.contextsFrom(events, midnight, at(24)))
    }

    @Test
    fun contexts_keepOnlyValidNotesThatOverlapTheDay() {
        val events = listOf(
            contextNote(at(-30), 2 * HOUR, """{"type":"Alcohol"}"""),          // ended the day before
            contextNote(at(-2), 4 * HOUR, """{"type":"Illness"}"""),           // runs into the day
            contextNote(at(5), HOUR, """{"type":"Travel"}""", valid = false),  // removed by the person
            contextNote(at(6), 0, """{"type":"HypoRecovery"}"""),              // no end
            contextNote(at(7), HOUR, """{"type":"SlowCarbMeal"}"""),
            contextNote(at(7), HOUR, """{"type":"SlowCarbMeal"}""", id = "9")  // the same context twice
        )
        assertEquals(
            listOf(
                ReportContextInterval(ReportContextKind.ILLNESS, at(-2), at(2)),
                ReportContextInterval(ReportContextKind.SLOW_CARB_MEAL, at(7), at(8))
            ),
            ReportBodyMath.contextsFrom(events, midnight, at(24))
        )
    }

    // A FAKE SOURCE, AS THE REPORT WILL USE IT

    @Test
    fun fakeSource_answersUnknownRatherThanZero() = runTest {
        val source = object : ReportBodySource {
            override suspend fun day(date: LocalDate, zone: TimeZone): ReportBodyDay =
                ReportBodyDay.unknown(date, zone).copy(contexts = emptyList())
        }
        val read = source.day(day, paris)
        assertTrue(read.hours.none { it.steps == 0 || it.meanHeartRate == 0.0 })
        assertEquals(emptyList(), read.contexts)
    }

    private companion object {

        const val MIN = 60_000L
        const val HOUR = 60 * MIN
    }
}
