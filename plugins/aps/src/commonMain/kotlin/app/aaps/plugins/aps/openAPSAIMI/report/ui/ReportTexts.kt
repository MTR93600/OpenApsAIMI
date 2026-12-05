package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.physio.thyroid.ThyroidStatus as ThyroidModuleStatus
import app.aaps.plugins.aps.openAPSAIMI.report.BodyDayResult
import app.aaps.plugins.aps.openAPSAIMI.report.DayHormonal
import app.aaps.plugins.aps.openAPSAIMI.report.EpisodeDetector
import app.aaps.plugins.aps.openAPSAIMI.report.Highlight
import app.aaps.plugins.aps.openAPSAIMI.report.ReportBody
import app.aaps.plugins.aps.openAPSAIMI.report.ReportBodyFacts
import app.aaps.plugins.aps.openAPSAIMI.report.ReportConditionFacts
import app.aaps.plugins.aps.openAPSAIMI.report.ReportConditions
import app.aaps.plugins.aps.openAPSAIMI.report.ReportCycle
import app.aaps.plugins.aps.openAPSAIMI.report.ReportGroupStats
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealthKind
import app.aaps.plugins.aps.openAPSAIMI.report.ReportMlReason
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CyclePhase
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CycleTrackingMode
import app.aaps.plugins.aps.openAPSAIMI.wcycle.ThyroidStatus
import app.aaps.plugins.aps.openAPSAIMI.wcycle.VerneuilStatus
import kotlinx.datetime.LocalDate
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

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

/**
 * One group of the "Lifestyle and body" section ([ReportTexts.bodyGroups]): a subtitle and its lines. The screen and
 * the PDF draw the same groups, so both show the same facts with the same rules.
 */
class ReportBodyGroup(val title: TextRef, val lines: List<ReportBodyLine>)

/** One line of a [ReportBodyGroup]. */
sealed interface ReportBodyLine {

    /** A label and its value. */
    data class Row(val label: TextRef, val value: TextRef) : ReportBodyLine

    /** A small line: how much data the fact rests on. */
    data class Coverage(val text: TextRef) : ReportBodyLine

    /** A sentence in the normal text size. */
    data class Text(val text: TextRef) : ReportBodyLine

    /** A small table: the column names, then one list of cells per row, each as long as [header]. */
    data class Table(val header: List<TextRef>, val rows: List<List<TextRef>>) : ReportBodyLine
}

/** The texts of the report that are picked by kind. Pure, so a test can check that every kind has its text. */
object ReportTexts {

