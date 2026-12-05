package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.report.EpisodeDetector
import app.aaps.plugins.aps.openAPSAIMI.report.Highlight
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealthKind
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import kotlinx.datetime.LocalDate
import kotlin.math.abs
import kotlin.math.round

/**
 * How the report shows values that depend on the phone and the user: glucose in the user's unit, dates and times in
 * the phone's format. Given by the plugin, so the screen and the texts can be tested with plain lambdas.
 *
 * @param glucose a glucose value in mg/dL, as a number in the user's unit, with no unit
 * @param glucoseWithUnit a glucose value or a glucose difference in mg/dL, in the user's unit, with the unit
 * @param glucoseUnit the name of the user's glucose unit
 * @param date a day, as a date
 * @param dateTime a time in ms, as a date and a time
 * @param dayStartMs the time in ms where a day starts, in the phone's time zone
 * @param otherGlucose a glucose value in mg/dL, as a number in the other unit (mmol/L for a mg/dL user), with no unit.
 * Null where the other unit is not known: the screen then shows the user's unit only.
 * @param otherGlucoseUnit the name of the other unit
 */
class ReportFormat(
    val glucose: (Double) -> String,
    val glucoseWithUnit: (Double) -> String,
    val glucoseUnit: String,
    val date: (LocalDate) -> String,
    val dateTime: (Long) -> String,
    val dayStartMs: (LocalDate) -> Long,
    val otherGlucose: ((Double) -> String)? = null,
    val otherGlucoseUnit: String = "",
)

/** The rules the screen and the PDF share, so both show the same thing for the same numbers. */
object ReportRules {

    /** Below this CGM coverage the report warns that the numbers may not show the whole picture. */
    const val LOW_COVERAGE = 0.5

    /** A change smaller than this, in per cent points, is shown as "same": the report shows one decimal. */
    const val SAME_POINTS = 0.05

    /** A change of the mean smaller than this, in mg/dL, is shown as "same". */
    const val SAME_MGDL = 1.0

    const val DAYS_PER_WEEK = 7.0

    /** The consensus band limits, in mg/dL, the same for every user. */
    const val VERY_HIGH_MGDL = 250.0
    const val HIGH_MGDL = 180.0
    const val LOW_MGDL = 70.0
    const val VERY_LOW_MGDL = 54.0

    /**
     * The consensus targets for the time in each band, in per cent: more than 70 % in range, less than 25 % high, less
     * than 5 % very high, less than 4 % low (the low and the very low time together), less than 1 % very low.
     */
    const val TARGET_IN_RANGE_MIN_PERCENT = 70
    const val TARGET_HIGH_MAX_PERCENT = 25
    const val TARGET_VERY_HIGH_MAX_PERCENT = 5
    const val TARGET_BELOW_MAX_PERCENT = 4
    const val TARGET_VERY_LOW_MAX_PERCENT = 1

    /** The five consensus bands, from the highest to the lowest as the consensus shows them. */
    val BANDS_HIGH_TO_LOW: List<GlucoseBand> = listOf(GlucoseBand.VERY_HIGH, GlucoseBand.HIGH, GlucoseBand.IN_RANGE, GlucoseBand.LOW, GlucoseBand.VERY_LOW)

    /** A CV at or below this, in per cent, is seen as stable (consensus). */
    const val CV_STABLE_MAX_PERCENT = 36

    /** An LBGI below this is a low risk of hypo. */
    const val LBGI_LOW_BELOW = 1.1

    /**
     * True when the CV is stable. Compared at one decimal, as the report shows it, so a CV shown as "36.0 %" is never
     * called not stable.
     */
    fun isCvStable(cvPercent: Double): Boolean = oneDecimal(cvPercent) <= CV_STABLE_MAX_PERCENT

    /** True when the LBGI shows a low risk of hypo. Compared at one decimal, as the report shows it. */
    fun isLbgiLow(lbgi: Double): Boolean = oneDecimal(lbgi) < LBGI_LOW_BELOW

    /** True when the time in range meets the consensus target. Compared at one decimal, as the report shows it. */
    fun meetsInRangeTarget(inRangePercent: Double): Boolean = oneDecimal(inRangePercent) >= TARGET_IN_RANGE_MIN_PERCENT

    private fun oneDecimal(value: Double): Double = round(value * 10.0) / 10.0

    /** How [current] compares with [previous]: changes smaller than [same] are [ReportChange.SAME]. */
    fun change(current: Double, previous: Double, same: Double): ReportChange {
        val change = current - previous
        return when {
            abs(change) < same -> ReportChange.SAME
            change > 0.0       -> ReportChange.MORE
            else               -> ReportChange.LESS
        }
    }

