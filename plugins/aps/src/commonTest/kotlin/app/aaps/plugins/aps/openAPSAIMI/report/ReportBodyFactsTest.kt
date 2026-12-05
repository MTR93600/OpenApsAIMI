package app.aaps.plugins.aps.openAPSAIMI.report

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The body block of a day and the "Lifestyle and body" facts. Synthetic data only, worked out by hand. */
class ReportBodyFactsTest {

    private val utc = TimeZone.UTC
    private val first = LocalDate(2026, 6, 1)

    private fun date(index: Int): LocalDate = first.plus(DatePeriod(days = index))

    private fun startOf(date: LocalDate): Long = DayAggregator.dayBounds(date, utc).startMs

    /**
     * A day built through [DayAggregator.aggregate], with one CGM reading every 5 minutes.
     *
     * @param glucose the glucose of each hour of the day
     * @param body the body source of the day, or null for none
     */
    private fun day(date: LocalDate, glucose: (Int) -> Double = { 120.0 }, body: ReportBodyDay? = null): DayAggregate {
        val start = startOf(date)
        return DayAggregator.aggregate(
            date = date, zone = utc,
            glucose = List(288) { ReportGlucose(start + it * 5 * MIN, glucose(it / 12)) },
            boluses = emptyList(), steps = emptyList(), carbs = emptyList(), announcements = emptyList(),
            announcementsComplete = false, journal = DayJournal.NONE, nowMs = Long.MAX_VALUE / 2, body = body
        )
    }

    /** A body source day with the given hourly values. */
    private fun body(
        date: LocalDate,
        steps: (Int) -> Int? = { null },
        heartRate: (Int) -> Double? = { null },
        night: ReportNight? = null,
        resting: Double? = null,
        contexts: List<ReportContextInterval>? = null
    ) = ReportBodyDay(
        date = date,
        hours = ReportBodyMath.hourSlots(date, utc).map { ReportBodyHour(it.startMs, it.endMs, it.localHour, steps(it.localHour), heartRate(it.localHour)) },
        night = night,
        vitals = ReportDailyVitals(resting, null, null),
        contexts = contexts
    )

    private fun night(date: LocalDate, minutes: Int) = ReportNight(startOf(date) - 2 * HOUR, startOf(date) - 2 * HOUR + minutes * MIN, minutes)

    // ═══════════════════════════════════════════════════════════════════════
    // DAY BODY
    // ═══════════════════════════════════════════════════════════════════════

    @Test
    fun dayBody_isNullWhenNothingIsKnown() {
        assertNull(day(first).body)
        assertNull(day(first, body = ReportBodyDay.unknown(first, utc)).body)
        // Contexts read with none declared is known: the day had no declared context.
        val read = assertNotNull(day(first, body = body(first, contexts = emptyList())).body)
        assertEquals(emptyMap(), read.contextMinutes)
        assertNull(read.stepsTotal)
    }

    @Test
    fun dayBody_keepsUnknownStepsApartFromZero() {
        val withSteps = assertNotNull(day(first, body = body(first, steps = { if (it == 9) 500 else if (it == 10) 0 else null })).body)
        assertEquals(500, withSteps.stepsTotal)
        assertEquals(2, withSteps.hoursWithSteps)
        // On a day with step data, an hour with no row had no steps.
        assertEquals(0, withSteps.stepsOf(withSteps.hours[3]))
        assertNull(withSteps.hours[3].steps)
        val noSteps = assertNotNull(day(first, body = body(first, heartRate = { 70.0 })).body)
        assertNull(noSteps.stepsTotal)
        assertFalse(noSteps.hasStepData)
        assertNull(noSteps.stepsOf(noSteps.hours[3]))
    }

