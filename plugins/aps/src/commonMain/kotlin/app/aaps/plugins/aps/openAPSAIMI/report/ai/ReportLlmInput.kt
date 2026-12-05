package app.aaps.plugins.aps.openAPSAIMI.report.ai

import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.core.utils.glucosestats.GlucoseSummary
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.Highlight
import app.aaps.plugins.aps.openAPSAIMI.report.ReportBody
import app.aaps.plugins.aps.openAPSAIMI.report.ReportBodyFacts
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHighlights
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealth
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealthKind
import app.aaps.plugins.aps.openAPSAIMI.report.ReportInsulin
import app.aaps.plugins.aps.openAPSAIMI.report.ReportMl
import app.aaps.plugins.aps.openAPSAIMI.report.RiseEpisode
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportRules
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * The input the AI gets for the report, `aimi_report_llm_input_v3`: aggregated numbers only.
 *
 * What is NOT sent, on purpose: dates (not even the first and last day), age, weight, the device, names, U/kg, notes
 * or any free text, model ids of the ML plugin, the women cycle data (a later, separate option may add it) and the
 * WCycle CSV problem count, which would tell that the cycle is tracked. The body block ([body]) holds aggregates only
 * (steps, sleep, declared stress, possible stress), never an hour, a night or a context one by one. A block with no data is left out, never sent
 * as zero: the AI must not read a missing number as a fact.
 *
 * Numbers are rounded before they are sent: per cent to 0.1, mg/dL to 1, units to 0.1. `ReportNumberGuard` builds the
 * numbers the answer may quote from this same JSON, so what is rounded here is exactly what may be quoted.
 *
 * Key names carry the unit as a suffix, which the guard reads: `_pct` (per cent), `_mgdl` (glucose), `_hour` (an hour
 * of the day), `_u_per_day` (insulin units per day), `_ratio` (a plain ratio, rounded to 0.01).
 *
 * Two blocks are there only to keep the AI from guessing:
 * - `derived`: numbers computed here, so the AI never has to compute one (rule 1 of the prompt forbids it). See
 *   [derived].
 * - `not_recorded`: what this period has no data for. The AI must not interpret or guess these items. See [notRecorded].
 */
object ReportLlmInput {

    const val SCHEMA = "aimi_report_llm_input_v3"

    /** The input of [report]. */
    fun build(report: AimiReport): JsonObject = buildJsonObject {
        put("schema", SCHEMA)
        putJsonObject("period") {
            put("days", report.period.days)
            put("days_with_cgm", report.daysWithCgm)
            put("valid_days", report.validDays)
            put("cgm_coverage_pct", percent(report.cgmCoverage * 100.0))
        }
        putJsonObject("thresholds") {
            put("very_low_mgdl", mgdl(ReportRules.VERY_LOW_MGDL))
            put("low_mgdl", mgdl(ReportRules.LOW_MGDL))
            put("high_mgdl", mgdl(ReportRules.HIGH_MGDL))
            put("very_high_mgdl", mgdl(ReportRules.VERY_HIGH_MGDL))
            if (report.body != null) bodyLimits()
        }
        report.glucose?.let { glucose ->
            putJsonObject("glucose") { glucose(glucose) }
            report.previousGlucose?.let { putJsonObject("previous_glucose") { glucose(it) } }
            // Events are only seen on days with sensor data, as on the screen and in the PDF.
            putJsonObject("events") { events(report) }
        }
        report.insulin?.let { insulin ->
            putJsonObject("insulin") { insulin(insulin) }
            report.previousInsulin?.let { putJsonObject("previous_insulin") { insulin(it) } }
        }
        putJsonObject("meals") { meals(report) }
        if (report.highlights.isNotEmpty()) {
            putJsonArray("highlights") { report.highlights.forEach { addJsonObject { highlight(it) } } }
        }
        report.health?.let { putJsonObject("technical_health") { health(it) } }
        report.ml?.let { putJsonObject("ml") { ml(it) } }
        report.body?.let { facts -> body(facts).takeIf { it.isNotEmpty() }?.let { put("body", it) } }
        derived(report).takeIf { it.isNotEmpty() }?.let { put("derived", it) }
        put("not_recorded", JsonArray(notRecorded(report).map { JsonPrimitive(it) }))
    }

