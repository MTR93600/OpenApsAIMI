package app.aaps.plugins.aps.openAPSAIMI.report.ai

import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.HealthProblem
import app.aaps.plugins.aps.openAPSAIMI.report.HypoEpisode
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealth
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealthKind
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.SampleReports
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Synthetic reports only (see [SampleReports]). */
class ReportLlmInputTest {

    private val full = ReportLlmInput.build(SampleReports.full())

    private fun keysOf(element: JsonElement): List<String> = when (element) {
        is JsonObject    -> element.keys.toList() + element.values.flatMap { keysOf(it) }
        is JsonArray     -> element.flatMap { keysOf(it) }
        is JsonPrimitive -> emptyList()
    }

    private fun stringsOf(element: JsonElement): List<String> = when (element) {
        is JsonObject    -> element.values.flatMap { stringsOf(it) }
        is JsonArray     -> element.flatMap { stringsOf(it) }
        is JsonPrimitive -> if (element.isString) listOf(element.content) else emptyList()
    }

    @Test
    fun `the input names its schema`() {
        assertEquals("aimi_report_llm_input_v4", full["schema"]?.jsonPrimitive?.content)
    }

    @Test
    fun `no date or person or device or note or model id is sent`() {
        val text = ReportLlmInput.text(full)
        // Whole words of the key names, so "coverage" is not read as "age".
        val words = keysOf(full).flatMap { it.lowercase().split('_') }.toSet()
        val forbidden = setOf("date", "dates", "first", "last", "age", "weight", "device", "name", "names", "note", "notes", "kg", "id", "host", "since", "cycle", "wcycle")
        assertEquals(emptySet(), words intersect forbidden, words.toString())
        // The only texts are the schema, highlight types and problem kinds.
        val texts = stringsOf(full)
        assertTrue(texts.all { it == ReportLlmInput.SCHEMA || it.matches(Regex("[a-z_]+")) }, texts.toString())
        assertFalse(text.contains("2026"), "no year")
        assertFalse(text.contains("m-0001"), "no ML model id")
        assertFalse(text.contains("U/kg"))
    }

    @Test
    fun `numbers are rounded before they are sent`() {
        val glucose = full["glucose"]!!.jsonObject
        // mg/dL to 1, per cent to 0.1.
        assertEquals("152", glucose["mean_mgdl"]!!.jsonPrimitive.content)
        assertEquals(34.2, glucose["cv_pct"]!!.jsonPrimitive.content.toDouble())
        val coverage = full["period"]!!.jsonObject["cgm_coverage_pct"]!!.jsonPrimitive.content.toDouble()
        assertEquals(93.0, coverage)
        val insulin = full["insulin"]!!.jsonObject
        assertEquals(36.6, insulin["pump_total_u_per_day"]!!.jsonPrimitive.content.toDouble())
        assertEquals(12.0, insulin["zero_basal_time_pct"]!!.jsonPrimitive.content.toDouble())
        // Every decimal number has at most one decimal, except a ratio, which has two.
        fun numbers(element: JsonElement, key: String = ""): List<Pair<String, Double>> = when (element) {
            is JsonObject    -> element.entries.flatMap { (k, v) -> numbers(v, k) }
            is JsonArray     -> element.flatMap { numbers(it, key) }
            is JsonPrimitive -> if (element.isString) emptyList() else listOfNotNull(element.content.toDoubleOrNull()?.let { key to it })
        }
        numbers(full).forEach { (key, value) ->
            val step = if (key.endsWith("_ratio")) 100.0 else 10.0
            assertEquals(round(value * step) / step, value, "rounded: $key $value")
        }
    }

    @Test
    fun `rounding helpers`() {
        assertEquals(12.3, ReportLlmInput.percent(12.34))
        assertEquals(153, ReportLlmInput.mgdl(152.6))
        assertEquals(0.1, ReportLlmInput.tenth(0.06))
    }

    @Test
    fun `missing blocks are left out and never sent as zero`() {
        val empty = ReportLlmInput.build(SampleReports.empty)
        listOf("glucose", "previous_glucose", "events", "insulin", "previous_insulin", "highlights", "technical_health", "ml", "derived").forEach {
            assertNull(empty[it], it)
        }
        assertNull(empty["meals"]!!.jsonObject["logged_carbs_g_per_day"])
        assertNull(full["previous_insulin"], "the sample has no previous insulin")
    }

    @Test
    fun `derived numbers are computed so the AI does not have to`() {
        val derived = full["derived"]!!.jsonObject
        // Basal 16.4 of a profile basal of 18.0. SMB 14.2 of a pump total of 36.6.
        assertEquals(0.91, derived["basal_delivered_vs_profile_ratio"]!!.jsonPrimitive.content.toDouble())
        assertEquals(38.8, derived["smb_share_of_total_pct"]!!.jsonPrimitive.content.toDouble())
        // The sample's hours 1 to 3 have the most time below 70: the earliest one is the peak.
        assertEquals(1, derived["hypo_risk_peak_hour"]!!.jsonPrimitive.content.toInt())
        assertEquals(6.5, derived["hypo_risk_peak_below_70_pct"]!!.jsonPrimitive.content.toDouble())
        assertEquals(3, derived["hypo_peak_window_end_hour"]!!.jsonPrimitive.content.toInt())
        assertNull(full["glucose"]!!.jsonObject["hypo_risk_peak_hour"], "the peak is sent once, in derived")
    }

