package app.aaps.plugins.aps.openAPSAIMI.report.ai

import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.core.utils.glucosestats.GlucoseSummary
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.Highlight
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealth
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealthKind
import app.aaps.plugins.aps.openAPSAIMI.report.ReportInsulin
import app.aaps.plugins.aps.openAPSAIMI.report.ReportMl
import app.aaps.plugins.aps.openAPSAIMI.report.RiseEpisode
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportRules
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * The input the AI gets for the report, `aimi_report_llm_input_v1`: aggregated numbers only.
 *
 * What is NOT sent, on purpose: dates (not even the first and last day), age, weight, the device, names, U/kg, notes
 * or any free text, model ids of the ML plugin, the women cycle data (a later, separate option may add it) and the
 * WCycle CSV problem count, which would tell that the cycle is tracked. A block with no data is left out, never sent
 * as zero: the AI must not read a missing number as a fact.
 *
 * Numbers are rounded before they are sent: per cent to 0.1, mg/dL to 1, units to 0.1. `ReportNumberGuard` builds the
 * numbers the answer may quote from this same JSON, so what is rounded here is exactly what may be quoted.
 *
 * Key names carry the unit as a suffix, which the guard reads: `_pct` (per cent), `_mgdl` (glucose), `_hour` (an hour
 * of the day), `_u_per_day` (insulin units per day).
 */
object ReportLlmInput {

    const val SCHEMA = "aimi_report_llm_input_v1"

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
        }
        report.glucose?.let { glucose ->
            putJsonObject("glucose") { glucose(glucose, withHypoRisk = true) }
            report.previousGlucose?.let { putJsonObject("previous_glucose") { glucose(it, withHypoRisk = false) } }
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
    }

    /** The text of [input] as it is sent. The cache key uses this same text. */
    fun text(input: JsonObject): String = input.toString()

    private fun JsonObjectBuilder.glucose(glucose: GlucoseSummary, withHypoRisk: Boolean) {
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
        if (withHypoRisk) {
            // The hour with the most time below 70, as the hypo risk card shows it. Only one hour is sent, so the
            // answer can not quote any hour it likes.
            glucose.hourly.maxByOrNull { it.belowPercent }?.takeIf { it.belowPercent > 0.0 }?.let { peak ->
                put("hypo_risk_peak_hour", peak.hour)
                put("hypo_risk_peak_below_70_pct", percent(peak.belowPercent))
            }
        }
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
}
