package app.aaps.plugins.aps.openAPSAIMI.report.ai

import app.aaps.plugins.aps.openAPSAIMI.report.HealthProblem
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealth
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealthKind
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.SampleReports
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
        assertEquals("aimi_report_llm_input_v1", full["schema"]?.jsonPrimitive?.content)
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
        // Every decimal number has at most one decimal.
        fun numbers(element: JsonElement): List<Double> = when (element) {
            is JsonObject    -> element.values.flatMap { numbers(it) }
            is JsonArray     -> element.flatMap { numbers(it) }
            is JsonPrimitive -> if (element.isString) emptyList() else listOfNotNull(element.content.toDoubleOrNull())
        }
        numbers(full).forEach { assertEquals(round(it * 10.0) / 10.0, it, "rounded: $it") }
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
        listOf("glucose", "previous_glucose", "events", "insulin", "previous_insulin", "highlights", "technical_health", "ml").forEach {
            assertNull(empty[it], it)
        }
        assertNull(empty["meals"]!!.jsonObject["logged_carbs_g_per_day"])
        assertNull(full["previous_insulin"], "the sample has no previous insulin")
    }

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
