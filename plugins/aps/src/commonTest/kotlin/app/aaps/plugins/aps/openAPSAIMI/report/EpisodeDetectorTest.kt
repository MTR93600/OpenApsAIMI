package app.aaps.plugins.aps.openAPSAIMI.report

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic curves only, every 5 minutes unless said otherwise. */
class EpisodeDetectorTest {

    private val paris = TimeZone.of("Europe/Paris")
    private val bounds = DayAggregator.dayBounds(LocalDate(2026, 6, 10), paris)
    private val start = bounds.startMs

    @Test
    fun flatCurve_hasNoEpisode() {
        assertEquals(DayEpisodes(), detect(curve(start, List(288) { 120.0 })))
    }

    @Test
    fun hypo_needsFifteenMinutesInARow() {
        // 10 min below 70 (2 readings): not an episode. 15 min (3 readings): one.
        val short = detect(curve(start + 60 * MIN, listOf(90.0, 65.0, 65.0, 90.0, 90.0)))
        assertTrue(short.hypos.isEmpty())
        val long = detect(curve(start + 60 * MIN, listOf(90.0, 65.0, 62.0, 66.0, 90.0, 90.0)))
        val hypo = long.hypos.single()
        assertEquals(start + 65 * MIN, hypo.startMs)
        assertEquals(start + 80 * MIN, hypo.endMs)
        assertEquals(62.0, hypo.minMgdl)
        assertFalse(hypo.severe)
        assertEquals(1, hypo.startHour) // 01:05 local
    }

    @Test
    fun shortDips_neverAddUpToAHypo() {
        // Noise around 70: three 5-minute dips 10 minutes apart. None lasts 15 minutes on its own.
        val values = listOf(65.0, 72.0, 72.0, 66.0, 73.0, 73.0, 67.0, 75.0, 90.0)
        assertTrue(detect(curve(start + 60 * MIN, values)).hypos.isEmpty())
    }

    @Test
    fun hypo_severeWhenFifteenMinutesBelow54() {
        val result = detect(curve(start + 120 * MIN, listOf(80.0, 60.0, 52.0, 50.0, 51.0, 60.0, 90.0)))
        val hypo = result.hypos.single()
        assertTrue(hypo.severe)
        assertEquals(50.0, hypo.minMgdl)
    }

    @Test
    fun oneMinuteSensor_fourteenMinutesBelow54_isNotSevere() {
        // 1-minute readings: 2 min at 65, 14 min at 50, then 80. The hypo lasts 16 min, the part below 54 only 14.
        val readings = (listOf(65.0, 65.0) + List(14) { 50.0 } + List(5) { 80.0 }).mapIndexed { i, v -> ReportGlucose(start + 60 * MIN + i * MIN, v) }
        val hypo = detect(readings).hypos.single()
        assertFalse(hypo.severe)
        assertEquals(16.0, (hypo.endMs - hypo.startMs) / MIN.toDouble())
    }

    @Test
    fun sensorLowBelow39_isKeptAsTheDeepestValue() {
        val hypo = detect(curve(start + 60 * MIN, listOf(60.0, 38.0, 38.0, 38.0, 60.0, 90.0))).hypos.single()
        assertEquals(39.0, hypo.minMgdl)
        assertTrue(hypo.severe)
    }

    @Test
    fun twoHyposLessThanFifteenMinutesApart_countAsOne_moreApartCountAsTwo() {
        val close = listOf(65.0, 65.0, 65.0, 65.0, 80.0, 80.0, 66.0, 66.0, 66.0, 66.0) + List(10) { 110.0 }
        assertEquals(1, detect(curve(start + 60 * MIN, close)).hypos.size)
        val apart = listOf(65.0, 65.0, 65.0, 65.0, 80.0, 80.0, 80.0, 80.0, 66.0, 66.0, 66.0, 66.0) + List(10) { 110.0 }
        assertEquals(2, detect(curve(start + 60 * MIN, apart)).hypos.size)
    }

    @Test
    fun aCgmGap_isNeverBridged() {
        // Low readings on both sides of a 30-minute dropout: no event made of missing data, no merge across it.
        val readings = curve(start + 60 * MIN, listOf(65.0, 65.0)) + curve(start + 100 * MIN, listOf(65.0, 65.0))
        assertTrue(detect(readings).hypos.isEmpty())
        val twoReal = curve(start + 60 * MIN, listOf(65.0, 65.0, 65.0, 65.0)) + curve(start + 100 * MIN, listOf(65.0, 65.0, 65.0, 65.0))
        assertEquals(2, detect(twoReal).hypos.size)
    }

    @Test
    fun hypo_reboundAndSlowRecovery() {
        // hypo 15 min, then 90 for 50 min, then a climb to 260
        val values = listOf(60.0, 60.0, 60.0) + List(10) { 90.0 } + listOf(150.0, 200.0, 260.0, 240.0)
        val hypo = detect(curve(start + 60 * MIN, values)).hypos.single()
        assertEquals(260.0, hypo.reboundPeakMgdl)
        assertTrue(hypo.rebound)
        // recovered (>=100) at the 150 reading, 50 min after the end
        assertEquals(50.0, hypo.recoveryMinutes)
        assertTrue(hypo.slowRecovery)
    }

