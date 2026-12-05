package app.aaps.plugins.aps.openAPSAIMI.report.ai

import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.ConditionSamples
import app.aaps.plugins.aps.openAPSAIMI.report.ReportConditionsNow
import app.aaps.plugins.aps.openAPSAIMI.report.ReportEngine
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import app.aaps.plugins.aps.openAPSAIMI.report.isCycleOrCondition
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.SampleReports
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportTexts
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CyclePhase
import app.aaps.plugins.aps.openAPSAIMI.wcycle.VerneuilStatus
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The cycle and condition numbers reach the AI only with the separate option. Synthetic data and a fake AI only: no
 * network, no real person's data.
 */
class ReportAiConditionsTest {

    private val first = LocalDate(2026, 9, 1)

    /** Two cycles (28 and 30 days), WCycle on, hidradenitis active and endometriosis set now. */
    private val withConditions: AimiReport = run {
        val phases = ConditionSamples.cyclePhases(28) + ConditionSamples.cyclePhases(30)
        val dates = phases.indices.map { first.plus(DatePeriod(days = it)) }
        val now = ReportConditionsNow(wcycleEnabled = true, verneuil = VerneuilStatus.ACTIVE, endometriosisEnabled = true)
        ReportEngine.build(ReportPeriod.MONTHS_2, dates, ConditionSamples.cycleDays(first, phases), emptyList(), now)
    }

    /** The sample report of the other AI tests, with the cycle and condition sections of [withConditions]. */
    private val sample = SampleReports.full().copy(cycle = withConditions.cycle, conditions = withConditions.conditions)

    @Test
    fun `without the option nothing about the cycle or the conditions is sent`() {
        assertTrue(withConditions.highlights.any { it.isCycleOrCondition })
        val input = ReportLlmInput.build(withConditions)
        assertFalse(ReportLlmInput.CYCLE in input)
        assertFalse(ReportLlmInput.CONDITIONS in input)
        assertFalse(ReportLlmInput.hasConditions(input))
        val text = ReportLlmInput.text(input)
        listOf("luteal", "menstruation", "cycle", "hidradenitis", "endometriosis", "inflammation", "wcycle").forEach { word ->
            assertFalse(word in text.lowercase(), "'$word' in $text")
        }
    }

