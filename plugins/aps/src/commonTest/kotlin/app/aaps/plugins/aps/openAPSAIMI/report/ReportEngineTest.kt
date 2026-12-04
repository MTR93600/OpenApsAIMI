package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The insulin steps, the engine and the day cache. Synthetic data only. */
class ReportEngineTest {

    private val paris = TimeZone.of("Europe/Paris")
    private val today = LocalDate(2026, 6, 15)

    @Test
    fun steps_fakingPump_neverReadsTheExtendedRate() = runTest {
        val steps = insulinStepsOf(0L, 30 * MIN, pumpFakesTempsWithExtended = true, ratesAt = { BasalRates(3.0, 1.0) }, extendedRateAt = { 9.0 })
        assertEquals(6, steps.size)
        assertTrue(steps.all { it.extendedUph == 0.0 && it.basalUph == 3.0 })
        val real = insulinStepsOf(0L, 30 * MIN, pumpFakesTempsWithExtended = false, ratesAt = { BasalRates(1.0, 1.0) }, extendedRateAt = { 0.6 })
        assertTrue(real.all { it.extendedUph == 0.6 })
    }

    @Test
    fun steps_withoutProfile_areLeftOut() = runTest {
        val steps = insulinStepsOf(0L, 30 * MIN, false, ratesAt = { t -> if (t < 10 * MIN) null else BasalRates(1.0, 1.0) }, extendedRateAt = { 0.0 })
        assertEquals(listOf(10 * MIN, 15 * MIN, 20 * MIN, 25 * MIN), steps.map { it.startMs })
    }

    @Test
    fun engine_mergesDays_countsValidDays_andComparesWithThePreviousPeriod() {
        val dates = ReportPeriod.WEEK_1.dates(today)
        // 5 full days at 120, 1 day with 6 hours of data, 1 day missing
        val days = dates.take(5).map { day(it, value = 120.0) } + day(dates[5], value = 200.0, hours = 6)
        val previous = ReportPeriod.WEEK_1.previousDates(today).map { day(it, value = 160.0) }
        val report = ReportEngine.build(ReportPeriod.WEEK_1, dates, days, previous)
        assertEquals(6, report.daysWithCgm)
        assertEquals(5, report.validDays)
        // (5 * 24 h + 6 h) of 7 * 24 h
        assertEquals(126.0 / 168.0, report.cgmCoverage, 1e-9)
        val g = report.glucose!!
        assertEquals((120.0 * 120 + 200.0 * 6) / 126, g.meanMgdl, 1e-6)
        assertEquals(6.0 / 126 * 100, g.bandPercent.getValue(GlucoseBand.HIGH), 1e-6)
        assertEquals(160.0, report.previousGlucose!!.meanMgdl, 1e-9)
        assertEquals(dates.first(), report.firstDay)
        assertEquals(dates.last(), report.lastDay)
        assertFalse(report.announcementsComplete)
    }

    @Test
    fun engine_insulin_onlyDaysWithEnoughBasal() {
        val dates = ReportPeriod.WEEK_1.dates(today)
        val full = day(dates[0], value = 120.0, basalSteps = 288)
        val half = day(dates[1], value = 120.0, basalSteps = 144)
        val insulin = ReportEngine.build(ReportPeriod.WEEK_1, dates, listOf(full, half), emptyList()).insulin!!
        assertEquals(1, insulin.days)
        // 24 h at 0.9 U/h, one hour of it at 0
        assertEquals(0.9 * 23, insulin.basalPerDay, 1e-9)
        assertEquals(0.8 * 24, insulin.profileBasalPerDay, 1e-9)
        assertEquals(1.0 / 24, insulin.zeroBasalShare, 1e-9)
        assertEquals(0.4, insulin.smbPerDay, 1e-9)
        assertEquals(5.0, insulin.userBolusPerDay, 1e-9)
        assertEquals(0.9 * 23 + 0.4 + 5.0, insulin.pumpTotalPerDay, 1e-9)
    }

    @Test
    fun engine_previousPeriodWithTooFewDays_isNotCompared() {
        val dates = ReportPeriod.WEEK_1.dates(today)
        val days = dates.map { day(it, value = 120.0) }
        val previousDates = ReportPeriod.WEEK_1.previousDates(today)
        val few = previousDates.take(4).map { day(it, value = 160.0) }
        val enough = previousDates.take(5).map { day(it, value = 160.0) }
        assertNull(ReportEngine.build(ReportPeriod.WEEK_1, dates, days, few).previousGlucose)
        assertNull(ReportEngine.build(ReportPeriod.WEEK_1, dates, days, few).previousInsulin)
        // 5 of 7 is 71 %
        assertEquals(160.0, ReportEngine.build(ReportPeriod.WEEK_1, dates, days, enough).previousGlucose!!.meanMgdl, 1e-9)
    }