    @Test
    fun dayBody_countsGlucoseAndDeclaredMinutesPerHour() {
        val start = startOf(first)
        val contexts = listOf(
            ReportContextInterval(ReportContextKind.STRESS, start + 8 * HOUR, start + 9 * HOUR + 30 * MIN),
            // Overlaps the first one: the overlap counts once.
            ReportContextInterval(ReportContextKind.STRESS, start + 9 * HOUR, start + 10 * HOUR),
            ReportContextInterval(ReportContextKind.ACTIVITY, start - HOUR, start + 30 * MIN)
        )
        val body = assertNotNull(day(first, glucose = { if (it == 8) 220.0 else 120.0 }, body = body(first, contexts = contexts)).body)
        assertEquals(60.0, body.hours[8].glucoseMinutes, 0.01)
        assertEquals(60.0, body.hours[8].highMinutes, 0.01)
        assertEquals(0.0, body.hours[9].highMinutes, 0.01)
        assertEquals(60, body.hours[9].contextMinutes[ReportContextKind.STRESS])
        assertEquals(30, body.hours[0].contextMinutes[ReportContextKind.ACTIVITY])
        assertEquals(mapOf(ReportContextKind.STRESS to 120, ReportContextKind.ACTIVITY to 30), body.contextMinutes)
    }

    @Test
    fun dayBody_survivesTheStoreWithUnknownAndZeroApart() {
        val source = body(first, steps = { if (it == 9) 0 else null }, heartRate = { if (it == 9) 71.5 else null }, night = night(first, 400), resting = 58.0, contexts = emptyList())
        val built = day(first, body = source)
        val back = assertNotNull(DayAggregateJson.decode(DayAggregateJson.encode(built)))
        assertEquals(built.body, back.body)
        val backBody = assertNotNull(back.body)
        assertEquals(0, backBody.hours[9].steps)
        assertNull(backBody.hours[8].steps)
        assertEquals(emptyMap(), backBody.contextMinutes)
        // A day stored without a body reads back without one.
        val plain = day(first)
        assertNull(assertNotNull(DayAggregateJson.decode(DayAggregateJson.encode(plain))).body)
    }

    @Test
    fun dayBody_daysOfTheOldSchemaAreBuiltAgain() {
        assertEquals(4, DayAggregate.SCHEMA_VERSION)
        val old = DayAggregateJson.encode(day(first)).replaceFirst("\"v\":4", "\"v\":3")
        assertNull(DayAggregateJson.decode(old))
    }

    // ═══════════════════════════════════════════════════════════════════════
    // FACTS
    // ═══════════════════════════════════════════════════════════════════════

    @Test
    fun facts_areNullWithoutAnyBodyBlock() {
        val dates = (0 until 7).map { date(it) }
        assertNull(ReportBodyFacts.of(dates, dates.map { day(it) }))
    }

    @Test
    fun steps_needFiveDaysWithStepData() {
        val dates = (0 until 7).map { date(it) }
        fun daysWithSteps(n: Int) = dates.mapIndexed { i, d -> day(d, body = body(d, steps = { h -> if (i < n && h == 10) 2000 * (i + 1) else null }, contexts = emptyList())) }
        val four = assertNotNull(ReportBodyFacts.of(dates, daysWithSteps(4))).steps
        assertEquals(4, four.daysKnown)
        assertFalse(four.enough)
        val five = assertNotNull(ReportBodyFacts.of(dates, daysWithSteps(5))).steps
        assertTrue(five.enough)
        // 2000, 4000, 6000, 8000, 10000
        assertEquals(6000.0, five.meanPerDay)
        assertEquals(2, five.activeDays)
    }

    @Test
    fun hypos_afterHighSteps_lookBackOverMidnight() {
        val dates = (0 until 6).map { date(it) }
        // Each day has 1200 steps at 23:00, and from the second day on a hypo starts at midnight.
        val days = dates.mapIndexed { i, d ->
            day(
                d,
                glucose = { h -> if (i > 0 && h == 0) 55.0 else 120.0 },
                body = body(d, steps = { h -> if (h == 23) 1200 else if (h == 0) 0 else null })
            )
        }
        // Starts at 00:00 (the first reading below 70): the window is 22:00 to 00:00, with the 1200 steps of 23:00.
        val facts = assertNotNull(ReportBodyFacts.of(dates, days)).hyposAfterSteps
        assertEquals(5, facts.hypos)
        assertEquals(5, facts.known)
        assertEquals(5, facts.afterHighSteps)
        assertTrue(facts.enough)
        assertEquals(100.0, facts.percent)
    }

    @Test
    fun hypos_withUnknownStepsBefore_areNotCounted() {
        val dates = (0 until 6).map { date(it) }
        // No step data at all: no hypo has known steps before it.
        val days = dates.map { d -> day(d, glucose = { h -> if (h == 12) 55.0 else 120.0 }, body = body(d, heartRate = { 70.0 })) }
        val facts = assertNotNull(ReportBodyFacts.of(dates, days)).hyposAfterSteps
        assertEquals(6, facts.hypos)
        assertEquals(0, facts.known)
        assertFalse(facts.enough)
    }

