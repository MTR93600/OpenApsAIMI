package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiInterpretation
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiIssue
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiOutcome
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiResult
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.SampleReports
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The AI part of the report screen, with a fake AI and a fake PDF. Synthetic reports only. */
@OptIn(ExperimentalCoroutinesApi::class)
class AimiReportStateHolderAiTest {

    private val result = ReportAiResult(
        interpretation = ReportAiInterpretation("A summary.", emptyList(), listOf("A point?"), listOf("A question?")),
        provider = "OpenAI",
        model = "model-a",
        generatedAtMs = 5L
    )

    private class FakeAi(var enabled: Boolean) {

        val asked = mutableListOf<AimiReport>()
        var reply = CompletableDeferred<ReportAiOutcome>()

        val actions = ReportAiActions(
            enabled = { enabled },
            interpret = { report ->
                asked += report
                reply.await()
            }
        )
    }

    private class FakePdf {

        val ais = mutableListOf<ReportAiResult?>()

        val actions = ReportPdfActions(
            write = { _, _, ai ->
                ais += ai
                AimiPath("/tmp/r.pdf")
            },
            share = { _, _ -> }
        )
    }

    private fun TestScope.readyHolder(ai: FakeAi?, pdf: FakePdf? = null): AimiReportStateHolder {
        val holder = AimiReportStateHolder({ _, _ -> SampleReports.full() }, backgroundScope, now = { 1L }, pdf = pdf?.actions, ai = ai?.actions)
        holder.start()
        runCurrent()
        return holder
    }

    @Test
    fun `with the setting off there is no button and nothing is sent`() = runTest {
        val ai = FakeAi(enabled = false)
        val holder = readyHolder(ai)
        assertEquals(ReportAiState.Off, holder.aiState.value)
        holder.requestAi()
        runCurrent()
        assertTrue(ai.asked.isEmpty())
        assertEquals(ReportAiState.Off, holder.aiState.value)
    }

    @Test
    fun `a screen without AI shows it as off`() = runTest {
        val holder = readyHolder(ai = null)
        assertEquals(ReportAiState.Off, holder.aiState.value)
        holder.requestAi()
        runCurrent()
        assertEquals(ReportAiState.Off, holder.aiState.value)
    }

    @Test
    fun `nothing is sent until the button is pressed`() = runTest {
        val ai = FakeAi(enabled = true)
        val holder = readyHolder(ai)
        assertEquals(ReportAiState.Idle, holder.aiState.value)
        assertTrue(ai.asked.isEmpty(), "never automatic")
    }

    @Test
    fun `a validated text is shown and checked for the PDF`() = runTest {
        val ai = FakeAi(enabled = true)
        val pdf = FakePdf()
        val holder = readyHolder(ai, pdf)
        holder.requestAi()
        runCurrent()
        assertEquals(ReportAiState.Running, holder.aiState.value)
        holder.requestAi()
        runCurrent()
        assertEquals(1, ai.asked.size, "one request at a time")
        ai.reply.complete(ReportAiOutcome.Validated(result))
        runCurrent()
        assertEquals(ReportAiState.Ready(result), holder.aiState.value)
        assertTrue(holder.includeAiInPdf.value)

        holder.exportPdf()
        runCurrent()
        assertEquals(listOf<ReportAiResult?>(result), pdf.ais)

        holder.setIncludeAiInPdf(false)
        holder.exportPdf()
        runCurrent()
        assertNull(pdf.ais.last(), "unchecked: the PDF has no AI section")
    }

    @Test
    fun `a hidden text leaves the box off and the PDF without AI`() = runTest {
        val ai = FakeAi(enabled = true)
        val pdf = FakePdf()
        val holder = readyHolder(ai, pdf)
        holder.requestAi()
        val issues = listOf(ReportAiIssue(ReportAiIssue.Kind.PRESCRIPTION, "x"))
        ai.reply.complete(ReportAiOutcome.Rejected(issues))
        runCurrent()
        assertEquals(ReportAiState.Hidden(issues), holder.aiState.value)
        assertFalse(holder.includeAiInPdf.value)
        holder.setIncludeAiInPdf(true)
        assertFalse(holder.includeAiInPdf.value, "no box without a validated text")
        holder.exportPdf()
        runCurrent()
        assertNull(pdf.ais.single())
    }

    @Test
    fun `a service error is shown and the button can be pressed again`() = runTest {
        val ai = FakeAi(enabled = true)
        val holder = readyHolder(ai)
        holder.requestAi()
        ai.reply.complete(ReportAiOutcome.Failed(LlmTextResult.ErrorKind.NO_NETWORK))
        runCurrent()
        assertEquals(ReportAiState.Failed(LlmTextResult.ErrorKind.NO_NETWORK), holder.aiState.value)
        ai.reply = CompletableDeferred()
        holder.requestAi()
        runCurrent()
        assertEquals(2, ai.asked.size)
    }

    @Test
    fun `an unexpected error is a failure and not a crash`() = runTest {
        val errors = mutableListOf<Throwable>()
        val actions = ReportAiActions(enabled = { true }, interpret = { throw IllegalStateException("boom") }, onError = { errors += it })
        val holder = AimiReportStateHolder({ _, _ -> SampleReports.full() }, backgroundScope, now = { 1L }, ai = actions)
        holder.start()
        runCurrent()
        holder.requestAi()
        runCurrent()
        assertEquals(ReportAiState.Failed(LlmTextResult.ErrorKind.HTTP), holder.aiState.value)
        assertEquals(listOf("boom"), errors.map { it.message })
    }

    @Test
    fun `another period drops the AI text of the old report`() = runTest {
        val ai = FakeAi(enabled = true)
        val holder = readyHolder(ai)
        holder.requestAi()
        runCurrent()
        holder.select(ReportPeriod.MONTHS_3)
        runCurrent()
        ai.reply.complete(ReportAiOutcome.Validated(result))
        runCurrent()
        assertEquals(ReportAiState.Idle, holder.aiState.value)
        assertFalse(holder.includeAiInPdf.value)
    }

    @Test
    fun `turning the setting off is seen on the next press`() = runTest {
        val ai = FakeAi(enabled = true)
        val holder = readyHolder(ai)
        ai.enabled = false
        holder.requestAi()
        runCurrent()
        assertEquals(ReportAiState.Off, holder.aiState.value)
        assertTrue(ai.asked.isEmpty())
    }
}
