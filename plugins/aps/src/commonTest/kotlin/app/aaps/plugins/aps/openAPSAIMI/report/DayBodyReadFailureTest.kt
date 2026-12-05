package app.aaps.plugins.aps.openAPSAIMI.report

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A day whose body read failed (timeout, health store error) is never final, so it is built again later and a failed
 * read does not stay in the report for good. A day with no body data at all, read without error, stays final.
 * Synthetic data only.
 */
class DayBodyReadFailureTest {

    private val paris = TimeZone.of("Europe/Paris")
    private val day = LocalDate(2026, 6, 10)

    private fun aggregate(body: ReportBodyDay?): DayAggregate {
        val s = DayAggregator.dayBounds(day, paris).startMs
        return DayAggregator.aggregate(
            date = day,
            zone = paris,
            glucose = List(288) { ReportGlucose(s + it * 5 * MIN, 120.0) },
            boluses = emptyList(),
            steps = List(288) { ReportInsulinStep(s + it * 5 * MIN, 0.8, 0.8) },
            carbs = emptyList(),
            announcements = emptyList(),
            announcementsComplete = false,
            journal = DayJournal.NONE,
            nowMs = Long.MAX_VALUE / 2,
            body = body
        )
    }

    @Test
    fun aFailedBodyReadKeepsTheDayFromBeingFinal() {
        val failed = aggregate(ReportBodyDay.unknown(day, paris).copy(readFailed = true))
        assertTrue(failed.bodyReadFailed)
        assertFalse(failed.isFinal)
    }

    @Test
    fun noBodyDataWithoutAnErrorStaysFinal() {
        assertTrue(aggregate(ReportBodyDay.unknown(day, paris)).isFinal)
        assertTrue(aggregate(null).isFinal)
    }

    @Test
    fun theFailureSurvivesTheCache() {
        val failed = aggregate(ReportBodyDay.unknown(day, paris).copy(readFailed = true))
        val back = DayAggregateJson.decode(DayAggregateJson.encode(failed))!!
        assertTrue(back.bodyReadFailed)
        assertFalse(back.isFinal)
        val fine = DayAggregateJson.decode(DayAggregateJson.encode(aggregate(null)))!!
        assertFalse(fine.bodyReadFailed)
    }

    @Test
    fun failuresAreCounted() {
        val failures = ReportBodyReadFailures()
        assertFalse(failures.any)
        failures.add()
        assertTrue(failures.any)
    }

    private companion object {

        const val MIN = 60_000L
    }
}
