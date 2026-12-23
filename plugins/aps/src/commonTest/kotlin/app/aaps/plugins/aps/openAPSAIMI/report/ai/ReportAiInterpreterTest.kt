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
        val fake = FakeAi(LlmTextResult.Ok(GOOD_FR))
        val outcome = interpreter(fake).interpret(report, ReportAiLanguage.FRENCH)
        val result = assertIs<ReportAiOutcome.Validated>(outcome).result
        assertEquals(1, fake.prompts.size)
        assertEquals("OpenAI", result.provider)
        assertEquals("model-a", result.model)
        assertEquals(42L, result.generatedAtMs)
        assertEquals(ReportAiLanguage.FRENCH, result.language)
        assertEquals(1, result.interpretation.causes.size)
        assertEquals("highlights[0].count", result.interpretation.causes.single().evidencePath)
    }

    @Test
    fun `the prompt has the language near the top and at the end`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(GOOD_FR))
        interpreter(fake).interpret(report, ReportAiLanguage.FRENCH)
        val prompt = fake.prompts.single()
        val line = "Write every text value in French (fr). Keep the JSON keys in English."
        assertEquals(line, ReportAiPrompt.languageLine(ReportAiLanguage.FRENCH))
        val preamble = prompt.indexOf(LlmWorldConservativePreamble.FOR_NARRATIVE)
        val top = prompt.indexOf(line)
        val context = prompt.indexOf("## CONTEXT")
        val contract = prompt.indexOf("## OUTPUT CONTRACT")
        val input = prompt.indexOf(ReportLlmInput.text(ReportLlmInput.build(report)))
        val end = prompt.lastIndexOf(line)
        assertEquals(0, preamble)
        assertTrue(preamble < top && top < context && context < contract && contract < input && input < end, "$preamble $top $context $contract $input $end")
        assertTrue(prompt.endsWith(line))
        assertTrue("questions_for_doctor" in prompt && "evidence_path" in prompt && "discussion_points" in prompt)
    }

    @Test
    fun `the prompt gives the closed loop context and the plan`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(GOOD))
        interpreter(fake).interpret(report, ReportAiLanguage.ENGLISH)
        val prompt = fake.prompts.single()
        listOf(
            "AIMI is a closed loop",
            "SMB and temporary basal are automatic",
            "0 U a day of user boluses can be normal",
            "INPUT.not_recorded names what is not recorded",
            "Do not interpret or guess these items",
        ).forEach { assertTrue(it in prompt, it) }
        val plan = prompt.substring(prompt.indexOf("## PLAN"), prompt.indexOf("## RULES"))
        val steps = listOf("The glucose result", "The hypos: when", "How the loop delivered the insulin", "The limits of the data")
        assertEquals(steps.sortedBy { plan.indexOf(it) }, steps, "the summary plan keeps its order")
        steps.forEach { assertTrue(it in plan, it) }
        assertTrue("basal_delivered_vs_profile_ratio" in plan && "smb_share_of_total_pct" in plan, plan)
        assertTrue("causes: 2 to 4" in plan && "a different section of INPUT" in plan, plan)
        assertTrue("(digestion, illness, fever, alcohol) are never a cause" in plan, plan)
        assertTrue("ONLY when their block is in INPUT.body" in plan && "sleep (body.sleep, body.sleep_and_next_day)" in plan, plan)
        assertTrue("Only when INPUT.body, INPUT.cycle or INPUT.conditions exist" in plan, plan)
        assertTrue("The menstrual cycle may be a cause ONLY when INPUT.cycle exists" in plan, plan)
        assertTrue("always call it \"possible stress\"" in prompt, prompt)
        // A discussion point is grounded, a question for the doctor is not required to be: the prompt has to say
        // which is which, or the model writes questions that the number guard then refuses.
        assertTrue("Every discussion point quotes at least one number of INPUT" in plan, plan)
        assertTrue("A question for the doctor does not have to" in plan, plan)
        // Rule 3 names plain counts, not only fractions and multipliers. Its old examples were all quantifiers, and
        // the model read the rule as being about those: it wrote "quatre-vingt-dix" and the answer was refused.
        assertTrue("Never spell one, not even a plain count" in prompt, prompt)
        listOf("huit", "vingt", "quatre-vingt-dix", "eight", "twenty", "ninety").forEach {
            assertTrue("\"$it\"" in prompt, it)
        }
    }

    @Test
    fun `an answer in English is refused when French was asked and asked again`() = runTest {
        val logs = mutableListOf<String>()
        val fake = FakeAi(LlmTextResult.Ok(GOOD), LlmTextResult.Ok(GOOD_FR))
        val outcome = interpreter(fake, logs).interpret(report, ReportAiLanguage.FRENCH)
        assertIs<ReportAiOutcome.Validated>(outcome)
        assertEquals(2, fake.prompts.size)
        assertTrue("wrong language" in fake.prompts[1], fake.prompts[1])
        val refused = ReportAiInterpreter.check(GOOD, ReportLlmInput.build(report), ReportAiLanguage.FRENCH)
        val issues = assertIs<ReportAiInterpreter.Checked.Refused>(refused).issues
        assertEquals(listOf(ReportAiIssue.Kind.FORMAT), issues.map { it.kind })
        assertTrue(issues.single().detail.startsWith("wrong language"), issues.toString())
        // The same English answer passes when English was asked.
        assertIs<ReportAiInterpreter.Checked.Passed>(ReportAiInterpreter.check(GOOD, ReportLlmInput.build(report), ReportAiLanguage.ENGLISH))
    }

    @Test
    fun `a passed cause carries the value of the input`() {
        // The answer quotes 68 for a time in range of 68.4: it passes, and the reference shows 68.4.
        val answer = GOOD.replace(
            """{"text": "4 of 6 hypos start in the same night window.", "evidence_value": 4, "evidence_path": "highlights[0].count"}""",
            """{"text": "Time in range was 68 %.", "evidence_value": 68, "evidence_path": "glucose.time_in_range_pct"}"""
        )
        val passed = assertIs<ReportAiInterpreter.Checked.Passed>(ReportAiInterpreter.check(answer, ReportLlmInput.build(report), ReportAiLanguage.ENGLISH))
        assertEquals(68.4, passed.interpretation.causes.single().evidenceValue)
    }

    @Test
    fun `a refused answer is asked once more with the list of problems`() = runTest {
        val logs = mutableListOf<String>()
        val fake = FakeAi(LlmTextResult.Ok(PRESCRIBES), LlmTextResult.Ok(GOOD))
        val outcome = interpreter(fake, logs).interpret(report, ReportAiLanguage.ENGLISH)
        assertIs<ReportAiOutcome.Validated>(outcome)
        assertEquals(2, fake.prompts.size)
        assertTrue("YOUR PREVIOUS ANSWER WAS REFUSED" !in fake.prompts[0])
        val second = fake.prompts[1]
        assertTrue("YOUR PREVIOUS ANSWER WAS REFUSED" in second)
        assertTrue("'increase'" in second, second)
        assertTrue("'2 U'" in second, second)
        assertTrue(second.indexOf("REFUSED") < second.lastIndexOf(ReportAiPrompt.languageLine(ReportAiLanguage.ENGLISH)))
        assertEquals(1, logs.size)
    }

    @Test
    fun `a second refused answer hides the text and stops`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(PRESCRIBES), LlmTextResult.Ok(WRONG_NUMBER), LlmTextResult.Ok(GOOD))
        val outcome = interpreter(fake).interpret(report, ReportAiLanguage.ENGLISH)
        val rejected = assertIs<ReportAiOutcome.Rejected>(outcome)
        assertEquals(2, fake.prompts.size, "never a third request")
        assertTrue(rejected.issues.any { it.kind == ReportAiIssue.Kind.NUMBER }, rejected.issues.toString())
    }

    @Test
    fun `an answer that is not JSON is refused like a wrong one`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok("I can not help with that."), LlmTextResult.Ok("```json\n$GOOD\n```"))
        assertIs<ReportAiOutcome.Validated>(interpreter(fake).interpret(report, ReportAiLanguage.ENGLISH))
        assertEquals(2, fake.prompts.size)
    }

    @Test
    fun `an answer with digits other than 0-9 is refused and asked again and does not crash`() = runTest {
        val logs = mutableListOf<String>()
        val fake = FakeAi(LlmTextResult.Ok(OTHER_DIGITS), LlmTextResult.Ok(GOOD))
        assertIs<ReportAiOutcome.Validated>(interpreter(fake, logs).interpret(report, ReportAiLanguage("ar", "Arabic")))
        assertEquals(2, fake.prompts.size)
        assertTrue("0-9" in fake.prompts[1], fake.prompts[1])
        val checked = ReportAiInterpreter.check(OTHER_DIGITS, ReportLlmInput.build(report), ReportAiLanguage("ar", "Arabic"))
        assertTrue(assertIs<ReportAiInterpreter.Checked.Refused>(checked).issues.all { it.kind == ReportAiIssue.Kind.NUMBER })
    }

    @Test
    fun `a service error is shown at once with no second request`() = runTest {
        listOf(LlmTextResult.ErrorKind.NO_KEY, LlmTextResult.ErrorKind.NO_NETWORK, LlmTextResult.ErrorKind.QUOTA).forEach { kind ->
            val fake = FakeAi(LlmTextResult.Error(kind))
            assertEquals(ReportAiOutcome.Failed(kind), interpreter(fake).interpret(report, ReportAiLanguage.ENGLISH))
            assertEquals(1, fake.prompts.size)
        }
    }

    @Test
    fun `the same report is answered from the cache`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(GOOD), LlmTextResult.Ok(GOOD))
        val ai = interpreter(fake)
        val first = assertIs<ReportAiOutcome.Validated>(ai.interpret(report, ReportAiLanguage.ENGLISH))
        val second = assertIs<ReportAiOutcome.Validated>(ai.interpret(SampleReports.full(), ReportAiLanguage.ENGLISH))
        assertEquals(1, fake.prompts.size, "cache hit: no second request")
        assertEquals(first.result, second.result)
    }

    @Test
    fun `another model or another report is not a cache hit`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(GOOD), LlmTextResult.Ok(GOOD), LlmTextResult.Ok(GOOD))
        val ai = interpreter(fake)
        ai.interpret(report, ReportAiLanguage.ENGLISH)
        fake.model = "model-b"
        ai.interpret(report, ReportAiLanguage.ENGLISH)
        assertEquals(2, fake.prompts.size)
        ai.interpret(SampleReports.full(hypoCount = 8), ReportAiLanguage.ENGLISH)
        assertEquals(3, fake.prompts.size)
    }

    @Test
    fun `a refused result is not cached so the button can be pressed again`() = runTest {
        val fake = FakeAi(LlmTextResult.Ok(PRESCRIBES), LlmTextResult.Ok(PRESCRIBES), LlmTextResult.Ok(GOOD))
        val ai = interpreter(fake)
        assertIs<ReportAiOutcome.Rejected>(ai.interpret(report, ReportAiLanguage.ENGLISH))
        assertIs<ReportAiOutcome.Validated>(ai.interpret(report, ReportAiLanguage.ENGLISH))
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
              "discussion_points": ["Are the 4 night hypos linked to the evening?"],
              "questions_for_doctor": ["Is a time below 70 mg/dL of 3.7 % a concern?"]
            }
        """.trimIndent()

        /** The same answer in French. */
        val GOOD_FR = """
            {
              "summary": "Le temps dans la cible est de 68.4 % sur 28 jours. La plupart des hypos commencent entre 02h-05h.",
              "causes": [
                {"text": "4 des 6 hypos commencent dans la même fenêtre de nuit.", "evidence_value": 4, "evidence_path": "highlights[0].count"}
              ],
              "discussion_points": ["Les 4 hypos de nuit sont-elles liées au soir ?"],
              "questions_for_doctor": ["Un temps sous 70 mg/dL de 3.7 % est-il un souci ?"]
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