    @Test
    fun stepsBefore_countsAPartHourForItsPart() {
        val d = first
        val built = assertNotNull(day(d, body = body(d, steps = { h -> if (h == 9) 600 else 0 })).body)
        val hours = built.hours.map { it to built }
        // 08:30 to 10:30: half of 08:00 (0), all of 09:00 (600), half of 10:00 (0).
        assertEquals(600.0, assertNotNull(ReportBodyFacts.stepsBefore(startOf(d) + 10 * HOUR + 30 * MIN, hours)), 1e-9)
        // 09:30 to 11:30: half of 09:00.
        assertEquals(300.0, assertNotNull(ReportBodyFacts.stepsBefore(startOf(d) + 11 * HOUR + 30 * MIN, hours)), 1e-9)
        // 00:30 needs the day before, which is not there.
        assertNull(ReportBodyFacts.stepsBefore(startOf(d) + 30 * MIN, hours))
    }

    @Test
    fun sleep_andTheDayAfter_needFiveNightsEach() {
        val dates = (0 until 12).map { date(it) }
        // Days 0-4: short nights (300 min) and a day with 6 hours above 180 and a hypo at 03:00.
        // Days 5-11: normal nights (450 min) and a day in range. Days 5-6 have no sleep data.
        val days = dates.mapIndexed { i, d ->
            val short = i < 5
            day(
                d,
                glucose = { h -> if (short && h in 12..17) 220.0 else if (short && h == 3) 55.0 else 120.0 },
                body = body(d, night = if (short) night(d, 300) else if (i >= 7) night(d, 450) else null, contexts = emptyList())
            )
        }
        val body = assertNotNull(ReportBodyFacts.of(dates, days))
        assertEquals(10, body.sleep.nightsKnown)
        assertEquals(5, body.sleep.shortNights)
        assertEquals(375.0, body.sleep.meanMinutesAsleep)
        val next = body.nextDay
        assertEquals(5, next.shortNights)
        assertEquals(5, next.normalNights)
        assertTrue(next.enough)
        // 17 of 24 hours in range (one hour of hypo, six hours high).
        val afterShort = assertNotNull(next.afterShort)
        assertEquals(17.0 / 24.0 * 100.0, afterShort.inRangePercent, 0.5)
        assertEquals(1.0, afterShort.hyposPerDay)
        val afterNormal = assertNotNull(next.afterNormal)
        assertEquals(100.0, afterNormal.inRangePercent, 1e-9)
        assertEquals(0.0, afterNormal.hyposPerDay)
        // Four short nights are not enough.
        val fewer = assertNotNull(ReportBodyFacts.of(dates.drop(1), days.drop(1))).nextDay
        assertEquals(4, fewer.shortNights)
        assertFalse(fewer.enough)
        assertTrue(ReportBodyFacts.highlights(body).any { it is Highlight.AfterShortNights })
    }

    @Test
    fun declaredStress_comparesItsHoursWithTheOthers() {
        val dates = (0 until 3).map { date(it) }
        val days = dates.map { d ->
            val start = startOf(d)
            // Stress from 14:00 to 16:00 each day; 14:00 is high, 15:00 is not; 20:00 is high outside of stress.
            day(
                d,
                glucose = { h -> if (h == 14 || h == 20) 230.0 else 120.0 },
                body = body(d, contexts = listOf(ReportContextInterval(ReportContextKind.STRESS, start + 14 * HOUR, start + 16 * HOUR)))
            )
        }
        val stress = assertNotNull(ReportBodyFacts.of(dates, days)).declaredStress
        assertEquals(6, stress.stressHours)
        assertEquals(3, stress.stressHoursHigh)
        assertEquals(66, stress.otherHours)
        assertEquals(3, stress.otherHoursHigh)
        assertTrue(stress.enough)
        assertEquals(50.0, stress.stressPercent, 1e-9)
        val aid = ReportBodyFacts.highlights(ReportBodyFacts.of(dates, days)).filterIsInstance<Highlight.HighDuringDeclaredStress>().single()
        assertEquals(3, aid.count)
        assertEquals(6, aid.total)
        // Two days give 4 stress hours: not enough.
        assertFalse(assertNotNull(ReportBodyFacts.of(dates.take(2), days.take(2))).declaredStress.enough)
    }