    @Test
    fun engine_carbsPerDay_onlyWhenMostDaysHaveCarbs() {
        val dates = ReportPeriod.WEEK_1.dates(today)
        val noCarbs = dates.map { day(it, value = 120.0) }
        assertNull(ReportEngine.build(ReportPeriod.WEEK_1, dates, noCarbs, emptyList()).carbsPerDay)
        val withCarbs = noCarbs.mapIndexed { i, d -> if (i < 4) d.copy(carbs = DayCarbs(grams = 140.0, entries = 3)) else d }
        // 4 of 7 days have carbs: 560 g over 7 days with CGM
        assertEquals(80.0, ReportEngine.build(ReportPeriod.WEEK_1, dates, withCarbs, emptyList()).carbsPerDay!!, 1e-9)
    }

    @Test
    fun day_withoutProfile_isNeverFinal() {
        val date = ReportPeriod.WEEK_1.dates(today).first()
        assertTrue(day(date, value = 120.0).isFinal)
        assertFalse(day(date, value = 120.0, basalSteps = 0).isFinal)
        val recent = day(date, value = 120.0, nowMs = DayAggregator.dayBounds(date, paris).endMs + 71 * 60 * MIN)
        assertFalse(recent.isFinal)
    }

    @Test
    fun engine_emptyPeriod_hasNoNumbers() {
        val report = ReportEngine.build(ReportPeriod.WEEK_1, ReportPeriod.WEEK_1.dates(today), emptyList(), emptyList())
        assertNull(report.glucose)
        assertNull(report.insulin)
        assertEquals(0.0, report.cgmCoverage)
        assertTrue(report.highlights.isEmpty())
    }

    @Test
    fun days_finalDaysComeFromTheCache_recentDaysAreBuiltAgain() = runTest {
        val loader = CountingLoader()
        val storage = InMemoryAimiStorage()
        val now = DayAggregator.dayBounds(today, paris).startMs + 5 * 60 * MIN // 05:00 today
        ReportDays(DailyAggregateStore(storage), loader).report(ReportPeriod.WEEK_1, paris, now, { _, _ -> })
        assertEquals(14, loader.calls.size)

        // The last 3 days were built less than 72 h after their end: built again. Older days are final.
        val days = ReportDays(DailyAggregateStore(storage), loader)
        loader.calls.clear()
        days.report(ReportPeriod.WEEK_1, paris, now + MIN, { _, _ -> })
        assertEquals((1..3).map { today.minus(DatePeriod(days = it)) }, loader.calls)

        // Once meal modes are passed in, days built without them are built again.
        loader.calls.clear()
        loader.complete = true
        days.report(ReportPeriod.WEEK_1, paris, now + 2 * MIN, { _, _ -> })
        assertEquals(14, loader.calls.size)
        loader.complete = false

        // Another time zone cuts the days differently: all are built again.
        loader.calls.clear()
        days.report(ReportPeriod.WEEK_1, TimeZone.of("America/New_York"), now + 3 * MIN, { _, _ -> })
        assertEquals(14, loader.calls.size)
    }

    @Test
    fun days_progressIsReported() = runTest {
        val progress = mutableListOf<Pair<Int, Int>>()
        val now = DayAggregator.dayBounds(today, paris).startMs + 10 * 60 * MIN
        ReportDays(DailyAggregateStore(InMemoryAimiStorage()), CountingLoader()).report(ReportPeriod.WEEK_1, paris, now, onProgress = { done, total -> progress += done to total })
        assertEquals(0 to 14, progress.first())
        assertEquals(14 to 14, progress.last())
    }

    private inner class CountingLoader : ReportDayLoader {

        val calls = mutableListOf<LocalDate>()
        var complete = false

        override fun announcementsCompleteFor(dayStartMs: Long): Boolean = complete

        override suspend fun load(date: LocalDate, zone: TimeZone, nowMs: Long): DayAggregate {
            calls += date
            return day(date, value = 120.0, zone = zone, nowMs = nowMs).copy(announcementsComplete = complete)
        }
    }

    private fun day(date: LocalDate, value: Double, hours: Int = 24, basalSteps: Int = 288, zone: TimeZone = paris, nowMs: Long = Long.MAX_VALUE / 2): DayAggregate {
        val start = DayAggregator.dayBounds(date, zone).startMs
        return DayAggregator.aggregate(
            date = date,
            zone = zone,
            glucose = List(hours * 12) { ReportGlucose(start + it * 5 * MIN, value) },
            boluses = listOf(ReportBolus(start + 3 * 60 * MIN, 0.4, ReportBolus.Kind.SMB), ReportBolus(start + 12 * 60 * MIN, 5.0, ReportBolus.Kind.USER)),
            steps = List(basalSteps) { ReportInsulinStep(start + it * 5 * MIN, if (it < 12) 0.0 else 0.9, 0.8) },
            carbs = emptyList(),
            announcements = emptyList(),
            announcementsComplete = false,
            journal = DayJournal.NONE,
            nowMs = nowMs
        )
    }

    private companion object {

        const val MIN = 60_000L
    }
}
