package app.aaps.plugins.aps.openAPSAIMI.report

/**
 * One fact of the report that helps to read it, without AI. It holds numbers only: the screen and the PDF turn it into
 * a sentence from a string resource, in the language of the phone. So no text is built here.
 */
sealed interface Highlight {

    /** At least [ReportHighlights.WINDOW_MIN_SHARE] of the hypos start in the same [ReportHighlights.WINDOW_HOURS] hours. */
    data class HypoWindow(val startHour: Int, val endHour: Int, val count: Int, val total: Int) : Highlight

    /** Same for hypers. */
    data class HyperWindow(val startHour: Int, val endHour: Int, val count: Int, val total: Int) : Highlight

    /** Hypos with at least 15 minutes in a row below 54 mg/dL. */
    data class SevereHypos(val count: Int, val total: Int) : Highlight

    /** Hypos followed by glucose above 250 mg/dL within 3 hours. */
    data class ReboundsAfterHypo(val count: Int, val total: Int) : Highlight

    /** Hypos after which glucose stayed under 100 mg/dL for more than 45 minutes. */
    data class SlowRecoveries(val count: Int, val total: Int) : Highlight

    /**
     * Rises with no carbs, user bolus or meal mode around them. Not always a meal: stress or a failed site also make
     * a rise. Rises on the way out of a hypo are not counted, in [count] nor in [total].
     */
    data class RisesWithoutAnnouncement(val count: Int, val total: Int) : Highlight

    /** Rises announced later than 10 minutes after they started. Same rises as [RisesWithoutAnnouncement]. */
    data class LateAnnouncements(val count: Int, val total: Int, val medianDelayMinutes: Double) : Highlight
}

/**
 * Picks the facts worth one line each, most important first: severe hypos, then the hypo hours, then what happens
 * after a hypo, then meals, then the hyper hours. Each fact needs enough cases, so a report does not fill with lines
 * like "1 of 12".
 */
object ReportHighlights {

    /** Width of the time window that is searched for repeated episodes. */
    const val WINDOW_HOURS = 3

    /** A window is shown when it holds at least this share of the episodes ... */
    const val WINDOW_MIN_SHARE = 0.5

    /** ... and at least this many of them. 3 hours are 1/8 of the day, so 3 of 5 in one window can be chance. */
    const val WINDOW_MIN_COUNT = 4

    /** Rebounds, slow recoveries, rises without announcement and late announcements need at least this many cases. */
    const val MIN_COUNT = 2

    /** Below this many rises, a share of rises says nothing. */
    const val RISES_MIN_COUNT = 3

    /**
     * @param announcementsComplete true only when meal modes are part of the announcements. Many AIMI users announce
     * a meal with a meal mode and no carbs, so without them nearly every meal would look unannounced, and the two meal
     * facts are left out.
     */
    fun of(days: List<DayEpisodes>, announcementsComplete: Boolean): List<Highlight> {
        val hypos = days.flatMap { it.hypos }
        val hypers = days.flatMap { it.hypers }
        val mealRises = days.flatMap { it.rises }.filterNot { it.afterHypo }
        return buildList {
            hypos.count { it.severe }.takeIf { it > 0 }?.let { add(Highlight.SevereHypos(it, hypos.size)) }
            busiestWindow(hypos)?.let { (start, count) -> add(Highlight.HypoWindow(start, endHourOf(start), count, hypos.size)) }
            hypos.count { it.rebound }.takeIf { it >= MIN_COUNT }?.let { add(Highlight.ReboundsAfterHypo(it, hypos.size)) }
            hypos.count { it.slowRecovery }.takeIf { it >= MIN_COUNT }?.let { add(Highlight.SlowRecoveries(it, hypos.size)) }
            if (announcementsComplete && mealRises.size >= RISES_MIN_COUNT) {
                mealRises.count { it.announcement == RiseEpisode.Announcement.NONE }.takeIf { it >= MIN_COUNT }
                    ?.let { add(Highlight.RisesWithoutAnnouncement(it, mealRises.size)) }
                val late = mealRises.filter { it.announcement == RiseEpisode.Announcement.LATE }.mapNotNull { it.delayMinutes }
                if (late.size >= MIN_COUNT) add(Highlight.LateAnnouncements(late.size, mealRises.size, median(late)))
            }
            busiestWindow(hypers)?.let { (start, count) -> add(Highlight.HyperWindow(start, endHourOf(start), count, hypers.size)) }
        }
    }

    /**
     * The [WINDOW_HOURS]-hour window, going round midnight, that holds the most episode starts. Returns its first hour
     * and its count, or null when it does not pass [WINDOW_MIN_COUNT] and [WINDOW_MIN_SHARE]. On a tie the earliest
     * hour wins, so the answer does not depend on the order of the input.
     */
    private fun busiestWindow(episodes: List<Episode>): Pair<Int, Int>? {
        if (episodes.isEmpty()) return null
        val perHour = IntArray(24)
        episodes.forEach { perHour[it.startHour]++ }
        val (start, count) = (0 until 24)
            .map { start -> start to (0 until WINDOW_HOURS).sumOf { perHour[(start + it) % 24] } }
            .maxWith(compareBy<Pair<Int, Int>> { it.second }.thenByDescending { it.first })
        val passes = count >= WINDOW_MIN_COUNT && count >= episodes.size * WINDOW_MIN_SHARE
        return if (passes) start to count else null
    }

    /** The hour the window ends, as shown: a window starting at 2 ends at 5. */
    private fun endHourOf(startHour: Int): Int = (startHour + WINDOW_HOURS) % 24

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }
}
