package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportGeometry
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportRules
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportTexts
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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

    private fun Drawn.textOp(value: String): RecordingPainter.Text = assertNotNull(painter.texts.firstOrNull { it.text == value }, "no text '$value'")

    private fun footerTexts(drawn: Drawn, text: (TextRef) -> String): Set<String> =
        setOf(text(ApsStrings.aimi_report_pdf_footer)) + (1..drawn.pages).map { text(ApsStrings.aimi_report_pdf_page.withArgs(it, drawn.pages)) }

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

    /** The parts of the AGP: its bands, its median and its long dashed lines (hour grid and targets), not the legend. */
    private fun agpOps(drawn: Drawn): List<RecordingPainter.Op> = drawn.painter.ops.filter { op ->
        when (op) {
            is RecordingPainter.Path -> !op.closed || op.fill == ReportPdfLayout.AGP_WIDE || op.fill == ReportPdfLayout.AGP_NARROW
            is RecordingPainter.Line -> op.dashed && abs(op.x2 - op.x1) + abs(op.y2 - op.y1) > ReportPdfLayout.LEGEND_SAMPLE + 1f
            else                     -> false
        }
    }

    /** The bars of the hypo risk chart, in a column or over the whole width: the only rectangles this narrow. */
    private fun riskBarOps(drawn: Drawn): List<RecordingPainter.Op> {
        fun barWidth(width: Float) = (width - ReportPdfLayout.AXIS_WIDTH) / ReportGeometry.HOURS * ReportPdfLayout.BAR_SHARE_OF_SLOT
        val widths = listOf(barWidth(ReportPdfLayout.COLUMN_WIDTH), barWidth(ReportPage.CONTENT_WIDTH))
        return drawn.painter.ops.filter { op -> op is RecordingPainter.Rect && widths.any { abs(op.width - it) < EPSILON } }
    }

    /** The arrow drawn just before the label of a change, or null. True when it points up. */
    private fun arrowBefore(drawn: Drawn, label: RecordingPainter.Text): Boolean? {
        val index = drawn.painter.ops.indexOf(label)
        val path = drawn.painter.ops.getOrNull(index - 1) as? RecordingPainter.Path ?: return null
        if (path.points.size != 3) return null
        val (first, _, tip) = path.points
        return tip.y < first.y
    }

    /** The sample report, with a period before that had [inRange] per cent in range and a mean of [meanMgdl]. */
    private fun withPrevious(inRange: Double, meanMgdl: Double): AimiReport {
        val report = fullReport()
        val glucose = assertNotNull(report.glucose)
        return report.copy(previousGlucose = glucose.copy(meanMgdl = meanMgdl, bandPercent = glucose.bandPercent + (GlucoseBand.IN_RANGE to inRange)))
    }

    @Test
    fun `a full report is well formed and has every section`() {
        val drawn = draw(fullReport())
        assertWellFormed(drawn)
        val texts = drawn.allTexts()
        listOf(
            ApsStrings.aimi_report_title,
            ApsStrings.aimi_report_pdf_subtitle,
            ApsStrings.aimi_report_section_glucose,
            ApsStrings.aimi_report_pdf_tir,
            ApsStrings.aimi_report_tir_title,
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
        // The title is on the first page, with the period of comparison.
        assertTrue(english(ApsStrings.aimi_report_title) in drawn.textsOn(1))
        assertTrue(english(ApsStrings.aimi_report_pdf_compared.withArgs(28)) in drawn.textsOn(1))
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
            val footer = footerTexts(drawn, text)
            val body = drawn.painter.texts.filterNot { it.text in footer }
            body.filter { it.style == ReportPdfLayout.HEADING }.forEach { heading ->
                val next = body.firstOrNull { it.y > heading.y && it.page == heading.page }
                assertTrue(next != null, "heading '${heading.text}' alone at the end of page ${heading.page} with $extraLines lines")
            }
        }
    }

    @Test
    fun `two columns side by side move to the next page together`() {
        for (extraLines in 0..60) {
            val text: (TextRef) -> String = { ref ->
                val value = english(ref)
                if ((ref as TextRef.Named).name == "aimi_report_units_note") value + "\n.".repeat(extraLines) else value
            }
            val drawn = draw(fullReport(), text)
            assertWellFormed(drawn, text)
            listOf(
                ApsStrings.aimi_report_section_events to ApsStrings.aimi_report_section_insulin,
                ApsStrings.aimi_report_section_hypo_risk to ApsStrings.aimi_report_section_highlights,
                ApsStrings.aimi_report_section_meals to ApsStrings.aimi_report_section_health
            ).forEach { (leftRef, rightRef) ->
                val left = drawn.textOp(text(leftRef))
                val right = drawn.textOp(text(rightRef))
                assertEquals(left.page, right.page, "'${left.text}' and '${right.text}' on different pages with $extraLines lines")
                assertEquals(left.y, right.y, "'${left.text}' and '${right.text}' not side by side with $extraLines lines")
                assertTrue(right.x > left.x + ReportPdfLayout.COLUMN_WIDTH, "'${right.text}' is not in the right column")
            }
            // The ML part is in the same column as the reading aids, under them.
            val aids = drawn.textOp(text(ApsStrings.aimi_report_section_highlights))
            val ml = drawn.textOp(text(ApsStrings.aimi_report_section_ml))
            assertEquals(aids.page, ml.page)
            assertEquals(aids.x, ml.x)
            assertTrue(ml.y > aids.y)
        }
    }

    @Test
    fun `a change is shown with an arrow and a color by whether it is better`() {
        // Time in range went up from 64.0 to 68.4 and the mean went down from 160 to 152: both better.
        val better = draw(fullReport())
        val inRangeUp = better.textOp(english(ApsStrings.aimi_report_points.withArgs(4.4)))
        assertEquals(ReportPdfLayout.PILL_BETTER, inRangeUp.style)
        assertEquals(true, arrowBefore(better, inRangeUp), "arrow up")
        val meanDown = better.textOp(format.glucoseWithUnit(8.0))
        assertEquals(ReportPdfLayout.PILL_BETTER, meanDown.style)
        assertEquals(false, arrowBefore(better, meanDown), "arrow down")
        // GMI, CV and time below range did not change: grey, with no arrow.
        val same = better.painter.texts.filter { it.text == english(ApsStrings.aimi_report_pdf_delta_same) }
        assertEquals(3, same.size)
        same.forEach {
            assertEquals(ReportPdfLayout.PILL_SAME, it.style)
            assertEquals(null, arrowBefore(better, it))
        }

        // Time in range went down from 75.0 to 68.4 and the mean went up from 140 to 152: both worse.
        val worse = draw(withPrevious(inRange = 75.0, meanMgdl = 140.0))
        assertWellFormed(worse)
        val inRangeDown = worse.textOp(english(ApsStrings.aimi_report_points.withArgs(6.6)))
        assertEquals(ReportPdfLayout.PILL_WORSE, inRangeDown.style)
        assertEquals(false, arrowBefore(worse, inRangeDown), "arrow down")
        val meanUp = worse.textOp(format.glucoseWithUnit(12.0))
        assertEquals(ReportPdfLayout.PILL_WORSE, meanUp.style)
        assertEquals(true, arrowBefore(worse, meanUp), "arrow up")

        // No period before: no change is shown at all.
        val none = draw(fullReport().copy(previousGlucose = null))
        val pillStyles = setOf(ReportPdfLayout.PILL_BETTER, ReportPdfLayout.PILL_WORSE, ReportPdfLayout.PILL_SAME)
        val severe = english(ApsStrings.aimi_report_pdf_severe)
        assertEquals(emptyList(), none.painter.texts.filter { it.style in pillStyles && it.text != severe }.map { it.text })
        assertTrue(english(ApsStrings.aimi_report_pdf_compared_none) in none.allTexts())
    }

    @Test
    fun `each zone shows its consensus target on its row`() {
        val drawn = draw(fullReport())
        val expected = mapOf(
            GlucoseBand.VERY_HIGH to "Less than 5%",
            GlucoseBand.HIGH to "Less than 25%",
            GlucoseBand.IN_RANGE to "More than 70%",
            GlucoseBand.LOW to "Less than 4% (with very low)",
            GlucoseBand.VERY_LOW to "Less than 1%"
        )
        ReportRules.BANDS_HIGH_TO_LOW.forEach { band ->
            val name = drawn.textOp(english(ReportTexts.band(band, format)))
            val target = drawn.textOp(english(ReportTexts.consensusTarget(band)))
            assertEquals(expected[band], target.text)
            assertEquals(name.page, target.page, band.name)
            assertEquals(name.y, target.y, band.name)
            assertTrue(target.x > name.x, band.name)
            // The time of the zone is on the same row, so the color is never the only sign.
            val time = drawn.painter.texts.single { it.page == name.page && it.y == name.y && it.align == PdfAlign.END }
            assertEquals(english(ApsStrings.aimi_report_percent.withArgs(SampleReports.full().glucose!!.bandPercent[band])), time.text)
        }
    }

    @Test
    fun `a long report with many episodes makes several pages`() {
        val drawn = draw(fullReport(hypoCount = 160, hyperCount = 60))
        assertWellFormed(drawn)
        assertTrue(drawn.pages >= 4, "pages: ${drawn.pages}")
        // Every hypo and every long high period is a row, once: hypos last 35 minutes, high periods 95.
        val texts = drawn.allTexts()
        assertEquals(160, texts.count { it == english(ApsStrings.aimi_report_pdf_minutes.withArgs(35)) })
        assertEquals(60, texts.count { it == english(ApsStrings.aimi_report_pdf_minutes.withArgs(95)) })
        assertEquals(40, drawn.painter.texts.count { it.text == english(ApsStrings.aimi_report_pdf_severe) && it.style == ReportPdfLayout.PILL_WORSE })
        // The hypo table goes over pages, and each of its pages shows the column names again.
        val rowPages = drawn.painter.texts.filter { it.text == english(ApsStrings.aimi_report_pdf_minutes.withArgs(35)) }.map { it.page }.toSet()
        assertTrue(rowPages.size > 1, "pages: $rowPages")
        rowPages.forEach { page -> assertTrue(english(ApsStrings.aimi_report_pdf_col_lowest) in drawn.textsOn(page), "no column names on page $page") }
    }

    @Test
    fun `no page but the last is left mostly empty`() {
        val reports = listOf(fullReport(), fullReport(hypoCount = 0, hyperCount = 0), fullReport(hypoCount = 160, hyperCount = 60), fullReport(hypoCount = 25, hyperCount = 2))
        reports.forEach { report ->
            val drawn = draw(report, extra = listOf(ReportPdfExtraSection("Extra title", List(12) { ReportPdfExtraBlock.Paragraph("A paragraph of the extra section, long enough to wrap on two lines of the page.") })))
            assertWellFormed(drawn)
            val footerTop = drawn.painter.texts.first { it.text == english(ApsStrings.aimi_report_pdf_footer) }.y - ReportPdfLayout.FOOTER_RULE_GAP
            val bodyBottom = footerTop - ReportPdfLayout.FOOTER_GAP
            for (page in 1 until drawn.pages) {
                val lowest = drawn.painter.ops.filter { it.page == page && it.bounds[3] < footerTop - EPSILON }.maxOf { it.bounds[3] }
                val filled = (lowest - ReportPage.MARGIN) / (bodyBottom - ReportPage.MARGIN)
                assertTrue(filled > 1f - ReportPdfLayout.KEEP_TOGETHER_SHARE - 0.05f, "page $page of ${drawn.pages} only ${(filled * 100).toInt()} % full")
            }
        }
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
    fun `the AGP legend says what the target lines look like`() {
        val drawn = draw(fullReport())
        val texts = drawn.allTexts()
        assertTrue(english(ApsStrings.aimi_report_pdf_agp_target_high.withArgs("180 mg/dL")) in texts)
        assertTrue(english(ApsStrings.aimi_report_pdf_agp_target_low.withArgs("70 mg/dL")) in texts)
        // The target lines of the chart are dashed, orange on top and red at the bottom, as the legend says.
        val targets = drawn.painter.ops.filterIsInstance<RecordingPainter.Line>().filter { it.dashed && it.y1 == it.y2 && it.x2 - it.x1 > ReportPdfLayout.LEGEND_SAMPLE + 1f }
        val high = targets.single { it.color == ReportPdfLayout.TARGET_HIGH }
        val low = targets.single { it.color == ReportPdfLayout.TARGET_LOW }
        assertTrue(high.y1 < low.y1)
    }

    @Test
    fun `the texts come in the language given`() {
        val french = resolver("fr")
        val drawn = draw(fullReport(), french)
        assertWellFormed(drawn, french)
        val texts = drawn.allTexts()
        assertTrue("Rapport AIMI" in texts, "French title")
        assertTrue("Page 1 sur ${drawn.pages}" in drawn.textsOn(1))
        assertTrue("Plus de 70 %" in texts, "French consensus target")
        assertFalse(english(ApsStrings.aimi_report_section_legend) in texts, "no English heading in the French PDF")
        assertFalse(english(ApsStrings.aimi_report_pdf_col_severity) in texts, "no English column name in the French PDF")
    }

    @Test
    fun `an extra section is drawn before the words explained`() {
        val drawn = draw(
            fullReport(),
            extra = listOf(
                ReportPdfExtraSection(
                    "Extra title",
                    listOf(
                        ReportPdfExtraBlock.Badge("Badge line."), ReportPdfExtraBlock.Warning("Warning line."),
                        ReportPdfExtraBlock.Paragraph("First paragraph."), ReportPdfExtraBlock.Bullet("Second paragraph.")
                    )
                )
            )
        )
        assertWellFormed(drawn)
        val texts = drawn.painter.texts
        val extra = texts.indexOfFirst { it.text == "Extra title" }
        val legend = texts.indexOfFirst { it.text == english(ApsStrings.aimi_report_section_legend) }
        assertTrue(extra in 0 until legend, "extra at $extra, legend at $legend")
        assertTrue(texts.any { it.text == "Second paragraph." })
        assertEquals(ReportPdfLayout.BADGE, drawn.textOp("Badge line.").style)
        assertEquals(ReportPdfLayout.WARNING_TEXT, drawn.textOp("Warning line.").style)
    }

    private companion object {

        const val EPSILON = 0.01f
    }

    @Test
    fun `the lifestyle and body section is drawn with its facts and its coverage`() {
        val drawn = draw(fullReport())
        assertWellFormed(drawn)
        val texts = drawn.allTexts()
        listOf(
            ApsStrings.aimi_report_section_body,
            ApsStrings.aimi_report_body_intro,
            ApsStrings.aimi_report_body_activity,
            ApsStrings.aimi_report_body_sleep,
            ApsStrings.aimi_report_body_stress,
            ApsStrings.aimi_report_body_steps_per_day,
            ApsStrings.aimi_report_body_sleep_mean,
        ).forEach { ref -> assertTrue(english(ref) in texts, "missing ${(ref as TextRef.Named).name}") }
        assertTrue("Days with steps: 22 of 28" in texts, texts.toString())
        assertTrue("6 h 52 min" in texts, texts.toString())
        // The limits of the body facts are explained with the other words.
        assertTrue(texts.any { it.startsWith("High steps: 1000 steps or more in the 120 minutes") }, texts.toString())
        // Activity sits in a column next to sleep and stress: the two start at the same height.
        val activity = drawn.textOp(english(ApsStrings.aimi_report_body_activity))
        val sleep = drawn.textOp(english(ApsStrings.aimi_report_body_sleep))
        assertTrue(sleep.x > activity.x, "sleep is in the right column")
        // French title.
        assertTrue(resolver("fr")(ApsStrings.aimi_report_section_body) in draw(fullReport(), resolver("fr")).allTexts())
    }

    @Test
    fun `without body data the section says so and the ML reasons are words`() {
        val drawn = draw(fullReport().copy(body = null))
        assertWellFormed(drawn)
        val texts = drawn.allTexts()
        assertTrue(english(ApsStrings.aimi_report_body_none) in texts, texts.toString())
        assertFalse(english(ApsStrings.aimi_report_body_activity) in texts)
        // The sample has 3 runs with NOT_ENOUGH_DATA: shown in words, never as the code.
        assertTrue("Not enough data yet: 3" in texts, texts.toString())
        assertFalse(texts.any { "NOT_ENOUGH_DATA" in it }, texts.toString())
    }
}