    /** Start hours of the four parts of the day of `derived.hypos_by_part_of_day`: night, morning, afternoon, evening. */
    val PARTS_OF_DAY: List<Pair<String, Int>> = listOf("night" to 0, "morning" to 6, "afternoon" to 12, "evening" to 18)

    /**
     * The numbers the AI would otherwise compute, rounded like the rest:
     * - `basal_delivered_vs_profile_ratio`: delivered basal divided by profile basal,
     * - `smb_share_of_total_pct`: the SMB part of the pump insulin,
     * - `hypos_by_part_of_day`: hypos by the hour they start, in the four parts of [PARTS_OF_DAY] (their start hours
     *   are sent in `parts_of_day`, so the AI may quote them),
     * - `hypo_risk_peak_hour` and `hypo_risk_peak_below_70_pct`: the hour with the most time below 70 mg/dL, as the
     *   hypo risk card shows it ([ReportHighlights.hypoRiskPeak]),
     * - `hypo_starts_in_peak_window`: hypos that start in that hour or the hour after it, and
     *   `hypo_peak_window_end_hour`, the hour that window ends.
     */
    internal fun derived(report: AimiReport): JsonObject = buildJsonObject {
        report.insulin?.let { insulin ->
            if (insulin.profileBasalPerDay > 0.0) put("basal_delivered_vs_profile_ratio", hundredth(insulin.basalPerDay / insulin.profileBasalPerDay))
            if (insulin.pumpTotalPerDay > 0.0) put("smb_share_of_total_pct", percent(insulin.smbPerDay / insulin.pumpTotalPerDay * 100.0))
        }
        report.glucose?.let { glucose ->
            val hypos = report.episodes.hypos
            putJsonObject("hypos_by_part_of_day") {
                PARTS_OF_DAY.forEachIndexed { i, (name, start) ->
                    val end = PARTS_OF_DAY.getOrNull(i + 1)?.second ?: HOURS_PER_DAY
                    put(name, hypos.count { it.startHour in start until end })
                }
            }
            putJsonObject("parts_of_day") { PARTS_OF_DAY.forEach { (name, start) -> put("${name}_start_hour", start) } }
            ReportHighlights.hypoRiskPeak(glucose)?.let { peak ->
                put("hypo_risk_peak_hour", peak.hour)
                put("hypo_risk_peak_below_70_pct", percent(peak.belowPercent))
                put("hypo_peak_window_end_hour", ReportHighlights.peakWindowEndHour(peak.hour))
                put("hypo_starts_in_peak_window", ReportHighlights.hyposInPeakWindow(hypos, peak.hour))
            }
        }
    }

    /**
     * What is not recorded for this period: the parts of the report that are null or unknown. The prompt tells the AI
     * not to interpret or guess them, and never to read them as zero.
     */
    internal fun notRecorded(report: AimiReport): List<String> = buildList {
        if (report.glucose == null) add("glucose")
        if (report.previousGlucose == null) add("previous_period_glucose")
        if (report.insulin == null) add("insulin")
        if (report.previousInsulin == null) add("previous_period_insulin")
        if (report.insulin != null && report.insulin.prebolusPerDay == null) add("meal_prebolus")
        if (!report.announcementsComplete) add("meal_modes")
        if (report.carbsPerDay == null) add("logged_carbs")
        if (report.health == null) add("technical_health")
        if (report.ml == null) add("ml_training")
        val body = report.body
        if (body == null || !body.steps.enough) add("body_steps")
        if (body == null || !body.hyposAfterSteps.enough) add("body_hypos_after_steps")
        if (body == null || !body.sleep.enough) add("body_sleep")
        if (body == null || !body.nextDay.enough) add("body_sleep_and_next_day")
        if (body == null || !body.declaredStress.enough) add("body_declared_stress")
        if (body == null || !body.possibleStress.enough) add("body_possible_stress")
    }