    /** The words explained at the end of the report, in the order they are shown, without the body words. */
    private val LEGEND: List<TextRef> = listOf(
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

    /**
     * The words explained at the end of the report, in the order they are shown, with the limits of the body facts.
     *
     * @param withCycle true when the report has the cycle section: its line is added only then
     */
    fun legend(format: ReportFormat, withCycle: Boolean = false): List<TextRef> = LEGEND + listOfNotNull(
        ApsStrings.aimi_report_legend_body_steps.withArgs(ReportBodyFacts.HIGH_STEPS_MIN, ReportBodyFacts.HIGH_STEPS_WINDOW_MINUTES, ReportBodyFacts.ACTIVE_DAY_MIN_STEPS),
        ApsStrings.aimi_report_legend_body_sleep.withArgs(ReportBodyFacts.SHORT_NIGHT_MAX_MINUTES / MINUTES_PER_HOUR),
        ApsStrings.aimi_report_legend_body_high_hour.withArgs(format.glucoseWithUnit(ReportRules.HIGH_MGDL), ReportBodyFacts.CONTEXT_HOUR_MIN_MINUTES),
        ApsStrings.aimi_report_legend_body_possible_stress.withArgs(
            format.glucoseWithUnit(ReportRules.HIGH_MGDL), ReportBodyFacts.POSSIBLE_STRESS_HR_ABOVE_RESTING_BPM, ReportBodyFacts.POSSIBLE_STRESS_MAX_STEPS
        ),
        ApsStrings.aimi_report_legend_body_min_count.withArgs(ReportBodyFacts.MIN_COUNT),
        if (withCycle) ApsStrings.aimi_report_legend_cycle else null,
    )

    private const val MINUTES_PER_HOUR = 60

    /**
     * The groups of the "Lifestyle and body" section: activity, sleep, stress and heart rate. Each fact shows how much
     * data it rests on, and "not enough data" in place of its value when that is under [ReportBodyFacts.MIN_COUNT].
     * Empty when [body] is null: nothing about the body is known.
     */
    fun bodyGroups(body: ReportBody?, format: ReportFormat): List<ReportBodyGroup> {
        if (body == null) return emptyList()
        val notEnough: TextRef = ApsStrings.aimi_report_body_not_enough
        val high = format.glucoseWithUnit(ReportRules.HIGH_MGDL)
        val steps = body.steps
        val hypos = body.hyposAfterSteps
        val activity = ReportBodyGroup(
            ApsStrings.aimi_report_body_activity,
            listOf(
                ReportBodyLine.Row(
                    ApsStrings.aimi_report_body_steps_per_day,
                    steps.meanPerDay?.takeIf { steps.enough }?.let { ApsStrings.aimi_report_count.withArgs(it.roundToInt()) } ?: notEnough
                ),
                ReportBodyLine.Row(
                    ApsStrings.aimi_report_body_active_days.withArgs(ReportBodyFacts.ACTIVE_DAY_MIN_STEPS),
                    if (steps.enough) ApsStrings.aimi_report_body_of.withArgs(steps.activeDays, steps.daysKnown) else notEnough
                ),
                ReportBodyLine.Coverage(ApsStrings.aimi_report_body_steps_known.withArgs(steps.daysKnown, body.days)),
                ReportBodyLine.Row(
                    ApsStrings.aimi_report_body_hypos_after_steps.withArgs(ReportBodyFacts.HIGH_STEPS_MIN, ReportBodyFacts.HIGH_STEPS_WINDOW_MINUTES),
                    if (hypos.enough) ApsStrings.aimi_report_body_of_percent.withArgs(hypos.afterHighSteps, hypos.known, hypos.percent) else notEnough
                ),
                ReportBodyLine.Coverage(ApsStrings.aimi_report_body_hypos_steps_known.withArgs(hypos.known, hypos.hypos)),
            )
        )
        val sleep = body.sleep
        val next = body.nextDay
        fun dayResult(result: BodyDayResult?): TextRef =
            result?.takeIf { next.enough }?.let { ApsStrings.aimi_report_body_day_result.withArgs(it.inRangePercent, it.hyposPerDay) } ?: notEnough
        val sleepGroup = ReportBodyGroup(
            ApsStrings.aimi_report_body_sleep,
            listOf(
                ReportBodyLine.Row(
                    ApsStrings.aimi_report_body_sleep_mean,
                    sleep.meanMinutesAsleep?.takeIf { sleep.enough }?.let { duration(it.roundToInt()) } ?: notEnough
                ),
                ReportBodyLine.Row(
                    ApsStrings.aimi_report_body_short_nights.withArgs(ReportBodyFacts.SHORT_NIGHT_MAX_MINUTES / MINUTES_PER_HOUR),
                    if (sleep.enough) ApsStrings.aimi_report_body_of.withArgs(sleep.shortNights, sleep.nightsKnown) else notEnough
                ),
                ReportBodyLine.Coverage(ApsStrings.aimi_report_body_nights_known.withArgs(sleep.nightsKnown, body.days)),
                ReportBodyLine.Row(ApsStrings.aimi_report_body_after_short, dayResult(next.afterShort)),
                ReportBodyLine.Row(ApsStrings.aimi_report_body_after_normal, dayResult(next.afterNormal)),
                ReportBodyLine.Coverage(ApsStrings.aimi_report_body_next_day_known.withArgs(next.shortNights, next.normalNights, ReportBodyFacts.MIN_COUNT)),
            )
        )
        val declared = body.declaredStress
        val possible = body.possibleStress
        val stress = ReportBodyGroup(
            ApsStrings.aimi_report_body_stress,
            listOf(
                ReportBodyLine.Row(
                    ApsStrings.aimi_report_body_stress_high.withArgs(high),
                    if (declared.enough) ApsStrings.aimi_report_body_of_percent.withArgs(declared.stressHoursHigh, declared.stressHours, declared.stressPercent) else notEnough
                ),
                ReportBodyLine.Row(
                    ApsStrings.aimi_report_body_other_high.withArgs(high),
                    if (declared.enough) ApsStrings.aimi_report_percent.withArgs(declared.otherPercent) else notEnough
                ),
                ReportBodyLine.Coverage(ApsStrings.aimi_report_body_stress_known.withArgs(declared.stressHours)),
                ReportBodyLine.Row(
                    ApsStrings.aimi_report_body_possible_stress.withArgs(high),
                    if (possible.enough) ApsStrings.aimi_report_body_of_percent.withArgs(possible.possible, possible.checked, possible.percent) else notEnough
                ),
                ReportBodyLine.Coverage(ApsStrings.aimi_report_body_possible_known.withArgs(high, possible.checked, possible.highHours)),
            )
        )
        return listOf(activity, sleepGroup, stress)
    }

    /**
     * The format arguments of [ref]. An argument can itself be a [TextRef] (the name of a phase inside a sentence):
     * the platform resolvers do not resolve such an argument, so the caller resolves it first, see [replaceArgs].
     */
    fun argsOf(ref: TextRef): List<Any?> = when (ref) {
        is TextRef.Named      -> ref.args
        is TextRef.AndroidRes -> ref.args
        is TextRef.Literal    -> emptyList()
    }

    /** [ref] with its arguments replaced by [args]. A [TextRef.Literal] has none and stays as it is. */
    fun replaceArgs(ref: TextRef, args: List<Any?>): TextRef = when (ref) {
        is TextRef.Named      -> ref.copy(args = args)
        is TextRef.AndroidRes -> ref.copy(args = args)
        is TextRef.Literal    -> ref
    }

    /** The text of [ref] with every [TextRef] argument resolved first, at any depth, with [text]. */
    fun resolve(ref: TextRef, text: (TextRef) -> String): String {
        val args = argsOf(ref)
        if (args.none { it is TextRef }) return text(ref)
        return text(replaceArgs(ref, args.map { if (it is TextRef) resolve(it, text) else it }))
    }

    /** A time in minutes as hours and minutes: 412 is "6 h 52 min", and 25 is "25 min" (no "0 h"). */
    fun duration(minutes: Int): TextRef =
        if (minutes in 0 until MINUTES_PER_HOUR) ApsStrings.aimi_report_pdf_minutes.withArgs(minutes)
        else ApsStrings.aimi_report_body_duration.withArgs(minutes / MINUTES_PER_HOUR, minutes % MINUTES_PER_HOUR)

    /** The words of a reason why an ML training run added no model. */
    fun mlReason(reason: ReportMlReason): TextRef = when (reason) {
        ReportMlReason.NOT_ENOUGH_DATA  -> ApsStrings.aimi_report_ml_reason_not_enough_data
        ReportMlReason.MODEL_REFUSED    -> ApsStrings.aimi_report_ml_reason_model_refused
        ReportMlReason.ALREADY_TRAINED  -> ApsStrings.aimi_report_ml_reason_already_trained
        ReportMlReason.REGISTRY_REFUSED -> ApsStrings.aimi_report_ml_reason_registry_refused
        ReportMlReason.TURNED_OFF       -> ApsStrings.aimi_report_ml_reason_turned_off
        ReportMlReason.LIBRARY_MISSING  -> ApsStrings.aimi_report_ml_reason_library_missing
        ReportMlReason.BUSY             -> ApsStrings.aimi_report_ml_reason_busy
        ReportMlReason.OVER_BUDGET      -> ApsStrings.aimi_report_ml_reason_over_budget
        ReportMlReason.TECHNICAL        -> ApsStrings.aimi_report_ml_reason_technical
        ReportMlReason.OTHER            -> ApsStrings.aimi_report_ml_reason_other
    }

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

        is Highlight.HyposAfterHighSteps      ->
            (if (highlight.count == 1) ApsStrings.aimi_report_highlight_hypos_after_steps_one else ApsStrings.aimi_report_highlight_hypos_after_steps)
                .withArgs(highlight.count, highlight.total, ReportBodyFacts.HIGH_STEPS_MIN, ReportBodyFacts.HIGH_STEPS_WINDOW_MINUTES)

        // Shown only with 5 short nights or more (ReportBodyFacts.MIN_COUNT) and holds no count, so no singular sentence.
        is Highlight.AfterShortNights         -> ApsStrings.aimi_report_highlight_after_short_nights
            .withArgs(highlight.shortInRangePercent, highlight.shortHyposPerDay, highlight.normalInRangePercent, highlight.normalHyposPerDay)

        is Highlight.HighDuringDeclaredStress ->
            (if (highlight.count == 1) ApsStrings.aimi_report_highlight_high_during_stress_one else ApsStrings.aimi_report_highlight_high_during_stress)
                .withArgs(highlight.count, highlight.total, format.glucoseWithUnit(ReportRules.HIGH_MGDL), highlight.percent, highlight.otherPercent)

        is Highlight.PossibleStress           ->
            (if (highlight.count == 1) ApsStrings.aimi_report_highlight_possible_stress_one else ApsStrings.aimi_report_highlight_possible_stress)
                .withArgs(highlight.count, highlight.total, format.glucoseWithUnit(ReportRules.HIGH_MGDL))

        // The cycle and condition lines hold days counts of 3 or more (ReportConditionFacts.MIN_DAYS): no singular sentence.
        is Highlight.CyclePhaseInRange        -> ApsStrings.aimi_report_highlight_cycle_in_range.withArgs(
            highlight.lowPercent, phaseText(highlight.lowPhase), highlight.lowDays, highlight.highPercent, phaseText(highlight.highPhase), highlight.highDays
        )

        is Highlight.CyclePhaseHypos          -> ApsStrings.aimi_report_highlight_cycle_hypos
            .withArgs(highlight.morePerDay, phaseText(highlight.morePhase), highlight.lessPerDay, phaseText(highlight.lessPhase))

        is Highlight.CyclePhaseInsulin        -> ApsStrings.aimi_report_highlight_cycle_insulin
            .withArgs(highlight.moreUnits, phaseText(highlight.morePhase), highlight.lessUnits, phaseText(highlight.lessPhase))

        is Highlight.InflammationInRange      -> ApsStrings.aimi_report_highlight_inflammation_in_range
            .withArgs(highlight.percent, verneuil(highlight.status), highlight.days, highlight.nonePercent, highlight.noneDays)
    }

