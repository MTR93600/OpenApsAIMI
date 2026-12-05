package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.utils.glucosestats.GlucoseHourSummary
import app.aaps.core.utils.glucosestats.GlucoseSummary
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CyclePhase
import app.aaps.plugins.aps.openAPSAIMI.wcycle.VerneuilStatus

/**
 * One fact of the report that helps to read it, without AI. It holds numbers only: the screen and the PDF turn it into
 * a sentence from a string resource, in the language of the phone. So no text is built here.
 */
sealed interface Highlight {

    /** At least [ReportHighlights.WINDOW_MIN_SHARE] of the hypos start in the same [ReportHighlights.WINDOW_HOURS] hours. */
    data class HypoWindow(val startHour: Int, val endHour: Int, val count: Int, val total: Int) : Highlight

    /**
     * [count] of the [total] hypos start in the hour with the most time below 70 mg/dL ([startHour]) or in the hour
     * after it. The window ends at [endHour], two hours after [startHour]. See [ReportHighlights.hypoRiskPeak].
     */
    data class HypoPeakWindow(val startHour: Int, val endHour: Int, val count: Int, val total: Int) : Highlight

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

    /**
     * [count] of the [total] hypos with known steps came after at least [ReportBodyFacts.HIGH_STEPS_MIN] steps in the
     * [ReportBodyFacts.HIGH_STEPS_WINDOW_MINUTES] before. See [ReportBodyFacts.highlights].
     */
    data class HyposAfterHighSteps(val count: Int, val total: Int) : Highlight

    /** The day after a short night against the day after a normal night: time in range in per cent, hypos per day. */
    data class AfterShortNights(
        val shortInRangePercent: Double,
        val shortHyposPerDay: Double,
        val normalInRangePercent: Double,
        val normalHyposPerDay: Double
    ) : Highlight

    /** [count] of the [total] hours of declared stress were above 180 mg/dL, against [otherPercent] of the other hours. */
    data class HighDuringDeclaredStress(val count: Int, val total: Int, val percent: Double, val otherPercent: Double) : Highlight

    /** [count] of the [total] checked hours above 180 mg/dL match the rule of a "possible stress". Never "stress". */
    data class PossibleStress(val count: Int, val total: Int) : Highlight

    /**
     * The time in range of the phase [lowPhase] is at least [ReportConditionFacts.AID_IN_RANGE_POINTS] points under the
     * one of [highPhase]. Each rests on its own number of valid days. See [ReportConditionFacts.highlights].
     */
    data class CyclePhaseInRange(
        val lowPhase: CyclePhase,
        val lowPercent: Double,
        val lowDays: Int,
        val highPhase: CyclePhase,
        val highPercent: Double,
        val highDays: Int
    ) : Highlight

    /** The phase [morePhase] has clearly more hypos per day than [lessPhase]. */
    data class CyclePhaseHypos(val morePhase: CyclePhase, val morePerDay: Double, val lessPhase: CyclePhase, val lessPerDay: Double) : Highlight

    /** The loop gave clearly more insulin per day in the phase [morePhase] than in [lessPhase]. */
    data class CyclePhaseInsulin(val morePhase: CyclePhase, val moreUnits: Double, val lessPhase: CyclePhase, val lessUnits: Double) : Highlight

    /** The time in range on the days with the hidradenitis status [status], against the days with no hidradenitis. */
    data class InflammationInRange(val status: VerneuilStatus, val percent: Double, val days: Int, val nonePercent: Double, val noneDays: Int) : Highlight
}

/** True for the reading aids about the cycle and the conditions: they reach the AI only with the separate option. */
val Highlight.isCycleOrCondition: Boolean
    get() = this is Highlight.CyclePhaseInRange || this is Highlight.CyclePhaseHypos || this is Highlight.CyclePhaseInsulin ||
        this is Highlight.InflammationInRange

/**
 * Picks the facts worth one line each, most important first: severe hypos, then the hypo hours (the busiest window,
 * then the hypos that start around the peak hypo-risk hour), then what happens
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

    /** The peak hypo-risk window is the peak hour and the hour after it. */
    const val PEAK_WINDOW_HOURS = 2

    /** The peak window fact needs at least this many hypos starting in it. */
    const val PEAK_WINDOW_MIN_COUNT = 2

    /**
     * @param hypoPeakHour the peak hypo-risk hour ([hypoRiskPeak]), or null when there is none
     * @param announcementsComplete true only when meal modes are part of the announcements. Many AIMI users announce
     * a meal with a meal mode and no carbs, so without them nearly every meal would look unannounced, and the two meal
     * facts are left out.
     */
    fun of(days: List<DayEpisodes>, announcementsComplete: Boolean, hypoPeakHour: Int? = null): List<Highlight> {
        val hypos = days.flatMap { it.hypos }
        val hypers = days.flatMap { it.hypers }
        val mealRises = days.flatMap { it.rises }.filterNot { it.afterHypo }
        return buildList {
            hypos.count { it.severe }.takeIf { it > 0 }?.let { add(Highlight.SevereHypos(it, hypos.size)) }
            busiestWindow(hypos)?.let { (start, count) -> add(Highlight.HypoWindow(start, endHourOf(start), count, hypos.size)) }
            hypoPeakHour?.let { peak ->
                hyposInPeakWindow(hypos, peak).takeIf { it >= PEAK_WINDOW_MIN_COUNT }
                    ?.let { add(Highlight.HypoPeakWindow(peak, peakWindowEndHour(peak), it, hypos.size)) }
            }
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
     * The hour with the most time below 70 mg/dL, as the hypo risk card shows it, or null when no hour has any. On a
     * tie the earliest hour wins. The screen, the PDF, the reading aids and the AI input all use this one rule.
     */
    fun hypoRiskPeak(glucose: GlucoseSummary?): GlucoseHourSummary? =
        glucose?.hourly?.maxByOrNull { it.belowPercent }?.takeIf { it.belowPercent > 0.0 }

    /** How many of [hypos] start in the peak hour [peakHour] or in the hour after it. */
    fun hyposInPeakWindow(hypos: List<HypoEpisode>, peakHour: Int): Int =
        hypos.count { (it.startHour - peakHour + 24) % 24 < PEAK_WINDOW_HOURS }

    /** The hour the peak window ends, as shown: a peak at 20 gives the window 20:00 to 22:00. */
    fun peakWindowEndHour(peakHour: Int): Int = (peakHour + PEAK_WINDOW_HOURS) % 24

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
