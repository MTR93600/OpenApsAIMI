package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.plugins.aps.openAPSAIMI.report.ReportBodyDay
import app.aaps.plugins.aps.openAPSAIMI.report.ReportContextInterval
import app.aaps.plugins.aps.openAPSAIMI.report.ReportContextKind
import app.aaps.plugins.aps.openAPSAIMI.report.ReportDailyVitals
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHrvMetric
import app.aaps.plugins.aps.openAPSAIMI.report.ReportNight
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/** The daily physiology summary for Nightscout. Synthetic values only. */
class DailyPhysioTest {

    private val zone = TimeZone.of("Europe/Paris")
    private val date = LocalDate(2026, 12, 9)
    private val minute = 60_000L

    private fun at(day: Int, hour: Int, min: Int = 0) = LocalDateTime(2026, 12, day, hour, min).toInstant(zone).toEpochMilliseconds()

    private fun body(
        night: ReportNight? = null,
        steps: List<Int?> = List(24) { null },
        vitals: ReportDailyVitals = ReportDailyVitals.UNKNOWN,
        hourHeartRates: List<Double?> = List(24) { null },
        contexts: List<ReportContextInterval>? = null
    ): ReportBodyDay {
        val unknown = ReportBodyDay.unknown(date, zone)
        return unknown.copy(
            hours = unknown.hours.mapIndexed { i, h -> h.copy(steps = steps.getOrNull(i), meanHeartRate = hourHeartRates.getOrNull(i)) },
            night = night,
            vitals = vitals,
            contexts = contexts,
        )
    }

    /** One reading a minute from [from] to [to], at [bpm]. */
    private fun readings(from: Long, to: Long, bpm: (Long) -> Double) =
        (from until to step minute).map { DailyPhysio.HeartRateSample(it + minute, bpm(it)) }

    @Test
    fun theFixedNightIsUsedWithoutASleepRecord() {
        val s = DailyPhysio.summary(date, zone, body(), emptyList())

        assertFalse(s.nightFromSleep)
        assertEquals(at(8, 23), s.nightStartMs)
        assertEquals(at(9, 7), s.nightEndMs)
        assertNull(s.sleepMinutes)
    }

    @Test
    fun theRecordedSleepIsTheNightWhenThereIsOne() {
        val sleep = ReportNight(startMs = at(9, 0, 30), endMs = at(9, 6, 45), minutesAsleep = 350)
        val s = DailyPhysio.summary(date, zone, body(night = sleep), emptyList())

        assertTrue(s.nightFromSleep)
        assertEquals(sleep.startMs, s.nightStartMs)
        assertEquals(sleep.endMs, s.nightEndMs)
        assertEquals(350, s.sleepMinutes)
    }

    @Test
    fun theNightHeartRateUsesTenMinuteMediansSoOneWrongReadingDoesNotSetTheMax() {
        // 60 bpm all night, 70 bpm from 03:00 to 03:30, and one reading of 180 at 04:05.
        val hr = readings(at(8, 23), at(9, 7)) { t ->
            when {
                t == at(9, 4, 5)                  -> 180.0
                t >= at(9, 3) && t < at(9, 3, 30) -> 70.0
                else                              -> 60.0
            }
        }
        val s = DailyPhysio.summary(date, zone, body(), hr)

        assertEquals(60.0, s.nightHeartRateMin)
        assertEquals(70.0, s.nightHeartRateMax)
        // 48 slots: 3 at 70, 45 at 60 -> 60.625.
        assertEquals(60.6, s.nightHeartRateMean)
        // Readings end at 23:01 ... 07:00; the one at 07:00 is after the night.
        assertEquals(479, s.nightHeartRateMinutes)
    }

    @Test
    fun lessThanOneHourOfHeartRateGivesNoNightValue() {
        // 40 minutes: 5 slots.
        val hr = readings(at(9, 2), at(9, 2, 40)) { 60.0 }
        val s = DailyPhysio.summary(date, zone, body(), hr)

        assertNull(s.nightHeartRateMean)
        assertNull(s.nightHeartRateMin)
        assertEquals(0, s.nightHeartRateMinutes)
    }

    @Test
    fun readingsOutsideTheNightOrNotPlausibleAreIgnored() {
        val night = readings(at(9, 1), at(9, 3)) { 58.0 }
        val outside = readings(at(9, 12), at(9, 14)) { 120.0 }
        val wrong = listOf(DailyPhysio.HeartRateSample(at(9, 2, 1), 0.0), DailyPhysio.HeartRateSample(at(9, 2, 3), 300.0))
        val s = DailyPhysio.summary(date, zone, body(), night + outside + wrong)

        assertEquals(58.0, s.nightHeartRateMax)
    }

