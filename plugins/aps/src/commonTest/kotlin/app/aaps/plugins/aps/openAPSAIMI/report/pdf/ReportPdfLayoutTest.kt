package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportGeometry
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Synthetic reports only (see [SampleReports]): no real person's data. */
class ReportPdfLayoutTest {

    private val format = SampleReports.format

    private val english = SampleReports.resolver(null)

    private fun resolver(locale: String?) = SampleReports.resolver(locale)

    private fun fullReport(hypoCount: Int = 6, hyperCount: Int = 4) = SampleReports.full(hypoCount, hyperCount)

    private val emptyReport = SampleReports.empty

    private class Drawn(val painter: RecordingPainter, val pages: Int)

    private fun draw(
        report: AimiReport,
        text: (TextRef) -> String = english,
        extra: List<ReportPdfExtraSection> = emptyList()
    ): Drawn {
        val painter = RecordingPainter()
        val pages = ReportPdfLayout(painter, text, format).draw(report, generatedAtMs = 1_700_000_000_000L, extraSections = extra)
        return Drawn(painter, pages)
    }

    private fun Drawn.textsOn(page: Int): List<String> = painter.texts.filter { it.page == page }.map { it.text }

    private fun Drawn.allTexts(): List<String> = painter.texts.map { it.text }

    private fun assertWellFormed(drawn: Drawn, text: (TextRef) -> String = english) {
        assertEquals(drawn.pages, drawn.painter.pages, "one newPage() per page")
        // Every page has the footer with its own number and the total.
        for (page in 1..drawn.pages) {
            val texts = drawn.textsOn(page)
            assertTrue(text(ApsStrings.aimi_report_pdf_page.withArgs(page, drawn.pages)) in texts, "page number on page $page: $texts")
            assertTrue(text(ApsStrings.aimi_report_pdf_footer) in texts, "footer note on page $page")
        }
        // Nothing is drawn outside the margins.
        val left = ReportPage.MARGIN - EPSILON
        val top = ReportPage.MARGIN - EPSILON
        val right = ReportPage.WIDTH - ReportPage.MARGIN + EPSILON
        val bottom = ReportPage.HEIGHT - ReportPage.MARGIN + EPSILON
        drawn.painter.ops.forEach { op ->
            val (x1, y1, x2, y2) = op.bounds
            assertTrue(x1 >= left && y1 >= top && x2 <= right && y2 <= bottom, "outside the margins: $op")
        }
    }

    /** The parts of the AGP: its bands and median (paths) and its dashed lines (hour grid and targets). */
    private fun agpOps(drawn: Drawn): List<RecordingPainter.Op> =
        drawn.painter.ops.filter { it is RecordingPainter.Path || (it is RecordingPainter.Line && it.dashed) }

    /** The bars of the hypo risk chart: the only rectangles this narrow. */
    private fun riskBarOps(drawn: Drawn): List<RecordingPainter.Op> {
        val barWidth = (ReportPage.CONTENT_WIDTH - ReportPdfLayout.AXIS_WIDTH) / ReportGeometry.HOURS * ReportPdfLayout.BAR_SHARE_OF_SLOT
        return drawn.painter.ops.filter { it is RecordingPainter.Rect && abs(it.width - barWidth) < EPSILON }
    }

    @Test
    fun `a full report is well formed and has every section`() {
        val drawn = draw(fullReport())
        assertWellFormed(drawn)
        val texts = drawn.allTexts()
        listOf(
            ApsStrings.aimi_report_title,
            ApsStrings.aimi_report_section_glucose,
            ApsStrings.aimi_report_section_hypo_risk,
            ApsStrings.aimi_report_agp_title,
            ApsStrings.aimi_report_section_events,
            ApsStrings.aimi_report_pdf_hypo_list,
            ApsStrings.aimi_report_pdf_hyper_list,
            ApsStrings.aimi_report_section_insulin,
            ApsStrings.aimi_report_section_meals,
            ApsStrings.aimi_report_section_health,
            ApsStrings.aimi_report_section_ml,
            ApsStrings.aimi_report_section_highlights,
            ApsStrings.aimi_report_section_legend,
            ApsStrings.aimi_report_legend_hypo,
            ApsStrings.aimi_report_legend_hyper,
            ApsStrings.aimi_report_legend_counts
        ).forEach { ref -> assertTrue(english(ref) in texts, "missing ${(ref as TextRef.Named).name}") }
        // The title is on the first page.
        assertTrue(english(ApsStrings.aimi_report_title) in drawn.textsOn(1))
        // The charts are drawn.
        assertTrue(agpOps(drawn).isNotEmpty())
        assertTrue(riskBarOps(drawn).isNotEmpty())
        // No placeholder is left unfilled.
        assertEquals(emptyList<String>(), texts.filter { Regex("""%\d+\$""").containsMatchIn(it) })
    }