    // ═══════════════════════════════════════════════════════════════════════
    // WOMAN CYCLE AND CONDITIONS
    // ═══════════════════════════════════════════════════════════════════════

    /** The name of a phase, as a title: "Luteal phase". */
    fun phase(phase: CyclePhase): TextRef = when (phase) {
        CyclePhase.MENSTRUATION -> ApsStrings.aimi_report_cycle_phase_menstruation
        CyclePhase.FOLLICULAR   -> ApsStrings.aimi_report_cycle_phase_follicular
        CyclePhase.OVULATION    -> ApsStrings.aimi_report_cycle_phase_ovulation
        CyclePhase.LUTEAL       -> ApsStrings.aimi_report_cycle_phase_luteal
        // Never a group of the report (ReportConditionFacts.PHASES): the word "unknown" of the thyroid list fits.
        CyclePhase.UNKNOWN      -> ApsStrings.aimi_report_conditions_thyroid_unknown
    }

    /** The name of a phase inside a sentence, after "during": "the luteal phase". */
    fun phaseText(phase: CyclePhase): TextRef = when (phase) {
        CyclePhase.MENSTRUATION -> ApsStrings.aimi_report_cycle_phase_text_menstruation
        CyclePhase.FOLLICULAR   -> ApsStrings.aimi_report_cycle_phase_text_follicular
        CyclePhase.OVULATION    -> ApsStrings.aimi_report_cycle_phase_text_ovulation
        CyclePhase.LUTEAL       -> ApsStrings.aimi_report_cycle_phase_text_luteal
        CyclePhase.UNKNOWN      -> ApsStrings.aimi_report_conditions_thyroid_unknown
    }

