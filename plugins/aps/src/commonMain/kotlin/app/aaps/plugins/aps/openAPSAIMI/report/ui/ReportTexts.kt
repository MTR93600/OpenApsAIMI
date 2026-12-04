package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.report.EpisodeDetector
import app.aaps.plugins.aps.openAPSAIMI.report.Highlight
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealthKind
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import kotlinx.datetime.LocalDate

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
 */
class ReportFormat(
    val glucose: (Double) -> String,
    val glucoseWithUnit: (Double) -> String,
    val glucoseUnit: String,
    val date: (LocalDate) -> String,
    val dateTime: (Long) -> String,
    val dayStartMs: (LocalDate) -> Long
)

/** The texts of the report that are picked by kind. Pure, so a test can check that every kind has its text. */
object ReportTexts {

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
     * function stays free of Compose.
     */
    fun highlight(highlight: Highlight, format: ReportFormat, hourText: (Int) -> String): TextRef = when (highlight) {
        is Highlight.HypoWindow               -> ApsStrings.aimi_report_highlight_hypo_window
            .withArgs(highlight.count, highlight.total, hourText(highlight.startHour), hourText(highlight.endHour))

        is Highlight.HyperWindow              -> ApsStrings.aimi_report_highlight_hyper_window
            .withArgs(highlight.count, highlight.total, hourText(highlight.startHour), hourText(highlight.endHour))

        is Highlight.SevereHypos              -> ApsStrings.aimi_report_highlight_severe_hypos
            .withArgs(highlight.count, highlight.total, format.glucoseWithUnit(EpisodeDetector.SEVERE_HYPO_MGDL))

        is Highlight.ReboundsAfterHypo        -> ApsStrings.aimi_report_highlight_rebounds
            .withArgs(highlight.count, highlight.total, format.glucoseWithUnit(EpisodeDetector.REBOUND_MGDL))

        is Highlight.SlowRecoveries           -> ApsStrings.aimi_report_highlight_slow_recoveries
            .withArgs(highlight.count, highlight.total, format.glucoseWithUnit(EpisodeDetector.RECOVERED_MGDL))

        is Highlight.RisesWithoutAnnouncement -> ApsStrings.aimi_report_highlight_rises_without_announcement
            .withArgs(highlight.count, highlight.total)

        is Highlight.LateAnnouncements        -> ApsStrings.aimi_report_highlight_late_announcements
            .withArgs(highlight.count, highlight.total, highlight.medianDelayMinutes)
    }
}
