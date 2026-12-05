package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.ConditionSamples
import app.aaps.plugins.aps.openAPSAIMI.report.Highlight
import app.aaps.plugins.aps.openAPSAIMI.report.ReportConditionsNow
import app.aaps.plugins.aps.openAPSAIMI.report.ReportEngine
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.RecordingPainter
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.ReportPdfLayout
import app.aaps.plugins.aps.openAPSAIMI.report.pdf.SampleReports
import app.aaps.plugins.aps.openAPSAIMI.wcycle.VerneuilStatus
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The cycle and condition sections on the screen texts and in the PDF. Synthetic data only. */
class ReportConditionSectionsTest {

    private val first = LocalDate(2026, 9, 1)
    private val format = SampleReports.format

    private fun report(days: Int, now: ReportConditionsNow): AimiReport {
        val phases = (ConditionSamples.cyclePhases(28) + ConditionSamples.cyclePhases(30)).take(days)
        val dates = phases.indices.map { first.plus(DatePeriod(days = it)) }
        return ReportEngine.build(ReportPeriod.MONTHS_2, dates, ConditionSamples.cycleDays(first, phases), emptyList(), now)
    }

    private fun lines(group: ReportBodyGroup): List<TextRef> = listOf(group.title) + group.lines.flatMap { line ->
        when (line) {
            is ReportBodyLine.Row      -> listOf(line.label, line.value)
            is ReportBodyLine.Coverage -> listOf(line.text)
            is ReportBodyLine.Text     -> listOf(line.text)
            is ReportBodyLine.Table    -> line.header + line.rows.flatten()
        }
    }

    @Test
    fun `every text of the cycle and condition sections resolves in both languages`() {
        val full = report(58, ReportConditionsNow(wcycleEnabled = true, verneuil = VerneuilStatus.FLARE, thyroidModuleEnabled = true, endometriosisEnabled = true))
        val cycle = assertNotNull(full.cycle)
        val conditions = assertNotNull(full.conditions)
        val groups = ReportTexts.cyclePhaseGroups(cycle, format) + ReportTexts.cycleComparison(cycle) + ReportTexts.conditionsDeclared(conditions) +
            ReportTexts.conditionGroups(conditions, format, full.period.days)
        val refs = groups.flatMap { lines(it) } + ReportTexts.cycleOverview(cycle, full.period.days).flatMap { lines(ReportBodyGroup(ApsStrings.aimi_report_section_cycle, listOf(it))) } +
            ReportTexts.cycleIntro() + ReportTexts.conditionsIntro() + full.highlights.map { ReportTexts.highlight(it, format) { h -> "h$h" } }
        listOf(null, "fr").forEach { locale ->
            val text = SampleReports.resolver(locale)
            refs.forEach { ref ->
                val resolved = ReportTexts.resolve(ref, text)
                assertFalse(Regex("""%\d+\$""").containsMatchIn(resolved), resolved)
                assertFalse("aimi_report_" in resolved, resolved)
                assertFalse("Named(" in resolved, resolved)
            }
        }
        val english = SampleReports.resolver(null)
        val table = ReportTexts.cycleComparison(cycle).lines.filterIsInstance<ReportBodyLine.Table>().single()
        assertEquals(listOf("Cycle", "Mens.", "Foll.", "Ovul.", "Lut."), table.header.map { english(it) })
        // The decimal sign follows the locale of the test machine, so the per cent is built with the same template.
        val full100 = english(ApsStrings.aimi_report_percent.withArgs(100.0))
        assertEquals(listOf("Cycle 1", full100, full100, full100, english(ApsStrings.aimi_report_percent.withArgs(0.0))), table.rows.first().map { english(it) })
        val sentence = ReportTexts.resolve(ReportTexts.highlight(full.highlights.first { it is Highlight.CyclePhaseInRange }, format) { "h$it" }, english)
        assertTrue("during the luteal phase" in sentence, sentence)
    }

    @Test
    fun `a phase under the minimum shows not enough data`() {
        val few = report(7, ReportConditionsNow(wcycleEnabled = true))
        val groups = ReportTexts.cyclePhaseGroups(assertNotNull(few.cycle), format)
        val luteal = groups.last()
        assertEquals(ApsStrings.aimi_report_cycle_phase_luteal, luteal.title)
        val inRange = luteal.lines.filterIsInstance<ReportBodyLine.Row>().first { it.label == ApsStrings.aimi_report_group_in_range }
        assertEquals(ApsStrings.aimi_report_body_not_enough, inRange.value)
        val comparison = ReportTexts.cycleComparison(assertNotNull(few.cycle)).lines.single()
        assertTrue(comparison is ReportBodyLine.Coverage)
    }

    @Test
    fun `the PDF has the cycle and condition sections only when they are used`() {
        val english = SampleReports.resolver(null)
        val with = SampleReports.full().let { sample ->
            val built = report(58, ReportConditionsNow(wcycleEnabled = true, endometriosisEnabled = true))
            sample.copy(cycle = built.cycle, conditions = built.conditions)
        }
        val painter = RecordingPainter()
        ReportPdfLayout(painter, english, format).draw(with, generatedAtMs = 1L)
        val texts = painter.texts.map { it.text }
        assertTrue(english(ApsStrings.aimi_report_section_cycle) in texts)
        assertTrue(english(ApsStrings.aimi_report_section_conditions) in texts)
        assertTrue(english(ApsStrings.aimi_report_cycle_phase_luteal) in texts)
        assertTrue(english(ApsStrings.aimi_report_cycle_compare_title) in texts)
        assertTrue("Cycle 2" in texts, texts.toString())
        assertTrue(english(ApsStrings.aimi_report_legend_cycle) in texts)
        val without = RecordingPainter()
        ReportPdfLayout(without, english, format).draw(SampleReports.full(), generatedAtMs = 1L)
        val plain = without.texts.map { it.text }
        assertFalse(english(ApsStrings.aimi_report_section_cycle) in plain)
        assertFalse(english(ApsStrings.aimi_report_section_conditions) in plain)
        assertFalse(english(ApsStrings.aimi_report_legend_cycle) in plain)
    }

    @Test
    fun `the cycle legend line is added only with the cycle section`() {
        assertFalse(ApsStrings.aimi_report_legend_cycle in ReportTexts.legend(format))
        assertTrue(ApsStrings.aimi_report_legend_cycle in ReportTexts.legend(format, withCycle = true))
    }
}