    /** The short name of a phase, for a table column. */
    fun phaseShort(phase: CyclePhase): TextRef = when (phase) {
        CyclePhase.MENSTRUATION -> ApsStrings.aimi_report_cycle_short_menstruation
        CyclePhase.FOLLICULAR   -> ApsStrings.aimi_report_cycle_short_follicular
        CyclePhase.OVULATION    -> ApsStrings.aimi_report_cycle_short_ovulation
        CyclePhase.LUTEAL       -> ApsStrings.aimi_report_cycle_short_luteal
        CyclePhase.UNKNOWN      -> ApsStrings.aimi_report_conditions_thyroid_unknown
    }

    fun trackingMode(mode: CycleTrackingMode): TextRef = when (mode) {
        CycleTrackingMode.FIXED_28          -> ApsStrings.aimi_report_cycle_mode_fixed_28
        CycleTrackingMode.CALENDAR_VARIABLE -> ApsStrings.aimi_report_cycle_mode_calendar_variable
        CycleTrackingMode.NO_MENSES_LARC    -> ApsStrings.aimi_report_cycle_mode_no_menses_larc
        CycleTrackingMode.PERIMENOPAUSE     -> ApsStrings.aimi_report_cycle_mode_perimenopause
        CycleTrackingMode.MENOPAUSE         -> ApsStrings.aimi_report_cycle_mode_menopause
    }