    @Test
    fun possibleStress_needsHeartRateRestingRateAndSteps() {
        val dates = (0 until 2).map { date(it) }
        val days = dates.mapIndexed { i, d ->
            day(
                d,
                // Hours 10 to 13 are high.
                glucose = { h -> if (h in 10..13) 230.0 else 120.0 },
                body = body(
                    d,
                    // 10 and 11: fast heart and still; 12: fast heart but walking; 13: calm heart.
                    steps = { h -> if (h == 12) 900 else if (h == 8) 50 else null },
                    heartRate = { h -> if (h in 10..12) 82.0 else 62.0 },
                    resting = if (i == 0) 60.0 else null
                )
            )
        }
        val possible = assertNotNull(ReportBodyFacts.of(dates, days)).possibleStress
        assertEquals(8, possible.highHours)
        // Only the first day has a resting heart rate.
        assertEquals(4, possible.checked)
        assertEquals(2, possible.possible)
        assertFalse(possible.enough)
    }

    @Test
    fun possibleStress_isShownFromFiveCheckedHours() {
        val dates = (0 until 2).map { date(it) }
        val days = dates.map { d ->
            day(
                d,
                glucose = { h -> if (h in 10..12) 230.0 else 120.0 },
                body = body(d, steps = { h -> if (h == 8) 50 else null }, heartRate = { 85.0 }, resting = 60.0)
            )
        }
        val body = assertNotNull(ReportBodyFacts.of(dates, days))
        assertEquals(6, body.possibleStress.checked)
        assertEquals(6, body.possibleStress.possible)
        assertTrue(body.possibleStress.enough)
        assertEquals(Highlight.PossibleStress(6, 6), ReportBodyFacts.highlights(body).filterIsInstance<Highlight.PossibleStress>().single())
    }

    @Test
    fun engine_carriesTheBodyFactsAndTheirAids() {
        val dates = ReportPeriod.WEEK_1.dates(date(10))
        val days = dates.map { d -> day(d, glucose = { h -> if (h in 10..12) 230.0 else 120.0 }, body = body(d, steps = { h -> if (h == 8) 50 else null }, heartRate = { 85.0 }, resting = 60.0)) }
        val report = ReportEngine.build(ReportPeriod.WEEK_1, dates, days, emptyList())
        val body = assertNotNull(report.body)
        assertEquals(7, body.days)
        assertTrue(report.highlights.any { it is Highlight.PossibleStress })
        assertNull(ReportEngine.build(ReportPeriod.WEEK_1, dates, dates.map { day(it) }, emptyList()).body)
    }

    // ═══════════════════════════════════════════════════════════════════════
    // ML REASONS
    // ═══════════════════════════════════════════════════════════════════════

    @Test
    fun mlReasons_mapKnownCodesAndGroupThem() {
        assertEquals(ReportMlReason.NOT_ENOUGH_DATA, ReportMlReason.of("NOT_ENOUGH_DATA"))
        assertEquals(ReportMlReason.NOT_ENOUGH_DATA, ReportMlReason.of("INSUFFICIENT_DATA"))
        assertEquals(ReportMlReason.MODEL_REFUSED, ReportMlReason.of("MODEL_REFUSED"))
        assertEquals(ReportMlReason.ALREADY_TRAINED, ReportMlReason.of("DUPLICATE"))
        assertEquals(ReportMlReason.TECHNICAL, ReportMlReason.of("IO_ERROR"))
        assertEquals(ReportMlReason.OTHER, ReportMlReason.of("SOMETHING_NEW"))
        val ml = ReportMl(
            runs = 9, runsWithoutModel = mapOf("NOT_ENOUGH_DATA" to 3, "INSUFFICIENT_DATA" to 2, "BUSY" to 1, "SOMETHING_NEW" to 1),
            errorRuns = 0, modelsAdded = 0, activeModels = emptyList(), runsKnownFromMs = null
        )
        assertEquals(listOf(ReportMlReason.NOT_ENOUGH_DATA to 5, ReportMlReason.BUSY to 1, ReportMlReason.OTHER to 1), ml.reasons)
    }

    private companion object {

        const val MIN = 60_000L
        const val HOUR = 60 * MIN
    }
}