    /**
     * Whether [change] is good news. The rule is kept simple on purpose: for time in range a rise is better, for the
     * mean, the GMI, the CV and the time below range a fall is better ([higherIsBetter] false). A mean that falls is
     * counted as better even when it is already low: the time below range shows that risk next to it.
     */
    fun verdict(change: ReportChange, higherIsBetter: Boolean): ReportVerdict = when (change) {
        ReportChange.SAME -> ReportVerdict.SAME
        ReportChange.MORE -> if (higherIsBetter) ReportVerdict.BETTER else ReportVerdict.WORSE
        ReportChange.LESS -> if (higherIsBetter) ReportVerdict.WORSE else ReportVerdict.BETTER
    }
}

/** A value against the period before. */
enum class ReportChange { SAME, MORE, LESS }

/** Whether a change against the period before is good news, bad news, or no change. */
enum class ReportVerdict { BETTER, WORSE, SAME }

/** The texts of the report that are picked by kind. Pure, so a test can check that every kind has its text. */
object ReportTexts {

    /** The words explained at the end of the report, in the order they are shown. */
    val LEGEND: List<TextRef> = listOf(
        ApsStrings.aimi_report_legend_tir,
        ApsStrings.aimi_report_legend_gmi,
        ApsStrings.aimi_report_legend_cv,
        ApsStrings.aimi_report_legend_lbgi,
        ApsStrings.aimi_report_legend_agp,
        ApsStrings.aimi_report_legend_smb,
        ApsStrings.aimi_report_legend_uam,
        ApsStrings.aimi_report_legend_prebolus,
        ApsStrings.aimi_report_legend_basal_profile,
        ApsStrings.aimi_report_legend_high_temp,
        ApsStrings.aimi_report_legend_hypo,
        ApsStrings.aimi_report_legend_severe_hypo,
        ApsStrings.aimi_report_legend_hyper,
        ApsStrings.aimi_report_legend_rise,
        ApsStrings.aimi_report_legend_counts,
    )

    /** The name of a consensus band with its limits, in the user's unit. */
    fun band(band: GlucoseBand, format: ReportFormat): TextRef = when (band) {
        GlucoseBand.VERY_HIGH -> ApsStrings.aimi_report_band_very_high.withArgs(format.glucose(ReportRules.VERY_HIGH_MGDL))
        GlucoseBand.HIGH      -> ApsStrings.aimi_report_band_high.withArgs(format.glucose(ReportRules.HIGH_MGDL), format.glucose(ReportRules.VERY_HIGH_MGDL))
        GlucoseBand.IN_RANGE  -> ApsStrings.aimi_report_band_in_range.withArgs(format.glucose(ReportRules.LOW_MGDL), format.glucose(ReportRules.HIGH_MGDL))
        GlucoseBand.LOW       -> ApsStrings.aimi_report_band_low.withArgs(format.glucose(ReportRules.VERY_LOW_MGDL), format.glucose(ReportRules.LOW_MGDL))
        GlucoseBand.VERY_LOW  -> ApsStrings.aimi_report_band_very_low.withArgs(format.glucose(ReportRules.VERY_LOW_MGDL))
    }

    /** The consensus target of the time in [band], see [ReportRules.TARGET_IN_RANGE_MIN_PERCENT]. */
    fun consensusTarget(band: GlucoseBand): TextRef = when (band) {
        GlucoseBand.VERY_HIGH -> ApsStrings.aimi_report_pdf_target_less.withArgs(ReportRules.TARGET_VERY_HIGH_MAX_PERCENT)
        GlucoseBand.HIGH      -> ApsStrings.aimi_report_pdf_target_less.withArgs(ReportRules.TARGET_HIGH_MAX_PERCENT)
        GlucoseBand.IN_RANGE  -> ApsStrings.aimi_report_pdf_target_more.withArgs(ReportRules.TARGET_IN_RANGE_MIN_PERCENT)
        GlucoseBand.LOW       -> ApsStrings.aimi_report_pdf_target_less_with_very_low.withArgs(ReportRules.TARGET_BELOW_MAX_PERCENT)
        GlucoseBand.VERY_LOW  -> ApsStrings.aimi_report_pdf_target_less.withArgs(ReportRules.TARGET_VERY_LOW_MAX_PERCENT)
    }

    /** The line under the CV: whether it is stable, with the limit. */
    fun cvNote(cvPercent: Double): TextRef =
        (if (ReportRules.isCvStable(cvPercent)) ApsStrings.aimi_report_cv_stable else ApsStrings.aimi_report_cv_not_stable)
            .withArgs(ReportRules.CV_STABLE_MAX_PERCENT)

    /** The line under the LBGI: whether the risk of hypo is low, with the limit. */
    fun lbgiNote(lbgi: Double): TextRef =
        (if (ReportRules.isLbgiLow(lbgi)) ApsStrings.aimi_report_lbgi_low else ApsStrings.aimi_report_lbgi_not_low)
            .withArgs(ReportRules.LBGI_LOW_BELOW)

