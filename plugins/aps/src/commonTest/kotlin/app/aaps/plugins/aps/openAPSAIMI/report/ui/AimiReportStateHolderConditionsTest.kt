package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiOutcome
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.SampleReports
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The box "include cycle and inflammatory disease data in the AI analysis". A fake setting only. */
class AimiReportStateHolderConditionsTest {

    private class FakeSetting(var value: Boolean) {

        val writes = mutableListOf<Boolean>()

        val actions = ReportAiActions(
            enabled = { true },
            interpret = { ReportAiOutcome.Failed(LlmTextResult.ErrorKind.NO_KEY) },
            includeConditions = { value },
            setIncludeConditions = { writes += it; value = it }
        )
    }

    @Test
    fun `the box starts from the setting and writes it`() = runTest {
        val setting = FakeSetting(value = false)
        val holder = AimiReportStateHolder({ _, _ -> SampleReports.full() }, this, { 0L }, ai = setting.actions)
        assertFalse(holder.includeConditionsInAi.value)
        holder.setIncludeConditionsInAi(true)
        assertTrue(holder.includeConditionsInAi.value)
        assertEquals(listOf(true), setting.writes)
        // A later screen starts from the stored choice.
        val again = AimiReportStateHolder({ _, _ -> SampleReports.full() }, this, { 0L }, ai = setting.actions)
        assertTrue(again.includeConditionsInAi.value)
    }

    @Test
    fun `without AI actions the box is off and writes nothing`() = runTest {
        val holder = AimiReportStateHolder({ _, _ -> SampleReports.full() }, this, { 0L })
        holder.setIncludeConditionsInAi(true)
        assertFalse(holder.includeConditionsInAi.value)
    }
}