    @Test
    fun `no chart is split between pages wherever the page break falls`() {
        // A longer header pushes everything below it down, so the page break falls on every part of the charts in turn.
        for (extraLines in 0..60) {
            val text: (TextRef) -> String = { ref ->
                val value = english(ref)
                if ((ref as TextRef.Named).name == "aimi_report_units_note") value + "\n.".repeat(extraLines) else value
            }
            val drawn = draw(fullReport(), text)
            assertWellFormed(drawn, text)
            assertEquals(1, agpOps(drawn).map { it.page }.toSet().size, "AGP split with $extraLines lines")
            assertEquals(1, riskBarOps(drawn).map { it.page }.toSet().size, "hypo risk chart split with $extraLines lines")
            // The heading of a section is never alone at the bottom of a page.
            val footer = setOf(text(ApsStrings.aimi_report_pdf_footer)) + (1..drawn.pages).map { text(ApsStrings.aimi_report_pdf_page.withArgs(it, drawn.pages)) }
            val body = drawn.painter.texts.filterNot { it.text in footer }
            body.filter { it.style == ReportPdfLayout.HEADING }.forEach { heading ->
                val next = body.firstOrNull { it.y > heading.y && it.page == heading.page }
                assertTrue(next != null, "heading '${heading.text}' alone at the end of page ${heading.page} with $extraLines lines")
            }
        }
    }

    @Test
    fun `a long report with many episodes makes several pages`() {
        val drawn = draw(fullReport(hypoCount = 160, hyperCount = 60))
        assertWellFormed(drawn)
        assertTrue(drawn.pages >= 4, "pages: ${drawn.pages}")
        // Every hypo is listed, once.
        val rows = drawn.allTexts().filter { it.startsWith("t") && "lowest" in it }
        assertEquals(160, rows.size)
        assertEquals(40, rows.count { "(severe)" in it })
    }

    @Test
    fun `a short report fits on fewer pages than a long one`() {
        val short = draw(fullReport(hypoCount = 0, hyperCount = 0))
        val long = draw(fullReport(hypoCount = 160, hyperCount = 60))
        assertWellFormed(short)
        assertTrue(short.pages < long.pages)
        assertFalse(english(ApsStrings.aimi_report_pdf_hypo_list) in short.allTexts(), "no empty list section")
    }

    @Test
    fun `a report without sensor data is one valid page with the low data notice`() {
        val drawn = draw(emptyReport)
        assertWellFormed(drawn)
        assertEquals(1, drawn.pages)
        val texts = drawn.allTexts()
        assertTrue(english(ApsStrings.aimi_report_low_coverage_warning) in texts)
        assertTrue(english(ApsStrings.aimi_report_no_glucose) in texts)
        assertTrue(english(ApsStrings.aimi_report_insulin_none) in texts)
        // Counts of zero over days without data would read like a good result: they are left out.
        assertFalse(english(ApsStrings.aimi_report_section_events) in texts)
        assertTrue(agpOps(drawn).isEmpty())
        assertTrue(riskBarOps(drawn).isEmpty())
    }

    @Test
    fun `the texts come in the language given`() {
        val french = resolver("fr")
        val drawn = draw(fullReport(), french)
        assertWellFormed(drawn, french)
        val texts = drawn.allTexts()
        assertTrue("Rapport AIMI" in texts, "French title")
        assertTrue("Page 1 sur ${drawn.pages}" in drawn.textsOn(1))
        assertFalse(english(ApsStrings.aimi_report_section_legend) in texts, "no English heading in the French PDF")
    }

    @Test
    fun `an extra section is drawn before the words explained`() {
        val drawn = draw(fullReport(), extra = listOf(ReportPdfExtraSection("Extra title", listOf(ReportPdfExtraBlock.Paragraph("First paragraph."), ReportPdfExtraBlock.Bullet("Second paragraph.")))))
        assertWellFormed(drawn)
        val texts = drawn.painter.texts
        val extra = texts.indexOfFirst { it.text == "Extra title" }
        val legend = texts.indexOfFirst { it.text == english(ApsStrings.aimi_report_section_legend) }
        assertTrue(extra in 0 until legend, "extra at $extra, legend at $legend")
        assertTrue(texts.any { it.text == "Second paragraph." })
    }

    private companion object {

        const val EPSILON = 0.01f
    }
}