    fun period(period: ReportPeriod): TextRef = when (period) {
        ReportPeriod.WEEK_1   -> ApsStrings.aimi_report_period_week_1
        ReportPeriod.WEEKS_2  -> ApsStrings.aimi_report_period_weeks_2
        ReportPeriod.WEEKS_4  -> ApsStrings.aimi_report_period_weeks_4
        ReportPeriod.MONTHS_2 -> ApsStrings.aimi_report_period_months_2
        ReportPeriod.MONTHS_3 -> ApsStrings.aimi_report_period_months_3
    }

    /**
     * The name of a problem kind. Null for [ReportHealthKind.TICK]: it is the base the problems are counted against,
     * never a problem itself (`ReportEngine` leaves it out of [app.aaps.plugins.aps.openAPSAIMI.report.ReportHealth.problems]).
     */
    fun healthKind(kind: ReportHealthKind): TextRef? = when (kind) {
        ReportHealthKind.TICK              -> null
        ReportHealthKind.UAM_MODEL_MISSING -> ApsStrings.aimi_report_health_uam_model_missing
        ReportHealthKind.WCYCLE_CSV_FAIL   -> ApsStrings.aimi_report_health_wcycle_csv_fail
        ReportHealthKind.PHYSIO_NO_DATA    -> ApsStrings.aimi_report_health_physio_no_data
        ReportHealthKind.TICK_ABORTED      -> ApsStrings.aimi_report_health_tick_aborted
    }

    /**
     * True when [kind] is shown as a count only. A tick that stopped is not one of the counted ticks, and the physio
     * check runs on its own rhythm: a share of the ticks would mean nothing for them.
     */
    fun isCountOnly(kind: ReportHealthKind): Boolean = when (kind) {
        ReportHealthKind.TICK_ABORTED, ReportHealthKind.PHYSIO_NO_DATA                       -> true
        ReportHealthKind.TICK, ReportHealthKind.UAM_MODEL_MISSING, ReportHealthKind.WCYCLE_CSV_FAIL -> false
    }

    /** An hour of the day as shown in the report: 6 is "06:00". */
    fun hour(hour: Int): TextRef = ApsStrings.aimi_report_hour.withArgs(hour)

    /**
     * The sentence of [highlight], with its arguments. [hourText] gives the text of an hour (see [hour]), so this
     * function stays free of Compose. A count of one has its own sentence, because some languages (French) need the
     * singular there: "1 hypo sur 9", not "1 hypos sur 9".
     */
    fun highlight(highlight: Highlight, format: ReportFormat, hourText: (Int) -> String): TextRef = when (highlight) {
        is Highlight.HypoWindow               ->
            (if (highlight.count == 1) ApsStrings.aimi_report_highlight_hypo_window_one else ApsStrings.aimi_report_highlight_hypo_window)
                .withArgs(highlight.count, highlight.total, hourText(highlight.startHour), hourText(highlight.endHour))

        // Only shown from 2 hypos on (ReportHighlights.PEAK_WINDOW_MIN_COUNT), so it needs no singular sentence.
        is Highlight.HypoPeakWindow           -> ApsStrings.aimi_report_highlight_hypo_peak_window
            .withArgs(highlight.count, highlight.total, hourText(highlight.startHour), hourText(highlight.endHour))

        is Highlight.HyperWindow              ->
            (if (highlight.count == 1) ApsStrings.aimi_report_highlight_hyper_window_one else ApsStrings.aimi_report_highlight_hyper_window)
                .withArgs(highlight.count, highlight.total, hourText(highlight.startHour), hourText(highlight.endHour))

        is Highlight.SevereHypos              ->
            (if (highlight.count == 1) ApsStrings.aimi_report_highlight_severe_hypos_one else ApsStrings.aimi_report_highlight_severe_hypos)
                .withArgs(highlight.count, highlight.total, format.glucoseWithUnit(EpisodeDetector.SEVERE_HYPO_MGDL))

        is Highlight.ReboundsAfterHypo        ->
            (if (highlight.count == 1) ApsStrings.aimi_report_highlight_rebounds_one else ApsStrings.aimi_report_highlight_rebounds)
                .withArgs(highlight.count, highlight.total, format.glucoseWithUnit(EpisodeDetector.REBOUND_MGDL))

        is Highlight.SlowRecoveries           ->
            (if (highlight.count == 1) ApsStrings.aimi_report_highlight_slow_recoveries_one else ApsStrings.aimi_report_highlight_slow_recoveries)
                .withArgs(highlight.count, highlight.total, format.glucoseWithUnit(EpisodeDetector.RECOVERED_MGDL))

        is Highlight.RisesWithoutAnnouncement ->
            (if (highlight.count == 1) ApsStrings.aimi_report_highlight_rises_without_announcement_one else ApsStrings.aimi_report_highlight_rises_without_announcement)
                .withArgs(highlight.count, highlight.total)

        is Highlight.LateAnnouncements        ->
            (if (highlight.count == 1) ApsStrings.aimi_report_highlight_late_announcements_one else ApsStrings.aimi_report_highlight_late_announcements)
                .withArgs(highlight.count, highlight.total, highlight.medianDelayMinutes)
    }
}