    fun verneuil(status: VerneuilStatus): TextRef = when (status) {
        VerneuilStatus.NONE      -> ApsStrings.aimi_report_conditions_verneuil_none
        VerneuilStatus.QUIESCENT -> ApsStrings.aimi_report_conditions_verneuil_quiescent
        VerneuilStatus.ACTIVE    -> ApsStrings.aimi_report_conditions_verneuil_active
        VerneuilStatus.FLARE     -> ApsStrings.aimi_report_conditions_verneuil_flare
    }

    /** The thyroid status of the WCycle settings (no history, no effect on the doses). */
    fun wcycleThyroid(status: ThyroidStatus): TextRef = when (status) {
        ThyroidStatus.EUTHYROID           -> ApsStrings.aimi_report_conditions_wcycle_thyroid_euthyroid
        ThyroidStatus.HYPOTHYROID_TREATED -> ApsStrings.aimi_report_conditions_wcycle_thyroid_hypothyroid_treated
        ThyroidStatus.HASHIMOTO           -> ApsStrings.aimi_report_conditions_wcycle_thyroid_hashimoto
        ThyroidStatus.THYROIDECTOMY       -> ApsStrings.aimi_report_conditions_wcycle_thyroid_thyroidectomy
    }

    /** A status of the thyroid module (hyperthyroidism), as the loop records it. */
    fun thyroidModule(status: ThyroidModuleStatus): TextRef = when (status) {
        ThyroidModuleStatus.EUTHYROID      -> ApsStrings.aimi_report_conditions_thyroid_euthyroid
        ThyroidModuleStatus.HYPER_MILD     -> ApsStrings.aimi_report_conditions_thyroid_hyper_mild
        ThyroidModuleStatus.HYPER_MODERATE -> ApsStrings.aimi_report_conditions_thyroid_hyper_moderate
        ThyroidModuleStatus.HYPER_SEVERE   -> ApsStrings.aimi_report_conditions_thyroid_hyper_severe
        ThyroidModuleStatus.NORMALIZING    -> ApsStrings.aimi_report_conditions_thyroid_normalizing
        ThyroidModuleStatus.UNKNOWN        -> ApsStrings.aimi_report_conditions_thyroid_unknown
    }

    /** The intro of the cycle section, with its rules. */
    fun cycleIntro(): TextRef =
        ApsStrings.aimi_report_cycle_intro.withArgs((DayHormonal.DOMINANT_SHARE * PERCENT).roundToInt(), ReportConditionFacts.MIN_DAYS)

    /** The intro of the conditions section, with its rules. */
    fun conditionsIntro(): TextRef =
        ApsStrings.aimi_report_conditions_intro.withArgs((DayHormonal.DOMINANT_SHARE * PERCENT).roundToInt(), ReportConditionFacts.MIN_DAYS)

    /** The lines under the intro of the cycle section: how many days are behind it, and the mode set now. */
    fun cycleOverview(cycle: ReportCycle, periodDays: Int): List<ReportBodyLine> = buildList {
        add(ReportBodyLine.Coverage(ApsStrings.aimi_report_cycle_days_recorded.withArgs(cycle.recordedDays, periodDays)))
        if (cycle.mixedDays > 0) add(ReportBodyLine.Coverage(ApsStrings.aimi_report_group_mixed_days.withArgs(cycle.mixedDays)))
        if (cycle.estimatedDays > 0) add(ReportBodyLine.Coverage(ApsStrings.aimi_report_cycle_estimated.withArgs(cycle.estimatedDays)))
        cycle.trackingModeNow?.let { mode ->
            add(ReportBodyLine.Coverage(ApsStrings.aimi_report_cycle_mode_now.withArgs(trackingMode(mode))))
            if (mode == CycleTrackingMode.MENOPAUSE || mode == CycleTrackingMode.NO_MENSES_LARC) add(ReportBodyLine.Text(ApsStrings.aimi_report_cycle_no_phase_mode))
        }
    }