    @Test
    fun stepsAreTheSumOfTheDayAndUnknownWhenNoHourHasAny() {
        assertNull(DailyPhysio.summary(date, zone, body(), emptyList()).steps)
        val steps = List(24) { if (it in 8..19) 500 else null }
        assertEquals(6_000L, DailyPhysio.summary(date, zone, body(steps = steps), emptyList()).steps)
    }

    @Test
    fun hrvKeepsItsMetricAndIsUnknownWithoutAValue() {
        val withHrv = DailyPhysio.summary(date, zone, body(vitals = ReportDailyVitals(null, 41.27, ReportHrvMetric.RMSSD)), emptyList())
        assertEquals(41.3, withHrv.hrvMs)
        assertEquals("RMSSD", withHrv.hrvMetric)

        val without = DailyPhysio.summary(date, zone, body(vitals = ReportDailyVitals(null, null, ReportHrvMetric.RMSSD)), emptyList())
        assertNull(without.hrvMs)
        assertNull(without.hrvMetric)
    }

    @Test
    fun theRestingHeartRateOfTheDayIsSent() {
        val vitals = ReportDailyVitals(restingHeartRate = 54.26, hrvMs = null, hrvMetric = null)
        assertEquals(54.3, DailyPhysio.summary(date, zone, body(vitals = vitals), emptyList()).restingHeartRate)
        assertNull(DailyPhysio.summary(date, zone, body(), emptyList()).restingHeartRate)
    }

    @Test
    fun theDayHeartRateIsTheMeanOfTheHoursThatHaveOne() {
        // Two hours with a reading, the rest unknown: the unknown hours are not counted as zero.
        val hours = List(24) { if (it == 10) 70.0 else if (it == 11) 80.0 else null }
        assertEquals(75.0, DailyPhysio.summary(date, zone, body(hourHeartRates = hours), emptyList()).dayHeartRateMean)
        assertNull(DailyPhysio.summary(date, zone, body(), emptyList()).dayHeartRateMean)
    }

    @Test
    fun declaredContextsAreSentAsMinutesPerKind() {
        val contexts = listOf(
            ReportContextInterval(ReportContextKind.STRESS, at(9, 8, 0), at(9, 10, 0)),
            ReportContextInterval(ReportContextKind.ACTIVITY, at(9, 14, 0), at(9, 15, 30)),
            // A second activity of the same day is added to the first one.
            ReportContextInterval(ReportContextKind.ACTIVITY, at(9, 18, 0), at(9, 18, 30))
        )
        assertEquals("ACTIVITY=120,STRESS=120", DailyPhysio.summary(date, zone, body(contexts = contexts), emptyList()).contextMinutes)
    }

    @Test
    fun aContextOverMidnightCountsOnlyItsPartOfTheDay() {
        // 22:00 the day before to 02:00: two hours fall in this day.
        val contexts = listOf(ReportContextInterval(ReportContextKind.ILLNESS, at(8, 22, 0), at(9, 2, 0)))
        assertEquals("ILLNESS=120", DailyPhysio.summary(date, zone, body(contexts = contexts), emptyList()).contextMinutes)
    }

    @Test
    fun noContextDeclaredIsNotTheSameAsContextsNotRead() {
        assertEquals("", DailyPhysio.summary(date, zone, body(contexts = emptyList()), emptyList()).contextMinutes)
        assertNull(DailyPhysio.summary(date, zone, body(contexts = null), emptyList()).contextMinutes)
    }

    @Test
    fun theDocumentIsAtNoonLocalSoItsCreatedAtFallsInTheDay() {
        val s = DailyPhysio.summary(date, zone, body(), emptyList())

        assertEquals(at(9, 12), s.timestampMs)
        assertEquals(3_600_000L, s.utcOffsetMs)
        assertEquals("2026-12-09", s.localDate)
    }

    @Test
    fun aDayIsReadyFromTenOClockTheDayAfter() {
        assertFalse(DailyPhysio.isReady(date, zone, at(10, 9, 59)))
        assertTrue(DailyPhysio.isReady(date, zone, at(10, 10)))
    }

    @Test
    fun theSentDaysAreReadBackAsWritten() {
        val text = DailyPhysioPublisher.formatSent(mapOf("2026-12-09" to "12", "2026-12-08" to "-5"))
        assertEquals("2026-12-08=-5;2026-12-09=12", text)
        assertEquals(mapOf("2026-12-08" to "-5", "2026-12-09" to "12"), DailyPhysioPublisher.parseSent(text))
        assertTrue(DailyPhysioPublisher.parseSent("").isEmpty())
        assertNotNull(DailyPhysioPublisher.parseSent("broken;2026-12-09=1")["2026-12-09"])
    }
}
