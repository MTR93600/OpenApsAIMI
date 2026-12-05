package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.utils.glucosestats.GlucoseAccumulator
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Periods, the JSON of a day and the cache file. Synthetic data only. */
class ReportStorageTest {

    private val paris = TimeZone.of("Europe/Paris")

    @Test
    fun period_endsYesterday_andThePreviousPeriodComesJustBefore() {
        val today = LocalDate(2026, 12, 4)
        val dates = ReportPeriod.WEEK_1.dates(today)
        assertEquals(7, dates.size)
        assertEquals(LocalDate(2026, 11, 27), dates.first())
        assertEquals(LocalDate(2026, 12, 3), dates.last())
        val previous = ReportPeriod.WEEK_1.previousDates(today)
        assertEquals(LocalDate(2026, 11, 20), previous.first())
        assertEquals(LocalDate(2026, 11, 26), previous.last())
        assertEquals(91, ReportPeriod.MONTHS_3.dates(today).size)
        assertEquals(ReportPeriod.WEEKS_4, ReportPeriod.DEFAULT)
    }

    @Test
    fun json_roundTrip_keepsEveryNumber() {
        val day = sampleDay(LocalDate(2026, 6, 10))
        val back = DayAggregateJson.decode(DayAggregateJson.encode(day))!!
        assertEquals(day.date, back.date)
        assertEquals(day.startMs, back.startMs)
        assertEquals(day.endMs, back.endMs)
        assertEquals(day.insulin, back.insulin)
        assertEquals(day.carbs, back.carbs)
        assertEquals(day.episodes, back.episodes)
        assertEquals(day.announcementsComplete, back.announcementsComplete)
        assertEquals(day.computedAtMs, back.computedAtMs)
        assertEquals(GlucoseAccumulator.restore(day.glucose).summary(), GlucoseAccumulator.restore(back.glucose).summary())
        assertTrue(day.episodes.hypos.isNotEmpty() && day.episodes.rises.isNotEmpty(), "the sample must exercise episodes")
    }

    @Test
    fun json_brokenOrOtherVersion_isNull() {
        assertNull(DayAggregateJson.decode("not json"))
        assertNull(DayAggregateJson.decode("{}"))
        val other = DayAggregateJson.encode(sampleDay(LocalDate(2026, 6, 10))).replaceFirst("\"v\":${DayAggregate.SCHEMA_VERSION}", "\"v\":99")
        assertNull(DayAggregateJson.decode(other))
    }

    @Test
    fun store_savesSortedAndBounded_andSkipsBrokenLines() {
        val storage = InMemoryAimiStorage()
        val store = DailyAggregateStore(storage)
        val first = LocalDate(2026, 1, 1)
        val days = (0 until DailyAggregateStore.MAX_DAYS + 5).map { sampleDay(first.plus(DatePeriod(days = it)), withEpisodes = false) }
        assertTrue(store.save(days.reversed()))
        val loaded = store.load()
        assertEquals(DailyAggregateStore.MAX_DAYS, loaded.size)
        assertEquals(days.last().date, loaded.keys.max())
        assertEquals(days[5].date, loaded.keys.min())

        val path = storage.file(DailyAggregateStore.FILE_NAME)
        storage.appendText(path, "garbage\n")
        assertEquals(DailyAggregateStore.MAX_DAYS, store.load().size)
    }

    @Test
    fun store_withNoFile_isEmpty() {
        assertTrue(DailyAggregateStore(InMemoryAimiStorage()).load().isEmpty())
    }

    /** A day with glucose, insulin, carbs, a hypo and a rise. */
    private fun sampleDay(date: LocalDate, withEpisodes: Boolean = true): DayAggregate {
        val start = DayAggregator.dayBounds(date, paris).startMs
        val values = if (withEpisodes) List(24) { 120.0 } + List(4) { 60.0 } + List(6) { 90.0 } + (1..8).map { 90.0 + it * 12 } + List(246) { 150.0 }
        else List(288) { 120.0 }
        val glucose = values.mapIndexed { i, v -> ReportGlucose(start + i * 5 * MIN, v) }
        return DayAggregator.aggregate(
            date = date,
            zone = paris,
            glucose = glucose,
            boluses = listOf(ReportBolus(start + 3 * 60 * MIN, 0.4, ReportBolus.Kind.SMB), ReportBolus(start + 12 * 60 * MIN, 5.0, ReportBolus.Kind.USER)),
            steps = List(288) { ReportInsulinStep(start + it * 5 * MIN, if (it < 12) 0.0 else 0.9, 0.8) },
            carbs = listOf(ReportCarbs(start + 12 * 60 * MIN, 55.0)),
            announcements = emptyList(),
            announcementsComplete = false,
            journal = DayJournal.NONE,
            nowMs = start + 40 * 60 * MIN
        )
    }

    private companion object {

        const val MIN = 60_000L
    }
}