    /** Sub-blocks of `body`, by the factor a cause may name with them (see `ReportPlanGuard`). */
    const val BODY_STEPS = "steps"
    const val BODY_HYPOS_AFTER_STEPS = "hypos_after_steps"
    const val BODY_SLEEP = "sleep"
    const val BODY_SLEEP_AND_NEXT_DAY = "sleep_and_next_day"
    const val BODY_DECLARED_STRESS = "declared_stress"
    const val BODY_POSSIBLE_STRESS = "possible_stress"

    /** The limits of the body facts, sent with the other thresholds when there is a body block. */
    private fun JsonObjectBuilder.bodyLimits() {
        put("high_steps_min_steps", ReportBodyFacts.HIGH_STEPS_MIN)
        put("high_steps_window_min", ReportBodyFacts.HIGH_STEPS_WINDOW_MINUTES)
        put("active_day_min_steps", ReportBodyFacts.ACTIVE_DAY_MIN_STEPS)
        put("short_night_max_min", ReportBodyFacts.SHORT_NIGHT_MAX_MINUTES)
        put("possible_stress_heart_rate_over_resting_bpm", ReportBodyFacts.POSSIBLE_STRESS_HR_ABOVE_RESTING_BPM)
        put("possible_stress_max_steps", ReportBodyFacts.POSSIBLE_STRESS_MAX_STEPS)
        put("body_min_count", ReportBodyFacts.MIN_COUNT)
    }

    /**
     * The body facts that rest on enough data ([ReportBodyFacts.MIN_COUNT]), each in its own sub-block. A fact with too
     * little data is left out and named in `not_recorded`, never sent as zero. Rounded like the rest: steps and
     * minutes to 1, per cent and per day to 0.1.
     */
    internal fun body(body: ReportBody): JsonObject = buildJsonObject {
        body.steps.takeIf { it.enough }?.let { steps ->
            putJsonObject(BODY_STEPS) {
                put("days_known", steps.daysKnown)
                put("days_in_period", body.days)
                steps.meanPerDay?.let { put("mean_steps_per_day", it.roundToInt()) }
                put("active_days", steps.activeDays)
            }
        }
        body.hyposAfterSteps.takeIf { it.enough }?.let { hypos ->
            putJsonObject(BODY_HYPOS_AFTER_STEPS) {
                put("hypos_with_steps_known", hypos.known)
                put("hypos_after_high_steps", hypos.afterHighSteps)
                put("hypos_after_high_steps_pct", percent(hypos.percent))
            }
        }
        body.sleep.takeIf { it.enough }?.let { sleep ->
            putJsonObject(BODY_SLEEP) {
                put("nights_known", sleep.nightsKnown)
                put("nights_in_period", body.days)
                sleep.meanMinutesAsleep?.let { put("mean_asleep_min", it.roundToInt()) }
                put("short_nights", sleep.shortNights)
            }
        }
        val next = body.nextDay
        val short = next.afterShort
        val normal = next.afterNormal
        if (next.enough && short != null && normal != null) {
            putJsonObject(BODY_SLEEP_AND_NEXT_DAY) {
                put("short_nights", next.shortNights)
                put("normal_nights", next.normalNights)
                put("after_short_night_time_in_range_pct", percent(short.inRangePercent))
                put("after_short_night_hypos_per_day", tenth(short.hyposPerDay))
                put("after_normal_night_time_in_range_pct", percent(normal.inRangePercent))
                put("after_normal_night_hypos_per_day", tenth(normal.hyposPerDay))
            }
        }
        body.declaredStress.takeIf { it.enough }?.let { stress ->
            putJsonObject(BODY_DECLARED_STRESS) {
                put("stress_hours", stress.stressHours)
                put("stress_hours_above_180", stress.stressHoursHigh)
                put("stress_hours_above_180_pct", percent(stress.stressPercent))
                put("other_hours_above_180_pct", percent(stress.otherPercent))
            }
        }
        body.possibleStress.takeIf { it.enough }?.let { possible ->
            putJsonObject(BODY_POSSIBLE_STRESS) {
                put("hours_above_180", possible.highHours)
                put("hours_checked", possible.checked)
                put("possible_stress_hours", possible.possible)
                put("possible_stress_pct", percent(possible.percent))
            }
        }
    }