    /**
     * One group per phase, in the order of the cycle: the numbers of [groupLines], then what WCycle applied. A phase
     * with fewer than [ReportConditionFacts.MIN_DAYS] valid days shows "not enough data".
     */
    fun cyclePhaseGroups(cycle: ReportCycle, format: ReportFormat): List<ReportBodyGroup> = cycle.phases.map { phase ->
        val lines = groupLines(phase.stats, format).toMutableList()
        phase.isfMult?.let { lines += ReportBodyLine.Row(ApsStrings.aimi_report_cycle_applied_isf, ApsStrings.aimi_report_cycle_multiplier.withArgs(it)) }
        phase.basalMult?.let { lines += ReportBodyLine.Row(ApsStrings.aimi_report_cycle_applied_basal, ApsStrings.aimi_report_cycle_multiplier.withArgs(it)) }
        phase.adjustedShare?.let { lines += ReportBodyLine.Row(ApsStrings.aimi_report_cycle_applied_share, ApsStrings.aimi_report_percent.withArgs(it * PERCENT)) }
        if (phase.estimatedDays > 0) lines += ReportBodyLine.Coverage(ApsStrings.aimi_report_cycle_phase_estimated.withArgs(phase.estimatedDays))
        ReportBodyGroup(phase(phase.phase), lines)
    }

    /** The comparison of the cycles: a table of the time in range of each phase in each cycle, or why there is none. */
    fun cycleComparison(cycle: ReportCycle): ReportBodyGroup {
        val lines = if (cycle.cycles.isEmpty()) {
            listOf(ReportBodyLine.Coverage(ApsStrings.aimi_report_cycle_compare_none.withArgs(ReportConditionFacts.MIN_CYCLES, ReportConditionFacts.MIN_DAYS)))
        } else {
            val header = listOf<TextRef>(ApsStrings.aimi_report_cycle_compare_header) + ReportConditionFacts.PHASES.map { phaseShort(it) }
            val rows = cycle.cycles.map { row ->
                listOf<TextRef>(ApsStrings.aimi_report_cycle_compare_row.withArgs(row.number)) + ReportConditionFacts.PHASES.map { phase ->
                    row.inRangePercent[phase]?.let { ApsStrings.aimi_report_percent.withArgs(it) } ?: ApsStrings.aimi_report_cycle_compare_empty
                }
            }
            listOf(ReportBodyLine.Table(header, rows))
        }
        return ReportBodyGroup(ApsStrings.aimi_report_cycle_compare_title, lines)
    }

    /** The note under the phases: the WCycle values are read only, and the basal is an intent. */
    val cycleAppliedNote: TextRef get() = ApsStrings.aimi_report_cycle_applied_note

    /** What is set now: hidradenitis, the two thyroid statuses and endometriosis, with the notes on what has no history. */
    fun conditionsDeclared(conditions: ReportConditions): ReportBodyGroup {
        val declared = conditions.declared
        fun onOff(on: Boolean): TextRef = if (on) ApsStrings.aimi_report_conditions_on else ApsStrings.aimi_report_conditions_off
        val lines = buildList {
            add(ReportBodyLine.Row(ApsStrings.aimi_report_conditions_verneuil, verneuil(declared.verneuil)))
            add(ReportBodyLine.Row(ApsStrings.aimi_report_conditions_thyroid_module, onOff(declared.thyroidModule)))
            if (declared.wcycleThyroid != ThyroidStatus.EUTHYROID) {
                add(ReportBodyLine.Row(ApsStrings.aimi_report_conditions_wcycle_thyroid, wcycleThyroid(declared.wcycleThyroid)))
                add(ReportBodyLine.Coverage(ApsStrings.aimi_report_conditions_wcycle_thyroid_note))
            }
            add(ReportBodyLine.Row(ApsStrings.aimi_report_conditions_endometriosis, onOff(declared.endometriosis)))
            if (declared.endometriosis) add(ReportBodyLine.Coverage(ApsStrings.aimi_report_conditions_endometriosis_note))
        }
        return ReportBodyGroup(ApsStrings.aimi_report_conditions_declared, lines)
    }