    @Test
    fun `with the option the cycle and condition numbers are sent without any date`() {
        val input = ReportLlmInput.build(withConditions, includeConditions = true)
        assertTrue(ReportLlmInput.hasConditions(input))
        val cycle = assertNotNull(input[ReportLlmInput.CYCLE]).jsonObject
        assertEquals(58, cycle["recorded_days"]?.jsonPrimitive?.content?.toInt())
        val luteal = assertNotNull(cycle["luteal"]).jsonObject
        assertEquals(0.0, luteal["time_in_range_pct"]?.jsonPrimitive?.content?.toDouble())
        assertEquals(0.85, luteal["wcycle_isf_multiplier_ratio"]?.jsonPrimitive?.content?.toDouble())
        assertEquals(34.0, luteal["pump_total_u_per_day"]?.jsonPrimitive?.content?.toDouble())
        val conditions = assertNotNull(input[ReportLlmInput.CONDITIONS]).jsonObject
        val declared = assertNotNull(conditions["declared_now"]).jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("hidradenitis_active", "endometriosis"), declared)
        val highlights = assertNotNull(input["highlights"]).jsonArray.map { it.jsonObject["type"]?.jsonPrimitive?.content }
        assertTrue("cycle_phase_time_in_range" in highlights, highlights.toString())
        // No date, no cycle day, no tracking mode, no contraceptive.
        val text = ReportLlmInput.text(input)
        listOf("2026", "cycle_day", "tracking", "contraceptive").forEach { word -> assertFalse(word in text, "'$word' in $text") }
    }

    private fun answer(vararg causes: ReportAiCause) = ReportAiInterpretation("x", causes.toList(), emptyList(), emptyList())

    private fun issues(input: JsonObject, vararg causes: ReportAiCause) = ReportPlanGuard.check(answer(*causes), input)

    @Test
    fun `the cycle may be a cause only when its block is sent and the cause cites it`() {
        val without = ReportLlmInput.build(withConditions)
        val with = ReportLlmInput.build(withConditions, includeConditions = true)
        val onCycle = ReportAiCause("Glucose is higher in the luteal phase.", 0.0, "cycle.luteal.time_in_range_pct")
        val onGlucose = ReportAiCause("Glucose is higher in the luteal phase.", 0.0, "glucose.time_in_range_pct")
        assertTrue(issues(without, onGlucose).any { "'luteal' is not in the data" in it.detail })
        assertTrue(issues(with, onGlucose).any { "INPUT.cycle" in it.detail })
        assertEquals(emptyList(), issues(with, onCycle))
        // The same for the conditions; and a cause on the conditions block may name an illness.
        val flare = ReportAiCause("Une maladie inflammatoire active peut jouer.", 0.0, "glucose.time_in_range_pct")
        assertTrue(issues(without, flare).isNotEmpty())
        assertTrue(issues(with, flare).any { "INPUT.conditions" in it.detail })
        val onConditions = ReportAiCause("Une maladie inflammatoire active peut jouer.", 3.0, "conditions.min_valid_days_per_status")
        assertEquals(emptyList(), issues(with, onConditions))
        // Fever stays outside the data, whatever is cited.
        val fever = ReportAiCause("A fever with the flare.", 3.0, "conditions.min_valid_days_per_status")
        assertTrue(issues(with, fever).any { "'fever' is not in the data" in it.detail })
    }

    @Test
    fun `common glucose words are not read as the cycle or a condition`() {
        val without = ReportLlmInput.build(withConditions)
        val dawn = ReportAiCause("Morning hormones raise glucose before breakfast.", 0.0, "glucose.time_in_range_pct")
        val surge = ReportAiCause("Les poussées glycémiques suivent les règles de la boucle.", 0.0, "glucose.time_in_range_pct")
        assertTrue(issues(without, dawn).none { "hormones" in it.detail }, issues(without, dawn).toString())
        assertTrue(issues(without, surge).none { "poussées" in it.detail || "règles" in it.detail }, issues(without, surge).toString())
    }

    @Test
    fun `the result says whether the cycle and condition numbers were sent`() = runTest {
        val prompts = mutableListOf<String>()
        val interpreter = ReportAiInterpreter(
            backend = { ReportAiBackend("Gemini", "m") { prompt -> prompts += prompt; LlmTextResult.Ok(GOOD) } },
            now = { 1L }
        )
        val off = assertIs<ReportAiOutcome.Validated>(interpreter.interpret(sample, ReportAiLanguage.ENGLISH)).result
        assertFalse(off.conditionsIncluded)
        assertFalse("\"cycle\"" in prompts.last())
        val on = assertIs<ReportAiOutcome.Validated>(interpreter.interpret(sample, ReportAiLanguage.ENGLISH, includeConditions = true)).result
        assertTrue(on.conditionsIncluded)
        assertTrue("\"cycle\"" in prompts.last())
        // Two different inputs: the second press was a new request, not the cached text.
        assertEquals(2, prompts.size)
        // A report with no cycle and no condition: nothing to include, so not "included".
        val none = assertIs<ReportAiOutcome.Validated>(interpreter.interpret(SampleReports.full(), ReportAiLanguage.ENGLISH, includeConditions = true)).result
        assertFalse(none.conditionsIncluded)
    }

    @Test
    fun `a cause on the cycle has a readable reference`() {
        val english = SampleReports.resolver(null)
        val label = assertNotNull(ReportAiTexts.referenceLabel("cycle.luteal.time_in_range_pct", SampleReports.format))
        assertEquals("Luteal phase: Time in range", ReportTexts.resolve(label, english))
        val flare = assertNotNull(ReportAiTexts.referenceLabel("conditions.inflammation.flare.mean_mgdl", SampleReports.format))
        assertEquals("Hidradenitis: flare: Mean glucose", ReportTexts.resolve(flare, english))
        val french = SampleReports.resolver("fr")
        assertEquals("Phase lutéale : Temps dans la cible", ReportTexts.resolve(label, french))
        val cause = ReportAiCause("x", 0.0, "cycle.luteal.time_in_range_pct")
        val value = english(ApsStrings.aimi_report_percent.withArgs(0.0))
        assertEquals("Ref.: Luteal phase: Time in range - $value", ReportAiTexts.referenceText(cause, SampleReports.format, english).replace('–', '-'))
        assertTrue(CyclePhase.LUTEAL in withConditions.cycle?.phases.orEmpty().map { it.phase })
    }

    private companion object {

        val GOOD = """
            {
              "summary": "Time in range is 68.4 % over 28 days.",
              "causes": [
                {"text": "4 of the 6 hypos start in the same night window.", "evidence_value": 4, "evidence_path": "highlights[0].count"}
              ],
              "discussion_points": ["Are the 4 night hypos linked to the evening?"],
              "questions_for_doctor": ["Is a time below 70 mg/dL of 3.7 % a problem?"]
            }
        """.trimIndent()
    }
}
