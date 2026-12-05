package app.aaps.plugins.aps.openAPSAIMI.report

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReportHighlightsTest {

    @Test
    fun nothingToSay_whenThereAreNoEpisodes() {
        assertTrue(ReportHighlights.of(listOf(DayEpisodes(), DayEpisodes()), announcementsComplete = true).isEmpty())
    }

    @Test
    fun hypoWindow_isFoundAcrossMidnight_andOrderIsByImportance() {
        // 4 of 6 hypos start between 23h and 02h; two are followed by a rebound
        val hypos = listOf(23, 0, 1).map { hypo(it) } + hypo(1, reboundPeak = 270.0) + hypo(14) + hypo(3, severe = true, reboundPeak = 280.0)
        val result = ReportHighlights.of(listOf(DayEpisodes(hypos = hypos)), announcementsComplete = true)
        assertEquals(
            listOf(
                Highlight.SevereHypos(1, 6),
                Highlight.HypoWindow(startHour = 23, endHour = 2, count = 4, total = 6),
                Highlight.ReboundsAfterHypo(2, 6)
            ),
            result
        )
    }

    @Test
    fun oneCaseIsNotWorthALine() {
        val hypos = listOf(hypo(5, reboundPeak = 280.0), hypo(12), hypo(18))
        assertTrue(ReportHighlights.of(listOf(DayEpisodes(hypos = hypos)), announcementsComplete = true).isEmpty())
    }

    @Test
    fun hypoWindow_needsHalfOfTheHypos_andAtLeastFour() {
        val spread = listOf(1, 1, 1, 5, 9, 13, 17, 21).map { hypo(it) }
        assertTrue(ReportHighlights.of(listOf(DayEpisodes(hypos = spread)), true).none { it is Highlight.HypoWindow })
        val three = listOf(1, 1, 2).map { hypo(it) }
        assertTrue(ReportHighlights.of(listOf(DayEpisodes(hypos = three)), true).none { it is Highlight.HypoWindow })
    }

    @Test
    fun hypoWindow_tieGoesToTheEarliestHour() {
        val hypos = listOf(2, 3, 4, 4, 10, 11, 12, 12).map { hypo(it) }
        val window = ReportHighlights.of(listOf(DayEpisodes(hypos = hypos)), true).filterIsInstance<Highlight.HypoWindow>()
        assertEquals(listOf(Highlight.HypoWindow(2, 5, 4, 8)), window)
    }

    @Test
    fun meals_withoutAnnouncementAndLate_overTwoDays() {
        val rises = listOf(
            rise(RiseEpisode.Announcement.NONE, null),
            rise(RiseEpisode.Announcement.NONE, null),
            rise(RiseEpisode.Announcement.LATE, 20.0),
            rise(RiseEpisode.Announcement.LATE, 40.0),
            rise(RiseEpisode.Announcement.ON_TIME, -5.0),
            // the way out of a hypo: not a meal, counted nowhere
            rise(RiseEpisode.Announcement.NONE, null, afterHypo = true)
        )
        val days = listOf(DayEpisodes(rises = rises.take(3)), DayEpisodes(rises = rises.drop(3)))
        val result = ReportHighlights.of(days, announcementsComplete = true)
        assertEquals(
            listOf(Highlight.RisesWithoutAnnouncement(2, 5), Highlight.LateAnnouncements(count = 2, total = 5, medianDelayMinutes = 30.0)),
            result
        )
    }

    @Test
    fun meals_areLeftOut_untilMealModesArePassedIn() {
        val rises = List(4) { rise(RiseEpisode.Announcement.NONE, null) }
        assertTrue(ReportHighlights.of(listOf(DayEpisodes(rises = rises)), announcementsComplete = false).isEmpty())
    }

    @Test
    fun meals_needThreeRises() {
        val rises = List(2) { rise(RiseEpisode.Announcement.NONE, null) }
        assertTrue(ReportHighlights.of(listOf(DayEpisodes(rises = rises)), announcementsComplete = true).isEmpty())
    }

    @Test
    fun peakWindow_countsHyposInThePeakHourAndTheHourAfter() {
        // Peak hour 20: hypos at 20 and 21 count, 22 and 19 do not.
        val hypos = listOf(20, 21, 21, 22, 19, 8, 13, 3, 16).map { hypo(it) }
        val result = ReportHighlights.of(listOf(DayEpisodes(hypos = hypos)), true, hypoPeakHour = 20).filterIsInstance<Highlight.HypoPeakWindow>()
        assertEquals(listOf(Highlight.HypoPeakWindow(startHour = 20, endHour = 22, count = 3, total = 9)), result)
    }

    @Test
    fun peakWindow_goesRoundMidnight() {
        val hypos = listOf(23, 0, 5).map { hypo(it) }
        val result = ReportHighlights.of(listOf(DayEpisodes(hypos = hypos)), true, hypoPeakHour = 23).filterIsInstance<Highlight.HypoPeakWindow>()
        assertEquals(listOf(Highlight.HypoPeakWindow(startHour = 23, endHour = 1, count = 2, total = 3)), result)
    }

    @Test
    fun peakWindow_isNotShownUnderTwoHypos() {
        val hypos = listOf(20, 3, 8, 13).map { hypo(it) }
        assertTrue(ReportHighlights.of(listOf(DayEpisodes(hypos = hypos)), true, hypoPeakHour = 20).none { it is Highlight.HypoPeakWindow })
        // No peak hour: no line either.
        assertTrue(ReportHighlights.of(listOf(DayEpisodes(hypos = listOf(20, 20, 21).map { hypo(it) })), true).none { it is Highlight.HypoPeakWindow })
    }

    @Test
    fun peakWindow_endHourAndCount() {
        assertEquals(22, ReportHighlights.peakWindowEndHour(20))
        assertEquals(0, ReportHighlights.peakWindowEndHour(22))
        assertEquals(2, ReportHighlights.hyposInPeakWindow(listOf(22, 23, 0).map { hypo(it) }, 22))
    }

    private fun hypo(hour: Int, severe: Boolean = false, reboundPeak: Double? = 120.0) =
        HypoEpisode(0L, 0L, hour, 60.0, severe, reboundPeak, recoveryMinutes = 10.0, afterDataMinutes = 180.0)

    private fun rise(announcement: RiseEpisode.Announcement, delay: Double?, afterHypo: Boolean = false) =
        RiseEpisode(0L, 0L, 12, 100.0, 200.0, afterHypo, announcement, delay)
}