    /**
     * The groups of the conditions section: one per hidradenitis status and per thyroid module status recorded as the
     * status of a day, then the days with a declared illness against the other days.
     */
    fun conditionGroups(conditions: ReportConditions, format: ReportFormat, periodDays: Int): List<ReportBodyGroup> = buildList {
        if (conditions.showInflammation) {
            if (conditions.inflammation.isEmpty()) {
                add(ReportBodyGroup(ApsStrings.aimi_report_conditions_verneuil, listOf(ReportBodyLine.Text(ApsStrings.aimi_report_conditions_inflammation_none))))
            }
            conditions.inflammation.forEach { group ->
                add(ReportBodyGroup(ApsStrings.aimi_report_conditions_inflammation_group.withArgs(verneuil(group.status)), groupLines(group.stats, format)))
            }
            if (conditions.inflammationMixedDays > 0) {
                add(ReportBodyGroup(ApsStrings.aimi_report_conditions_verneuil, listOf(ReportBodyLine.Coverage(ApsStrings.aimi_report_group_mixed_days.withArgs(conditions.inflammationMixedDays)))))
            }
        }
        if (conditions.showThyroid) {
            if (conditions.thyroid.isEmpty()) {
                add(ReportBodyGroup(ApsStrings.aimi_report_conditions_thyroid_module, listOf(ReportBodyLine.Text(ApsStrings.aimi_report_conditions_thyroid_none))))
            }
            conditions.thyroid.forEach { group ->
                add(ReportBodyGroup(ApsStrings.aimi_report_conditions_thyroid_group.withArgs(thyroidModule(group.status)), groupLines(group.stats, format)))
            }
        }
        val illness = conditions.illness
        if (illness == null) {
            add(ReportBodyGroup(ApsStrings.aimi_report_conditions_illness_group.withArgs(ReportConditionFacts.ILLNESS_DAY_MIN_MINUTES), listOf(ReportBodyLine.Text(ApsStrings.aimi_report_conditions_illness_none))))
        } else {
            add(
                ReportBodyGroup(
                    ApsStrings.aimi_report_conditions_illness_group.withArgs(ReportConditionFacts.ILLNESS_DAY_MIN_MINUTES),
                    groupLines(illness.illness, format) + ReportBodyLine.Coverage(ApsStrings.aimi_report_conditions_illness_read.withArgs(illness.daysRead, periodDays))
                )
            )
            add(ReportBodyGroup(ApsStrings.aimi_report_conditions_other_days, groupLines(illness.other, format)))
        }
    }

    /**
     * The numbers of one group of days: days, time in range, mean glucose, hypos a day and insulin a day, then steps and
     * sleep when they are known. A number with too little data shows "not enough data".
     */
    fun groupLines(stats: ReportGroupStats, format: ReportFormat): List<ReportBodyLine> = buildList {
        val notEnough: TextRef = ApsStrings.aimi_report_body_not_enough
        val insulin = stats.insulin
        add(ReportBodyLine.Row(ApsStrings.aimi_report_group_days, ApsStrings.aimi_report_group_days_value.withArgs(stats.days, stats.validDays)))
        add(ReportBodyLine.Row(ApsStrings.aimi_report_group_in_range, stats.inRangePercent?.let { ApsStrings.aimi_report_percent.withArgs(it) } ?: notEnough))
        add(ReportBodyLine.Row(ApsStrings.aimi_report_group_mean, stats.meanMgdl?.let { TextRef.Literal(format.glucoseWithUnit(it)) } ?: notEnough))
        add(ReportBodyLine.Row(ApsStrings.aimi_report_group_hypos, stats.hyposPerDay?.let { ApsStrings.aimi_report_ai_value_decimal.withArgs(it) } ?: notEnough))
        add(ReportBodyLine.Row(ApsStrings.aimi_report_group_insulin_total, insulin?.let { ApsStrings.aimi_report_units.withArgs(it.pumpTotalPerDay) } ?: notEnough))
        if (insulin != null) {
            add(ReportBodyLine.Row(ApsStrings.aimi_report_group_insulin_basal, ApsStrings.aimi_report_units.withArgs(insulin.basalPerDay)))
            add(ReportBodyLine.Row(ApsStrings.aimi_report_group_insulin_smb, ApsStrings.aimi_report_units.withArgs(insulin.smbPerDay)))
        }
        if (stats.stepsDays > 0) {
            add(ReportBodyLine.Row(ApsStrings.aimi_report_body_steps_per_day, stats.stepsPerDay?.let { ApsStrings.aimi_report_count.withArgs(it.roundToInt()) } ?: notEnough))
        }
        if (stats.sleepNights > 0) {
            add(ReportBodyLine.Row(ApsStrings.aimi_report_body_sleep_mean, stats.sleepMinutes?.let { duration(it.roundToInt()) } ?: notEnough))
        }
    }

    private const val PERCENT = 100.0
}