    @Test
    fun hypo_withLittleDataAfter_isNotASlowRecovery() {
        val noData = detect(curve(start + 60 * MIN, listOf(60.0, 60.0, 60.0, 60.0))).hypos.single()
        assertNull(noData.reboundPeakMgdl)
        assertFalse(noData.slowRecovery)
        // one reading at 80 just after, then the sensor stops: we cannot tell
        val truncated = detect(curve(start + 60 * MIN, listOf(60.0, 60.0, 60.0, 80.0))).hypos.single()
        assertFalse(truncated.slowRecovery)
        // one reading after, a 40-minute dropout, then readings again: only 5 minutes are seen
        val gapAfter = curve(start + 60 * MIN, listOf(60.0, 60.0, 60.0, 85.0)) + curve(start + 120 * MIN, List(6) { 85.0 })
        val withGap = detect(gapAfter).hypos.single()
        assertEquals(0.0, withGap.afterDataMinutes)
        assertFalse(withGap.slowRecovery)
        // under 100 for an hour of data: slow
        val slow = detect(curve(start + 60 * MIN, listOf(60.0, 60.0, 60.0) + List(13) { 85.0 })).hypos.single()
        assertTrue(slow.slowRecovery)
    }

    @Test
    fun hyper_needsFifteenMinutesAbove250() {
        val short = detect(curve(start, listOf(240.0, 260.0, 260.0, 240.0)))
        assertTrue(short.hypers.isEmpty())
        val long = detect(curve(start, listOf(240.0, 260.0, 300.0, 260.0, 240.0)))
        val hyper = long.hypers.single()
        assertEquals(300.0, hyper.maxMgdl)
        assertEquals(start + 5 * MIN, hyper.startMs)
        assertEquals(start + 20 * MIN, hyper.endMs)
    }

    @Test
    fun rise_unannouncedOnTimeAndLate() {
        // 100 for 30 min, then +10 every 5 min up to 200, then back down
        val values = List(6) { 100.0 } + (1..10).map { 100.0 + it * 10 } + List(6) { 160.0 }
        val riseStart = start + 8 * 60 * MIN
        val readings = curve(riseStart - 25 * MIN, values)

        val none = detect(readings).rises.single()
        assertEquals(riseStart, none.startMs)
        assertEquals(RiseEpisode.Announcement.NONE, none.announcement)
        assertNull(none.delayMinutes)
        assertEquals(100.0, none.startMgdl)
        assertEquals(200.0, none.peakMgdl)
        assertEquals(8, none.startHour)
        assertFalse(none.afterHypo)

        val onTime = detect(readings, listOf(ReportAnnouncement(riseStart - 15 * MIN))).rises.single()
        assertEquals(RiseEpisode.Announcement.ON_TIME, onTime.announcement)
        assertEquals(-15.0, onTime.delayMinutes)

        val late = detect(readings, listOf(ReportAnnouncement(riseStart + 25 * MIN))).rises.single()
        assertEquals(RiseEpisode.Announcement.LATE, late.announcement)
        assertEquals(25.0, late.delayMinutes)

        // the nearest announcement wins
        val both = detect(readings, listOf(ReportAnnouncement(riseStart - 28 * MIN), ReportAnnouncement(riseStart + 5 * MIN))).rises.single()
        assertEquals(5.0, both.delayMinutes)

        // too far before the rise: does not count
        val tooEarly = detect(readings, listOf(ReportAnnouncement(riseStart - 45 * MIN))).rises.single()
        assertEquals(RiseEpisode.Announcement.NONE, tooEarly.announcement)
    }

    @Test
    fun smallRise_isNotARise() {
        val values = List(6) { 100.0 } + (1..8).map { 100.0 + it * 5 } + List(6) { 140.0 }
        assertTrue(detect(curve(start + 60 * MIN, values)).rises.isEmpty())
    }

    @Test
    fun riseStart_isTheLowestPointBeforeTheClimb() {
        // falls from 120 to 90, then climbs to 180
        val values = listOf(120.0, 110.0, 100.0, 90.0) + (1..9).map { 90.0 + it * 10 } + listOf(150.0, 130.0)
        val rise = detect(curve(start + 60 * MIN, values)).rises.single()
        assertEquals(90.0, rise.startMgdl)
        assertEquals(start + 75 * MIN, rise.startMs)
    }

    @Test
    fun riseOutOfAHypo_isMarkedAfterHypo() {
        val values = listOf(90.0, 60.0, 58.0, 57.0, 56.0, 75.0, 95.0, 115.0, 120.0, 120.0, 120.0)
        val result = detect(curve(start + 60 * MIN, values))
        assertEquals(1, result.hypos.size)
        assertTrue(result.rises.single().afterHypo)
    }

    @Test
    fun episodeStartingBeforeMidnight_belongsToTheDayBefore_andIsMeasuredWhole() {
        // Hypo from 23:50 to 00:25: this day does not count it, the day before does, with its whole length.
        val readings = curve(start - 15 * MIN, listOf(90.0, 65.0, 62.0, 60.0, 60.0, 60.0, 60.0, 65.0, 90.0, 90.0))
        assertTrue(detect(readings).hypos.isEmpty())
        val dayBefore = DayAggregator.dayBounds(LocalDate(2026, 6, 9), paris)
        val hypo = EpisodeDetector.detect(dayBefore.startMs, dayBefore.endMs, paris, readings, emptyList()).hypos.single()
        assertEquals(35.0, (hypo.endMs - hypo.startMs) / MIN.toDouble())
    }

    private fun detect(readings: List<ReportGlucose>, announcements: List<ReportAnnouncement> = emptyList()) =
        EpisodeDetector.detect(bounds.startMs, bounds.endMs, paris, readings, announcements)

    private fun curve(from: Long, values: List<Double>) = values.mapIndexed { i, v -> ReportGlucose(from + i * 5 * MIN, v) }

    private companion object {

        const val MIN = 60_000L
    }
}