    /** The text of [input] as it is sent. The cache key uses this same text. */
    fun text(input: JsonObject): String = input.toString()

    private fun JsonObjectBuilder.glucose(glucose: GlucoseSummary) {
        put("mean_mgdl", mgdl(glucose.meanMgdl))
        put("median_mgdl", mgdl(glucose.medianMgdl))
        put("sd_mgdl", mgdl(glucose.standardDeviationMgdl))
        put("cv_pct", percent(glucose.coefficientOfVariation))
        put("gmi_pct", percent(glucose.gmiPercent))
        put("time_very_low_pct", percent(glucose.bandPercent[GlucoseBand.VERY_LOW] ?: 0.0))
        put("time_low_pct", percent(glucose.bandPercent[GlucoseBand.LOW] ?: 0.0))
        put("time_in_range_pct", percent(glucose.bandPercent[GlucoseBand.IN_RANGE] ?: 0.0))
        put("time_high_pct", percent(glucose.bandPercent[GlucoseBand.HIGH] ?: 0.0))
        put("time_very_high_pct", percent(glucose.bandPercent[GlucoseBand.VERY_HIGH] ?: 0.0))
        put("time_below_70_pct", percent(glucose.belowPercent))
        put("time_above_180_pct", percent(glucose.abovePercent))
        put("lbgi", tenth(glucose.lbgi))
        put("hbgi", tenth(glucose.hbgi))
    }

    private fun JsonObjectBuilder.events(report: AimiReport) {
        val hypos = report.episodes.hypos
        put("hypos", hypos.size)
        put("severe_hypos", hypos.count { it.severe })
        put("long_high_periods", report.episodes.hypers.size)
        put("rises", report.episodes.rises.size)
        put("rebounds_after_hypo", hypos.count { it.rebound })
        put("slow_recoveries_after_hypo", hypos.count { it.slowRecovery })
        if (report.daysWithCgm > 0) {
            put("hypos_per_week", tenth(hypos.size * ReportRules.DAYS_PER_WEEK / report.daysWithCgm))
            put("long_high_periods_per_week", tenth(report.episodes.hypers.size * ReportRules.DAYS_PER_WEEK / report.daysWithCgm))
        }
    }

    private fun JsonObjectBuilder.insulin(insulin: ReportInsulin) {
        put("days_counted", insulin.days)
        put("pump_total_u_per_day", tenth(insulin.pumpTotalPerDay))
        put("basal_u_per_day", tenth(insulin.basalPerDay))
        put("profile_basal_u_per_day", tenth(insulin.profileBasalPerDay))
        put("loop_bolus_u_per_day", tenth(insulin.smbPerDay))
        put("loop_bolus_in_series_u_per_day", tenth(insulin.smbSeriesPerDay))
        insulin.prebolusPerDay?.let { put("meal_prebolus_u_per_day", tenth(it)) }
        put("user_bolus_u_per_day", tenth(insulin.userBolusPerDay))
        put("extended_bolus_u_per_day", tenth(insulin.extendedPerDay))
        if (insulin.basalInsulinPerDay > 0.0) put("long_acting_u_per_day", tenth(insulin.basalInsulinPerDay))
        put("zero_basal_time_pct", percent(insulin.zeroBasalShare * 100.0))
        put("high_temp_basal_time_pct", percent(insulin.highTempShare * 100.0))
    }

    private fun JsonObjectBuilder.meals(report: AimiReport) {
        put("announcements_complete", report.announcementsComplete)
        if (report.announcementsComplete) {
            // Rises on the way out of a hypo are left out, as on the screen.
            val rises = report.episodes.rises.filterNot { it.afterHypo }
            put("meal_rises", rises.size)
            put("announced_on_time", rises.count { it.announcement == RiseEpisode.Announcement.ON_TIME })
            put("announced_late", rises.count { it.announcement == RiseEpisode.Announcement.LATE })
            put("not_announced", rises.count { it.announcement == RiseEpisode.Announcement.NONE })
        }
        report.carbsPerDay?.let { put("logged_carbs_g_per_day", it.roundToInt()) }
    }

