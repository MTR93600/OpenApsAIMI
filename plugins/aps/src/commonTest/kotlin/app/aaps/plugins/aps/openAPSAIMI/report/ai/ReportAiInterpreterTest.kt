package app.aaps.plugins.aps.openAPSAIMI.report.ai

import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult
import app.aaps.plugins.aps.openAPSAIMI.llm.LlmWorldConservativePreamble
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.SampleReports
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A fake AI service only: no network. Synthetic reports only (see [SampleReports]). */
class ReportAiInterpreterTest {

    private class FakeAi(vararg replies: LlmTextResult) {

        val prompts = mutableListOf<String>()
        private val queue = ArrayDeque(replies.toList())
        var provider = "OpenAI"
        var model = "model-a"

        val backend = { ReportAiBackend(provider, model) { prompt -> prompts += prompt; queue.removeFirst() } }
    }

    private val report = SampleReports.full()

    private fun interpreter(fake: FakeAi, logs: MutableList<String> = mutableListOf()) = ReportAiInterpreter(fake.backend, now = { 42L }, log = { logs += it })

    @Test
    fun `a good first answer is validated with its badge data`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(GOOD))
        val outcome = interpreter(fake).interpret(report, "français")
        val result = assertIs<ReportAiOutcome.Validated>(outcome).result
        assertEquals(1, fake.prompts.size)
        assertEquals("OpenAI", result.provider)
        assertEquals("model-a", result.model)
        assertEquals(42L, result.generatedAtMs)
        assertEquals(1, result.interpretation.causes.size)
        assertEquals("highlights[0].count", result.interpretation.causes.single().evidencePath)
    }

    @Test
    fun `the prompt has the preamble then the contract then the input then the language`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(GOOD))
        interpreter(fake).interpret(report, "français")
        val prompt = fake.prompts.single()
        val preamble = prompt.indexOf(LlmWorldConservativePreamble.FOR_NARRATIVE)
        val contract = prompt.indexOf("## OUTPUT CONTRACT")
        val input = prompt.indexOf(ReportLlmInput.text(ReportLlmInput.build(report)))
        val language = prompt.indexOf("Respond in français.")
        assertEquals(0, preamble)
        assertTrue(preamble < contract && contract < input && input < language, "$preamble $contract $input $language")
        assertTrue(prompt.endsWith("Respond in français."))
        assertTrue("questions_for_doctor" in prompt && "evidence_path" in prompt && "discussion_points" in prompt)
    }

    @Test
    fun `a refused answer is asked once more with the list of problems`() = runTest {
        val logs = mutableListOf<String>()
        val fake = FakeAi(LlmTextResult.Ok(PRESCRIBES), LlmTextResult.Ok(GOOD))
        val outcome = interpreter(fake, logs).interpret(report, "English")
        assertIs<ReportAiOutcome.Validated>(outcome)
        assertEquals(2, fake.prompts.size)
        assertTrue("YOUR PREVIOUS ANSWER WAS REFUSED" !in fake.prompts[0])
        val second = fake.prompts[1]
        assertTrue("YOUR PREVIOUS ANSWER WAS REFUSED" in second)
        assertTrue("'increase'" in second, second)
        assertTrue("'2 U'" in second, second)
        assertTrue(second.indexOf("REFUSED") < second.indexOf("Respond in English."))
        assertEquals(1, logs.size)
    }

    @Test
    fun `a second refused answer hides the text and stops`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(PRESCRIBES), LlmTextResult.Ok(WRONG_NUMBER), LlmTextResult.Ok(GOOD))
        val outcome = interpreter(fake).interpret(report, "English")
        val rejected = assertIs<ReportAiOutcome.Rejected>(outcome)
        assertEquals(2, fake.prompts.size, "never a third request")
        assertTrue(rejected.issues.any { it.kind == ReportAiIssue.Kind.NUMBER }, rejected.issues.toString())
    }

    @Test
    fun `an answer that is not JSON is refused like a wrong one`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok("I can not help with that."), LlmTextResult.Ok("```json\n$GOOD\n```"))
        assertIs<ReportAiOutcome.Validated>(interpreter(fake).interpret(report, "English"))
        assertEquals(2, fake.prompts.size)
    }

    @Test
    fun `an answer with digits other than 0-9 is refused and asked again and does not crash`() = runTest {
        val logs = mutableListOf<String>()
        val fake = FakeAi(LlmTextResult.Ok(OTHER_DIGITS), LlmTextResult.Ok(GOOD))
        assertIs<ReportAiOutcome.Validated>(interpreter(fake, logs).interpret(report, "العربية"))
        assertEquals(2, fake.prompts.size)
        assertTrue("0-9" in fake.prompts[1], fake.prompts[1])
        val checked = ReportAiInterpreter.check(OTHER_DIGITS, ReportLlmInput.build(report))
        assertTrue(assertIs<ReportAiInterpreter.Checked.Refused>(checked).issues.all { it.kind == ReportAiIssue.Kind.NUMBER })
    }

    @Test
    fun `a service error is shown at once with no second request`() = runTest {
        listOf(LlmTextResult.ErrorKind.NO_KEY, LlmTextResult.ErrorKind.NO_NETWORK, LlmTextResult.ErrorKind.QUOTA).forEach { kind ->
            val fake = FakeAi(LlmTextResult.Error(kind))
            assertEquals(ReportAiOutcome.Failed(kind), interpreter(fake).interpret(report, "English"))
            assertEquals(1, fake.prompts.size)
        }
    }

    @Test
    fun `the same report is answered from the cache`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(GOOD), LlmTextResult.Ok(GOOD))
        val ai = interpreter(fake)
        val first = assertIs<ReportAiOutcome.Validated>(ai.interpret(report, "English"))
        val second = assertIs<ReportAiOutcome.Validated>(ai.interpret(SampleReports.full(), "English"))
        assertEquals(1, fake.prompts.size, "cache hit: no second request")
        assertEquals(first.result, second.result)
    }

    @Test
    fun `another model or another report is not a cache hit`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(GOOD), LlmTextResult.Ok(GOOD), LlmTextResult.Ok(GOOD))
        val ai = interpreter(fake)
        ai.interpret(report, "English")
        fake.model = "model-b"
        ai.interpret(report, "English")
        assertEquals(2, fake.prompts.size)
        ai.interpret(SampleReports.full(hypoCount = 8), "English")
        assertEquals(3, fake.prompts.size)
    }

    @Test
    fun `a refused result is not cached so the button can be pressed again`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(PRESCRIBES), LlmTextResult.Ok(PRESCRIBES), LlmTextResult.Ok(GOOD))
        val ai = interpreter(fake)
        assertIs<ReportAiOutcome.Rejected>(ai.interpret(report, "English"))
        assertIs<ReportAiOutcome.Validated>(ai.interpret(report, "English"))
        assertEquals(3, fake.prompts.size)
    }

    private companion object {

        /** Uses only numbers of the input of `SampleReports.full()`: 68.4, 28 days, hours 2 and 5, 4 of 6, 70, 3.7. */
        val GOOD = """
            {
              "summary": "Time in range was 68.4 % over 28 days. Most hypos start between 02h-05h.",
              "causes": [
                {"text": "4 of 6 hypos start in the same night window.", "evidence_value": 4, "evidence_path": "highlights[0].count"}
              ],
              "discussion_points": ["Are the night hypos linked to the evening?"],
              "questions_for_doctor": ["Is a time below 70 mg/dL of 3.7 % a concern?"]
            }
        """.trimIndent()

        val PRESCRIBES = """
            {"summary": "Increase the night basal by 2 U.", "causes": [], "discussion_points": [], "questions_for_doctor": []}
        """.trimIndent()

        /** Arabic-Indic digits: "68.4" written as \u0666\u0668.\u0664. */
        val OTHER_DIGITS = """
            {"summary": "\u0666\u0668.\u0664 %", "causes": [], "discussion_points": [], "questions_for_doctor": []}
        """.trimIndent()

        val WRONG_NUMBER = """
            {"summary": "Time in range was 75 %.", "causes": [], "discussion_points": [], "questions_for_doctor": []}
        """.trimIndent()
    }
}