    @Test
    fun `hypos are counted by part of the day and in the peak window`() {
        val hours = listOf(0, 5, 6, 12, 17, 18, 23, 1, 2)
        val report = SampleReports.full().let { it.copy(episodes = it.episodes.copy(hypos = hours.map { h -> hypo(h) })) }
        val derived = ReportLlmInput.build(report)["derived"]!!.jsonObject
        val parts = derived["hypos_by_part_of_day"]!!.jsonObject
        assertEquals(listOf(4, 1, 2, 2), listOf("night", "morning", "afternoon", "evening").map { parts[it]!!.jsonPrimitive.content.toInt() })
        val starts = derived["parts_of_day"]!!.jsonObject
        assertEquals(listOf(0, 6, 12, 18), listOf("night", "morning", "afternoon", "evening").map { starts["${it}_start_hour"]!!.jsonPrimitive.content.toInt() })
        // Peak hour 1: hypos starting at 1 and 2 are in the window.
        assertEquals(2, derived["hypo_starts_in_peak_window"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun `not recorded names what is null or unknown`() {
        fun notRecorded(report: AimiReport) = ReportLlmInput.build(report)["not_recorded"]!!.jsonArray.map { it.jsonPrimitive.content }
        // The full sample has no previous insulin: only that is missing.
        assertEquals(listOf("previous_period_insulin"), notRecorded(SampleReports.full()))
        val sparse = SampleReports.full().let {
            it.copy(
                announcementsComplete = false, carbsPerDay = null, health = null, ml = null,
                insulin = it.insulin!!.copy(prebolusPerDay = null)
            )
        }
        assertEquals(
            listOf("previous_period_insulin", "meal_prebolus", "meal_modes", "logged_carbs", "technical_health", "ml_training"),
            notRecorded(sparse)
        )
        assertEquals(
            listOf(
                "glucose", "previous_period_glucose", "insulin", "previous_period_insulin", "meal_modes", "logged_carbs",
                "technical_health", "ml_training"
            ) + BODY_NOT_RECORDED,
            notRecorded(SampleReports.empty)
        )
    }

    @Test
    fun `the body block holds the facts with enough data rounded like the rest`() {
        val body = full["body"]!!.jsonObject
        assertEquals(setOf("steps", "hypos_after_steps", "sleep", "sleep_and_next_day", "declared_stress", "possible_stress"), body.keys)
        assertEquals("6412", body["steps"]!!.jsonObject["mean_steps_per_day"]!!.jsonPrimitive.content)
        assertEquals("412", body["sleep"]!!.jsonObject["mean_asleep_min"]!!.jsonPrimitive.content)
        val next = body["sleep_and_next_day"]!!.jsonObject
        assertEquals(58.0, next["after_short_night_time_in_range_pct"]!!.jsonPrimitive.content.toDouble())
        assertEquals(0.7, next["after_short_night_hypos_per_day"]!!.jsonPrimitive.content.toDouble())
        assertEquals(42.9, body["declared_stress"]!!.jsonObject["stress_hours_above_180_pct"]!!.jsonPrimitive.content.toDouble())
        assertEquals(23.3, body["possible_stress"]!!.jsonObject["possible_stress_pct"]!!.jsonPrimitive.content.toDouble())
        // The limits are sent with the other thresholds.
        val thresholds = full["thresholds"]!!.jsonObject
        assertEquals(1000, thresholds["high_steps_min_steps"]!!.jsonPrimitive.content.toInt())
        assertEquals(360, thresholds["short_night_max_min"]!!.jsonPrimitive.content.toInt())
        // Nothing about the body one by one: no hour, night or context is sent.
        assertFalse(ReportLlmInput.text(full).contains("contexts"))
    }

    @Test
    fun `a body fact without enough data is left out and named in not recorded`() {
        val few = SampleReports.body.copy(
            steps = SampleReports.body.steps.copy(daysKnown = 4),
            possibleStress = SampleReports.body.possibleStress.copy(checked = 4)
        )
        val input = ReportLlmInput.build(SampleReports.full().copy(body = few))
        val body = input["body"]!!.jsonObject
        assertNull(body["steps"])
        assertNull(body["possible_stress"])
        val notRecorded = input["not_recorded"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("previous_period_insulin", "body_steps", "body_possible_stress"), notRecorded)
        // No body at all: no block, no body limits, every body fact named.
        val none = ReportLlmInput.build(SampleReports.full().copy(body = null))
        assertNull(none["body"])
        assertNull(none["thresholds"]!!.jsonObject["high_steps_min_steps"])
        assertEquals(listOf("previous_period_insulin") + BODY_NOT_RECORDED, none["not_recorded"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    private companion object {

        val BODY_NOT_RECORDED = listOf(
            "body_steps", "body_hypos_after_steps", "body_sleep", "body_sleep_and_next_day", "body_declared_stress", "body_possible_stress"
        )
    }

    private fun hypo(hour: Int) = HypoEpisode(0L, 0L, hour, 60.0, severe = false, reboundPeakMgdl = null, recoveryMinutes = 10.0, afterDataMinutes = 60.0)

    @Test
    fun `the WCycle problem count is not sent`() {
        val report = SampleReports.full().copy(
            health = ReportHealth(
                days = 10, ticks = 100,
                problems = listOf(HealthProblem(ReportHealthKind.WCYCLE_CSV_FAIL, 5, 2, LocalDate(2026, 11, 2), LocalDate(2026, 11, 3)))
            )
        )
        val text = ReportLlmInput.text(ReportLlmInput.build(report))
        assertFalse(text.contains("wcycle"), text)
        assertTrue(text.contains("\"loop_runs\":100"))
    }
}