    private fun JsonObjectBuilder.highlight(highlight: Highlight) {
        when (highlight) {
            is Highlight.HypoWindow               -> {
                put("type", "hypo_window")
                put("start_hour", highlight.startHour)
                put("end_hour", highlight.endHour)
                put("count", highlight.count)
                put("total", highlight.total)
            }

            is Highlight.HypoPeakWindow           -> {
                put("type", "hypo_peak_window")
                put("start_hour", highlight.startHour)
                put("end_hour", highlight.endHour)
                put("count", highlight.count)
                put("total", highlight.total)
            }

            is Highlight.HyperWindow              -> {
                put("type", "long_high_window")
                put("start_hour", highlight.startHour)
                put("end_hour", highlight.endHour)
                put("count", highlight.count)
                put("total", highlight.total)
            }

            is Highlight.SevereHypos              -> {
                put("type", "severe_hypos")
                put("count", highlight.count)
                put("total", highlight.total)
            }

            is Highlight.ReboundsAfterHypo        -> {
                put("type", "rebounds_after_hypo")
                put("count", highlight.count)
                put("total", highlight.total)
            }

            is Highlight.SlowRecoveries           -> {
                put("type", "slow_recoveries_after_hypo")
                put("count", highlight.count)
                put("total", highlight.total)
            }

            is Highlight.RisesWithoutAnnouncement -> {
                put("type", "rises_without_announcement")
                put("count", highlight.count)
                put("total", highlight.total)
            }

            is Highlight.LateAnnouncements        -> {
                put("type", "late_announcements")
                put("count", highlight.count)
                put("total", highlight.total)
                put("median_delay_min", highlight.medianDelayMinutes.roundToInt())
            }

            is Highlight.HyposAfterHighSteps      -> {
                put("type", "hypos_after_high_steps")
                put("count", highlight.count)
                put("total", highlight.total)
            }

            is Highlight.AfterShortNights         -> {
                put("type", "after_short_nights")
                put("after_short_night_time_in_range_pct", percent(highlight.shortInRangePercent))
                put("after_short_night_hypos_per_day", tenth(highlight.shortHyposPerDay))
                put("after_normal_night_time_in_range_pct", percent(highlight.normalInRangePercent))
                put("after_normal_night_hypos_per_day", tenth(highlight.normalHyposPerDay))
            }

            is Highlight.HighDuringDeclaredStress -> {
                put("type", "high_during_declared_stress")
                put("count", highlight.count)
                put("total", highlight.total)
                put("share_pct", percent(highlight.percent))
                put("other_hours_pct", percent(highlight.otherPercent))
            }

            is Highlight.PossibleStress           -> {
                put("type", "possible_stress")
                put("count", highlight.count)
                put("total", highlight.total)
            }
        }
    }

    private fun JsonObjectBuilder.health(health: ReportHealth) {
        put("days", health.days)
        put("loop_runs", health.ticks)
        val problems = health.problems.filter { it.kind != ReportHealthKind.WCYCLE_CSV_FAIL }
        if (problems.isNotEmpty()) {
            putJsonArray("problems") {
                problems.forEach { problem ->
                    addJsonObject {
                        put("kind", problem.kind.name.lowercase())
                        put("count", problem.count)
                        put("days", problem.days)
                    }
                }
            }
        }
    }

    private fun JsonObjectBuilder.ml(ml: ReportMl) {
        put("training_runs", ml.runs)
        put("runs_without_model", ml.runsWithoutModel.values.sum())
        put("runs_with_error", ml.errorRuns)
        put("models_added", ml.modelsAdded)
        put("active_models", ml.activeModels.size)
    }

    /** Per cent, rounded to 0.1. */
    internal fun percent(value: Double): Double = tenth(value)

    /** Glucose in mg/dL, rounded to 1. */
    internal fun mgdl(value: Double): Int = value.roundToInt()

    /** Rounded to 0.1: units, indexes, rates. */
    internal fun tenth(value: Double): Double = round(value * 10.0) / 10.0

    /** Rounded to 0.01: ratios only. */
    internal fun hundredth(value: Double): Double = round(value * 100.0) / 100.0

    private const val HOURS_PER_DAY = 24
}
