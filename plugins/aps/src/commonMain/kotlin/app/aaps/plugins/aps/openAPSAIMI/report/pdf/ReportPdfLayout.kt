package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.core.utils.glucosestats.GlucoseHourSummary
import app.aaps.core.utils.glucosestats.GlucoseSummary
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.EpisodeDetector
import app.aaps.plugins.aps.openAPSAIMI.report.ReportConditions
import app.aaps.plugins.aps.openAPSAIMI.report.ReportCycle
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealth
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHighlights
import app.aaps.plugins.aps.openAPSAIMI.report.ReportInsulin
import app.aaps.plugins.aps.openAPSAIMI.report.ReportMl
import app.aaps.plugins.aps.openAPSAIMI.report.RiseEpisode
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ChartPoint
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportBodyGroup
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportBodyLine
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportChange
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportFormat
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportGeometry
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportRules
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportTexts
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportVerdict
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * An optional section added near the end of the PDF, before the words explained. The AI interpretation goes here,
 * behind a choice of the user (`ReportAiTexts.pdfSection`). The texts are given already resolved.
 */
class ReportPdfExtraSection(val title: String, val blocks: List<ReportPdfExtraBlock>)

/** One part of a [ReportPdfExtraSection]. */
sealed interface ReportPdfExtraBlock {

    val text: String

    /** Body text. */
    data class Paragraph(override val text: String) : ReportPdfExtraBlock

    /** A small tinted label that says where the text comes from, like the AI badge. */
    data class Badge(override val text: String) : ReportPdfExtraBlock

    /** A red line, for a warning that must not be missed. */
    data class Warning(override val text: String) : ReportPdfExtraBlock

    /** A bold line over a group of blocks. */
    data class Subheading(override val text: String) : ReportPdfExtraBlock

    /** One item of a list, with the same mark as the other lists of the PDF. */
    data class Bullet(override val text: String) : ReportPdfExtraBlock

    /** A small line under a [Bullet], in line with its text, for the number an item rests on ("Ref.: ..."). */
    data class Reference(override val text: String) : ReportPdfExtraBlock

    /** One item of a numbered list: [number] ("1.") in place of the mark. */
    data class Numbered(val number: String, override val text: String) : ReportPdfExtraBlock
}

/**
 * The pages of the AIMI report PDF, laid out as a document for the doctor. Shared code: the same pages on Android and
 * iOS. The platform only draws, through [painter].
 *
 * The content follows the screen (`AimiReportScreen`) and uses the same numbers ([AimiReport]), the same rules
 * ([ReportRules]) and the same chart geometry ([ReportGeometry]). The PDF adds a band of key numbers with the change
 * against the period before, the consensus target of each glucose zone, the hypos and long high periods one by one as
 * tables, and a footer on every page with the page number and a note that this is not medical advice.
 *
 * Page breaks: the layout is a list of sections, each a list of blocks (a heading, a row, a paragraph, a chart, or two
 * columns side by side). A short section is never cut: it moves to the next page whole. A long section, such as a long
 * list of hypos, flows block by block, so no page is left mostly empty in front of it. A block is never cut, so a chart
 * is always on one page, two columns side by side always move together, and a heading always stays with the block under
 * it. A table that goes on over a page break shows its column names again.
 *
 * Without sensor data the report keeps only what is still true: the notice, insulin, technical health and ML. A
 * count of zero hypos over days without data would read like a good result.
 *
 * The PDF must stay readable in black and white: every colored part also has its number written next to it, and the
 * arrow of a change shows its direction without the color.
 *
 * @param text turns a text reference into text in the phone language
 * @param format glucose in the user's unit, dates in the phone's format
 */
class ReportPdfLayout(
    private val painter: ReportPainter,
    private val text: (TextRef) -> String,
    private val format: ReportFormat
) {

    /**
     * One part of a page: it is [height] points high and draws itself from the left and top it is given. [gapBefore] is
     * the space over it when it follows another block of its section. A block with [keepWithNext] is never the last one
     * on a page: a heading, or the column names of a table.
     */
    private class Block(
        val height: Float,
        val gapBefore: Float = BLOCK_GAP,
        val keepWithNext: Boolean = false,
        val draw: (left: Float, top: Float) -> Unit
    )

    /** A section of the report: its first block is the heading. [repeatOnBreak] is drawn again on top of a new page. */
    private class Section(val blocks: List<Block>, val repeatOnBreak: Block? = null)

    private class Placed(val page: Int, val top: Float, val block: Block)

    /** A column of a table: its share of the table width and where its texts sit. */
    private class TableColumn(val share: Float, val align: PdfAlign)

    /** One cell of a table. [dot] puts a color mark in front of the text; [pill] draws the text on a tinted label. */
    private class Cell(val text: String, val style: PdfTextStyle = TABLE, val dot: PdfColor? = null, val pill: PdfColor? = null)

    /** A change against the period before, as shown in a label under a key number. */
    private class Delta(val change: ReportChange, val verdict: ReportVerdict, val text: String)

    /** One key number of the band at the top. The [hero] tile is wider, tinted, and has a bigger number. */
    private class Tile(val label: String, val value: String, val unit: String?, val delta: Delta?, val hero: Boolean)

    /** What is drawn in front of a legend text: a color square, or a short line like the one of the chart. */
    private class LegendItem(val label: String, val color: PdfColor, val line: Boolean, val dashed: Boolean)

    /**
     * Draws the whole report, page by page, through [painter]. Answers the number of pages.
     *
     * @param generatedAtMs when the report was made
     * @param extraSections optional sections put before the words explained
     */
    fun draw(report: AimiReport, generatedAtMs: Long, extraSections: List<ReportPdfExtraSection> = emptyList()): Int {
        val footerNote = t(ApsStrings.aimi_report_pdf_footer)
        val footerHeight = FOOTER_RULE_GAP + max(
            painter.measureText(footerNote, FOOTER_NOTE_WIDTH, SMALL),
            painter.measureText(t(ApsStrings.aimi_report_pdf_page, LONGEST_PAGE_NUMBER, LONGEST_PAGE_NUMBER), FOOTER_PAGE_WIDTH, SMALL)
        )
        val footerTop = ReportPage.HEIGHT - ReportPage.MARGIN - footerHeight
        val bodyBottom = footerTop - FOOTER_GAP
        val placed = paginate(sections(report, generatedAtMs, extraSections, bodyHeight = bodyBottom - ReportPage.MARGIN), bodyBottom)
        val pages = (placed.maxOfOrNull { it.page } ?: 0) + 1
        for (page in 0 until pages) {
            painter.newPage()
            placed.filter { it.page == page }.forEach { it.block.draw(ReportPage.MARGIN, it.top) }
            drawFooter(footerTop, footerNote, page + 1, pages)
        }
        return pages
    }

    private fun paginate(sections: List<Section>, bodyBottom: Float): List<Placed> {
        val bodyTop = ReportPage.MARGIN
        val bodyHeight = bodyBottom - bodyTop
        val placed = mutableListOf<Placed>()
        var page = 0
        var y = bodyTop
        var empty = true
        fun breakPage() {
            page++
            y = bodyTop
            empty = true
        }

        fun place(block: Block, gap: Float) {
            y += gap
            placed += Placed(page, y, block)
            y += block.height
            empty = false
        }
        sections.forEach { section ->
            val blocks = section.blocks
            // A short section is never cut: it starts on the next page instead. A long one flows block by block, so the
            // page in front of it is not left mostly empty.
            val height = stackHeight(blocks)
            if (!empty && y + SECTION_GAP + height > bodyBottom && height <= bodyHeight * KEEP_TOGETHER_SHARE) breakPage()
            val repeat = section.repeatOnBreak
            val repeatIndex = if (repeat != null) blocks.indexOf(repeat) else -1
            blocks.forEachIndexed { index, block ->
                var gap = when {
                    empty      -> 0f
                    index == 0 -> SECTION_GAP
                    else       -> block.gapBefore
                }
                if (!empty && y + gap + chainHeight(blocks, index) > bodyBottom) {
                    breakPage()
                    gap = 0f
                    // A table that goes on over the page break shows its column names again.
                    if (repeat != null && repeatIndex in 0 until index) {
                        place(repeat, 0f)
                        gap = block.gapBefore
                    }
                }
                place(block, gap)
            }
        }
        return placed
    }

    /** The height of [blocks] one under the other. */
    private fun stackHeight(blocks: List<Block>): Float =
        blocks.foldIndexed(0f) { index, sum, block -> sum + block.height + if (index > 0) block.gapBefore else 0f }

    /** The height of the block at [from] and of every block it is kept with. */
    private fun chainHeight(blocks: List<Block>, from: Int): Float {
        var index = from
        var height = blocks[index].height
        while (blocks[index].keepWithNext && index + 1 < blocks.size) {
            index++
            height += blocks[index].gapBefore + blocks[index].height
        }
        return height
    }

    private fun drawFooter(top: Float, note: String, page: Int, pages: Int) {
        painter.line(ReportPage.MARGIN, top, ReportPage.MARGIN + ReportPage.CONTENT_WIDTH, top, RULE, THIN, dashed = false)
        val textTop = top + FOOTER_RULE_GAP
        painter.text(ReportPage.MARGIN, textTop, FOOTER_NOTE_WIDTH, note, SMALL, PdfAlign.START)
        painter.text(ReportPage.MARGIN + FOOTER_NOTE_WIDTH, textTop, FOOTER_PAGE_WIDTH, t(ApsStrings.aimi_report_pdf_page, page, pages), SMALL, PdfAlign.END)
    }

    // ---- Sections ----

    private fun sections(report: AimiReport, generatedAtMs: Long, extraSections: List<ReportPdfExtraSection>, bodyHeight: Float): List<Section> = buildList {
        add(Section(headerBlocks(report, generatedAtMs)))
        if (report.cgmCoverage < ReportRules.LOW_COVERAGE) {
            add(Section(listOf(heading(t(ApsStrings.aimi_report_low_coverage_title), FULL, warning = true), paragraph(t(ApsStrings.aimi_report_low_coverage_warning), FULL))))
        }
        val glucose = report.glucose
        if (glucose == null) {
            add(Section(listOf(heading(t(ApsStrings.aimi_report_section_glucose), FULL), paragraph(t(ApsStrings.aimi_report_no_glucose), FULL))))
            add(Section(insulinBlocks(report.insulin, FULL)))
            report.health?.let { add(Section(healthBlocks(it, FULL))) }
            report.ml?.let { add(Section(mlBlocks(it, report, FULL))) }
            extraSections.forEach { add(Section(extraBlocks(it))) }
            return@buildList
        }
        add(Section(keyNumberBlocks(glucose, report.previousGlucose)))
        add(Section(zoneBlocks(glucose)))
        add(Section(agpBlocks(glucose)))
        addAll(pair(listOf { width: Float -> eventsBlocks(report, width) }, listOf { width: Float -> insulinBlocks(report.insulin, width) }, bodyHeight))
        val ml = report.ml
        val aids = if (ml == null) listOf { width: Float -> highlightsBlocks(report, width) }
        else listOf({ width: Float -> highlightsBlocks(report, width) }, { width: Float -> mlBlocks(ml, report, width) })
        addAll(pair(listOf { width: Float -> hypoRiskBlocks(glucose, width) }, aids, bodyHeight))
        hypoTable(report)?.let { add(it) }
        hyperTable(report)?.let { add(it) }
        val health = report.health
        if (health == null) add(Section(mealsBlocks(report, FULL)))
        else addAll(pair(listOf { width: Float -> mealsBlocks(report, width) }, listOf { width: Float -> healthBlocks(health, width) }, bodyHeight))
        addAll(bodySections(report, bodyHeight))
        report.cycle?.let { addAll(cycleSections(it, report, bodyHeight)) }
        report.conditions?.let { addAll(conditionSections(it, report, bodyHeight)) }
        extraSections.forEach { add(Section(extraBlocks(it))) }
        add(glossarySection(withCycle = report.cycle != null))
    }

    /**
     * "Woman cycle" for the doctor: the title, the rules and the days behind it, then the four phases in two columns
     * (menstruation and follicular on the left, ovulation and luteal on the right), then the cycles side by side over
     * the whole width. Read only: nothing here changes WCycle.
     */
    private fun cycleSections(cycle: ReportCycle, report: AimiReport, bodyHeight: Float): List<Section> {
        val intro = listOf(heading(t(ApsStrings.aimi_report_section_cycle), FULL), paragraph(t(ReportTexts.cycleIntro()), FULL, SMALL)) +
            ReportTexts.cycleOverview(cycle, report.period.days).flatMap { groupLineBlocks(it, FULL) }
        val phases = ReportTexts.cyclePhaseGroups(cycle, format)
        val half = (phases.size + 1) / 2
        val left = phases.take(half).map { group -> { width: Float -> bodyGroupBlocks(group, width) } }
        val right = phases.drop(half).map { group -> { width: Float -> bodyGroupBlocks(group, width) } }
        return buildList {
            add(Section(intro))
            addAll(pair(left, right, bodyHeight))
            add(Section(listOf(paragraph(t(ReportTexts.cycleAppliedNote), FULL, SMALL)) + bodyGroupBlocks(ReportTexts.cycleComparison(cycle), FULL)))
        }
    }

    /** The conditions for the doctor: what is set now, then the groups of days in two columns. */
    private fun conditionSections(conditions: ReportConditions, report: AimiReport, bodyHeight: Float): List<Section> {
        val intro = listOf(heading(t(ApsStrings.aimi_report_section_conditions), FULL), paragraph(t(ReportTexts.conditionsIntro()), FULL, SMALL)) +
            bodyGroupBlocks(ReportTexts.conditionsDeclared(conditions), FULL)
        val groups = ReportTexts.conditionGroups(conditions, format, report.period.days)
        val left = groups.filterIndexed { i, _ -> i % 2 == 0 }.map { group -> { width: Float -> bodyGroupBlocks(group, width) } }
        val right = groups.filterIndexed { i, _ -> i % 2 == 1 }.map { group -> { width: Float -> bodyGroupBlocks(group, width) } }
        return listOf(Section(intro)) + pair(left, right, bodyHeight)
    }

    /**
     * "Lifestyle and body" in two columns, like the other sections side by side: the title, the intro and activity on
     * the left, sleep and stress on the right.
     */
    private fun bodySections(report: AimiReport, bodyHeight: Float): List<Section> {
        val title = t(ApsStrings.aimi_report_section_body)
        val groups = ReportTexts.bodyGroups(report.body, format)
        if (groups.isEmpty()) return listOf(Section(listOf(heading(title, FULL), paragraph(t(ApsStrings.aimi_report_body_none), FULL))))
        val first = { width: Float ->
            listOf(heading(title, width), paragraph(t(ApsStrings.aimi_report_body_intro), width, SMALL)) + bodyGroupBlocks(groups.first(), width)
        }
        val right = groups.drop(1).map { group -> { width: Float -> bodyGroupBlocks(group, width) } }
        return pair(listOf(first), right, bodyHeight)
    }

    private fun bodyGroupBlocks(group: ReportBodyGroup, width: Float): List<Block> =
        listOf(paragraph(t(group.title), width, BODY_BOLD)) + group.lines.flatMap { line -> groupLineBlocks(line, width) }

    private fun groupLineBlocks(line: ReportBodyLine, width: Float): List<Block> = when (line) {
        is ReportBodyLine.Row      -> listOf(valueRow(t(line.label), t(line.value), width))
        is ReportBodyLine.Coverage -> listOf(paragraph(t(line.text), width, SMALL))
        is ReportBodyLine.Text     -> listOf(paragraph(t(line.text), width))
        is ReportBodyLine.Table    -> {
            // The first column holds the row names; the value columns share the rest of the width.
            val valueShare = (1f - TABLE_FIRST_SHARE) / (line.header.size - 1).coerceAtLeast(1)
            val columns = line.header.indices.map { if (it == 0) TableColumn(TABLE_FIRST_SHARE, PdfAlign.START) else TableColumn(valueShare, PdfAlign.END) }
            listOf(tableHeader(columns, line.header.map { t(it) }, width)) + line.rows.map { row -> tableRow(columns, row.map { Cell(t(it)) }, width) }
        }
    }

    /**
     * Two columns side by side, as one block, so they move to the next page together. Each column holds one or more
     * parts, built for the width they are given. When the pair is too tall to move whole without leaving much of a page
     * empty, each part becomes a section of its own over the whole width.
     */
    private fun pair(left: List<(Float) -> List<Block>>, right: List<(Float) -> List<Block>>, bodyHeight: Float): List<Section> {
        val leftParts = left.map { it(COLUMN_WIDTH) }
        val rightParts = right.map { it(COLUMN_WIDTH) }
        val height = max(columnHeight(leftParts), columnHeight(rightParts))
        if (height > bodyHeight * KEEP_TOGETHER_SHARE) return (left + right).map { Section(it(FULL)) }
        return listOf(Section(listOf(Block(height) { x, top ->
            drawColumn(leftParts, x, top)
            drawColumn(rightParts, x + COLUMN_WIDTH + COLUMN_GUTTER, top)
        })))
    }

    private fun columnHeight(parts: List<List<Block>>): Float =
        parts.foldIndexed(0f) { index, sum, part -> sum + stackHeight(part) + if (index > 0) SECTION_GAP else 0f }

    private fun drawColumn(parts: List<List<Block>>, left: Float, top: Float) {
        var y = top
        parts.forEachIndexed { partIndex, part ->
            if (partIndex > 0) y += SECTION_GAP
            part.forEachIndexed { index, block ->
                if (index > 0) y += block.gapBefore
                block.draw(left, y)
                y += block.height
            }
        }
    }

    /** The title, the period and the date on top, an accent rule, and a strip with the facts the numbers rest on. */
    private fun headerBlocks(report: AimiReport, generatedAtMs: Long): List<Block> {
        val leftWidth = FULL * HEADER_LEFT_SHARE
        val rightWidth = FULL - leftWidth - COLUMN_GAP
        val title = t(ApsStrings.aimi_report_title)
        val subtitle = t(ApsStrings.aimi_report_pdf_subtitle)
        val period = t(ApsStrings.aimi_report_footer_period, format.date(report.firstDay), format.date(report.lastDay), report.period.days)
        val made = t(ApsStrings.aimi_report_footer_generated, format.dateTime(generatedAtMs))
        val titleHeight = painter.measureText(title, leftWidth, TITLE)
        val subtitleHeight = painter.measureText(subtitle, leftWidth, SUBTITLE)
        val periodHeight = painter.measureText(period, rightWidth, BODY_BOLD)
        val madeHeight = painter.measureText(made, rightWidth, META)
        val top = Block(max(titleHeight + SUBTITLE_GAP + subtitleHeight, periodHeight + madeHeight)) { left, y ->
            painter.text(left, y, leftWidth, title, TITLE, PdfAlign.START)
            painter.text(left, y + titleHeight + SUBTITLE_GAP, leftWidth, subtitle, SUBTITLE, PdfAlign.START)
            painter.text(left + FULL - rightWidth, y, rightWidth, period, BODY_BOLD, PdfAlign.END)
            painter.text(left + FULL - rightWidth, y + periodHeight, rightWidth, made, META, PdfAlign.END)
        }
        val rule = Block(ACCENT_RULE, gapBefore = HEADER_RULE_GAP) { left, y -> roundedRect(left, y, FULL, ACCENT_RULE, ACCENT_RULE / 2f, ACCENT) }
        val compared = if (report.previousGlucose != null) t(ApsStrings.aimi_report_pdf_compared, report.period.days) else t(ApsStrings.aimi_report_pdf_compared_none)
        val meta = textColumns(
            listOf(t(ApsStrings.aimi_report_cgm_coverage, report.cgmCoverage * 100.0), t(ApsStrings.aimi_report_valid_days, report.validDays, report.period.days), compared),
            FULL, META, gapBefore = HEADER_RULE_GAP
        )
        val metaRule = Block(THIN, gapBefore = BLOCK_GAP) { left, y -> painter.line(left, y, left + FULL, y, LIGHT_RULE, THIN, dashed = false) }
        return listOf(
            top, rule, meta,
            paragraph(t(ApsStrings.aimi_report_units_note, format.glucoseUnit), FULL, META),
            paragraph(t(ApsStrings.aimi_report_footer_disclaimer), FULL, META),
            metaRule
        )
    }

    /** The band of key numbers: time in range first and bigger, then the mean, GMI, CV and time below range. */
    private fun keyNumberBlocks(glucose: GlucoseSummary, previous: GlucoseSummary?): List<Block> {
        val inRange = glucose.bandPercent[GlucoseBand.IN_RANGE] ?: 0.0
        val tiles = listOf(
            Tile(
                t(ApsStrings.aimi_report_pdf_tir), percent(inRange), null,
                delta(inRange, previous?.bandPercent?.get(GlucoseBand.IN_RANGE), ReportRules.SAME_POINTS, higherIsBetter = true, ::points), hero = true
            ),
            Tile(
                t(ApsStrings.aimi_report_mean), format.glucose(glucose.meanMgdl), format.glucoseUnit,
                delta(glucose.meanMgdl, previous?.meanMgdl, ReportRules.SAME_MGDL, higherIsBetter = false) { format.glucoseWithUnit(it) }, hero = false
            ),
            Tile(
                t(ApsStrings.aimi_report_gmi), percent(glucose.gmiPercent), null,
                delta(glucose.gmiPercent, previous?.gmiPercent, ReportRules.SAME_POINTS, higherIsBetter = false, ::points), hero = false
            ),
            Tile(
                t(ApsStrings.aimi_report_cv), percent(glucose.coefficientOfVariation), null,
                delta(glucose.coefficientOfVariation, previous?.coefficientOfVariation, ReportRules.SAME_POINTS, higherIsBetter = false, ::points), hero = false
            ),
            Tile(
                t(ApsStrings.aimi_report_time_below), percent(glucose.belowPercent), null,
                delta(glucose.belowPercent, previous?.belowPercent, ReportRules.SAME_POINTS, higherIsBetter = false, ::points), hero = false
            )
        )
        return listOf(
            heading(t(ApsStrings.aimi_report_section_glucose), FULL),
            tileBand(tiles),
            valueRow(t(ApsStrings.aimi_report_lbgi), t(ApsStrings.aimi_report_decimal, glucose.lbgi), FULL).withGap(BLOCK_GAP)
        )
    }

    /** The zone bar and a table of each zone with its consensus target and its time. */
    private fun zoneBlocks(glucose: GlucoseSummary): List<Block> {
        val lowToHigh = ReportRules.BANDS_HIGH_TO_LOW.asReversed()
        val columns = listOf(TableColumn(ZONE_SHARE, PdfAlign.START), TableColumn(TARGET_SHARE, PdfAlign.START), TableColumn(TIME_SHARE, PdfAlign.END))
        return listOf(
            heading(t(ApsStrings.aimi_report_tir_title), FULL),
            stackedBar(lowToHigh.map { glucose.bandPercent[it] ?: 0.0 }, lowToHigh.map { bandColor(it) }, FULL, ZONE_BAR_HEIGHT),
            tableHeader(columns, listOf(t(ApsStrings.aimi_report_pdf_col_zone), t(ApsStrings.aimi_report_pdf_col_target), t(ApsStrings.aimi_report_pdf_col_time)), FULL)
        ) + ReportRules.BANDS_HIGH_TO_LOW.map { band ->
            tableRow(
                columns, listOf(
                    Cell(t(ReportTexts.band(band, format)), dot = bandColor(band)),
                    Cell(t(ReportTexts.consensusTarget(band))),
                    Cell(percent(glucose.bandPercent[band] ?: 0.0), if (band == GlucoseBand.IN_RANGE) TABLE_BOLD else TABLE)
                ), FULL
            )
        }
    }

    private fun agpBlocks(glucose: GlucoseSummary): List<Block> = listOf(
        heading(t(ApsStrings.aimi_report_agp_title), FULL),
        paragraph(t(ApsStrings.aimi_report_agp_description), FULL, SMALL),
        agpChart(glucose.hourly, FULL),
        legend(
            listOf(
                LegendItem(t(ApsStrings.aimi_report_agp_median), AGP_MEDIAN, line = true, dashed = false),
                LegendItem(t(ApsStrings.aimi_report_agp_p25_p75), AGP_NARROW, line = false, dashed = false),
                LegendItem(t(ApsStrings.aimi_report_agp_p10_p90), AGP_WIDE, line = false, dashed = false),
                LegendItem(t(ApsStrings.aimi_report_pdf_agp_target_high, format.glucoseWithUnit(ReportRules.HIGH_MGDL)), TARGET_HIGH, line = true, dashed = true),
                LegendItem(t(ApsStrings.aimi_report_pdf_agp_target_low, format.glucoseWithUnit(ReportRules.LOW_MGDL)), TARGET_LOW, line = true, dashed = true)
            ), FULL
        )
    )

    private fun eventsBlocks(report: AimiReport, width: Float): List<Block> {
        val episodes = report.episodes
        // Events are only seen on days with sensor data, so the rate is per week of such days. No days, no rate. The
        // short form fits a column; the note under the heading says what the week is.
        val perWeek = report.daysWithCgm > 0
        fun count(count: Int): String =
            if (perWeek) t(ApsStrings.aimi_report_pdf_count_per_week, count, count * ReportRules.DAYS_PER_WEEK / report.daysWithCgm)
            else t(ApsStrings.aimi_report_count, count)
        return listOfNotNull(
            heading(t(ApsStrings.aimi_report_section_events), width),
            if (perWeek) paragraph(t(ApsStrings.aimi_report_pdf_events_note), width, SMALL) else null,
            valueRow(t(ApsStrings.aimi_report_events_hypos), count(episodes.hypos.size), width),
            valueRow(t(ApsStrings.aimi_report_events_severe_hypos), count(episodes.hypos.count { it.severe }), width),
            valueRow(t(ApsStrings.aimi_report_events_hypers), count(episodes.hypers.size), width),
            valueRow(t(ApsStrings.aimi_report_events_rises), count(episodes.rises.size), width),
            valueRow(t(ApsStrings.aimi_report_events_rebounds), count(episodes.hypos.count { it.rebound }), width),
            valueRow(t(ApsStrings.aimi_report_events_slow_recoveries), count(episodes.hypos.count { it.slowRecovery }), width)
        )
    }

    /** Each hypo with its start, its length, its lowest value and a label when it was severe. Null when there is none. */
    private fun hypoTable(report: AimiReport): Section? {
        val hypos = report.episodes.hypos.sortedBy { it.startMs }
        if (hypos.isEmpty()) return null
        val columns = listOf(
            TableColumn(START_SHARE, PdfAlign.START), TableColumn(LENGTH_SHARE, PdfAlign.START),
            TableColumn(VALUE_COLUMN_SHARE, PdfAlign.END), TableColumn(SEVERITY_SHARE, PdfAlign.END)
        )
        val header = tableHeader(
            columns,
            listOf(t(ApsStrings.aimi_report_pdf_col_start), t(ApsStrings.aimi_report_pdf_col_length), t(ApsStrings.aimi_report_pdf_col_lowest), t(ApsStrings.aimi_report_pdf_col_severity)),
            FULL
        )
        val rows = hypos.map { hypo ->
            tableRow(
                columns, listOf(
                    Cell(format.dateTime(hypo.startMs)),
                    Cell(t(ApsStrings.aimi_report_pdf_minutes, minutes(hypo.startMs, hypo.endMs))),
                    Cell(format.glucoseWithUnit(hypo.minMgdl)),
                    if (hypo.severe) Cell(t(ApsStrings.aimi_report_pdf_severe), PILL_WORSE, pill = WORSE_BACKGROUND) else null
                ), FULL
            )
        }
        return Section(listOf(heading(t(ApsStrings.aimi_report_pdf_hypo_list), FULL), header) + rows, repeatOnBreak = header)
    }

    private fun hyperTable(report: AimiReport): Section? {
        val hypers = report.episodes.hypers.sortedBy { it.startMs }
        if (hypers.isEmpty()) return null
        val columns = listOf(TableColumn(START_SHARE, PdfAlign.START), TableColumn(LENGTH_SHARE, PdfAlign.START), TableColumn(VALUE_COLUMN_SHARE, PdfAlign.END))
        val header = tableHeader(
            columns,
            listOf(t(ApsStrings.aimi_report_pdf_col_start), t(ApsStrings.aimi_report_pdf_col_length), t(ApsStrings.aimi_report_pdf_col_highest)),
            FULL
        )
        val rows = hypers.map { hyper ->
            tableRow(
                columns, listOf(
                    Cell(format.dateTime(hyper.startMs)),
                    Cell(t(ApsStrings.aimi_report_pdf_minutes, minutes(hyper.startMs, hyper.endMs))),
                    Cell(format.glucoseWithUnit(hyper.maxMgdl))
                ), FULL
            )
        }
        return Section(listOf(heading(t(ApsStrings.aimi_report_pdf_hyper_list), FULL), header) + rows, repeatOnBreak = header)
    }

    private fun insulinBlocks(insulin: ReportInsulin?, width: Float): List<Block> {
        val title = heading(t(ApsStrings.aimi_report_section_insulin), width)
        if (insulin == null) return listOf(title, paragraph(t(ApsStrings.aimi_report_insulin_none), width))
        val blocks = mutableListOf(
            title,
            paragraph(t(ApsStrings.aimi_report_insulin_days, insulin.days), width, SMALL),
            stackedBar(
                listOf(insulin.basalPerDay, insulin.smbPerDay, insulin.userBolusPerDay, insulin.extendedPerDay),
                listOf(INSULIN_BASAL, INSULIN_SMB, INSULIN_BOLUS, INSULIN_EXTENDED),
                width, INSULIN_BAR_HEIGHT
            ),
            valueRow(t(ApsStrings.aimi_report_insulin_total), units(insulin.pumpTotalPerDay), width, bold = true),
            valueRow(t(ApsStrings.aimi_report_insulin_basal), units(insulin.basalPerDay), width, dot = INSULIN_BASAL),
            valueRow(t(ApsStrings.aimi_report_insulin_profile_basal), units(insulin.profileBasalPerDay), width, indent = INDENT),
            valueRow(t(ApsStrings.aimi_report_insulin_smb), units(insulin.smbPerDay), width, dot = INSULIN_SMB)
        )
        insulin.prebolusPerDay?.let { blocks += valueRow(t(ApsStrings.aimi_report_insulin_prebolus), units(it), width, indent = INDENT) }
        blocks += valueRow(t(ApsStrings.aimi_report_insulin_user_bolus), units(insulin.userBolusPerDay), width, dot = INSULIN_BOLUS)
        blocks += valueRow(t(ApsStrings.aimi_report_insulin_extended), units(insulin.extendedPerDay), width, dot = INSULIN_EXTENDED)
        if (insulin.basalInsulinPerDay > 0.0) blocks += valueRow(t(ApsStrings.aimi_report_insulin_long_acting), units(insulin.basalInsulinPerDay), width)
        blocks += valueRow(t(ApsStrings.aimi_report_insulin_zero_basal), percent(insulin.zeroBasalShare * 100.0), width)
        blocks += valueRow(t(ApsStrings.aimi_report_insulin_high_temp), percent(insulin.highTempShare * 100.0), width)
        return blocks
    }

    private fun hypoRiskBlocks(glucose: GlucoseSummary, width: Float): List<Block> {
        val blocks = mutableListOf(
            heading(t(ApsStrings.aimi_report_section_hypo_risk), width),
            paragraph(t(ApsStrings.aimi_report_hypo_risk_description, format.glucoseWithUnit(EpisodeDetector.HYPO_MGDL)), width, SMALL)
        )
        val highest = ReportHighlights.hypoRiskPeak(glucose)
        if (highest == null) {
            blocks += paragraph(t(ApsStrings.aimi_report_hypo_risk_none), width)
        } else {
            blocks += hypoRiskChart(glucose.hourly, width)
            if (ReportGeometry.hoursWithoutData(glucose.hourly).isNotEmpty()) blocks += paragraph(t(ApsStrings.aimi_report_hypo_risk_no_data), width, SMALL)
            blocks += paragraph(t(ApsStrings.aimi_report_hypo_risk_highest, percent(highest.belowPercent), t(ReportTexts.hour(highest.hour))), width, BODY_BOLD)
        }
        return blocks
    }

    private fun mealsBlocks(report: AimiReport, width: Float): List<Block> {
        val blocks = mutableListOf(heading(t(ApsStrings.aimi_report_section_meals), width))
        if (report.announcementsComplete) {
            // Rises on the way out of a hypo are left out, as in the reading aids: rescue carbs are rarely logged.
            val rises = report.episodes.rises.filterNot { it.afterHypo }
            fun count(kind: RiseEpisode.Announcement): String = t(ApsStrings.aimi_report_count, rises.count { it.announcement == kind })
            blocks += valueRow(t(ApsStrings.aimi_report_meals_rises), t(ApsStrings.aimi_report_count, rises.size), width)
            blocks += valueRow(t(ApsStrings.aimi_report_meals_on_time), count(RiseEpisode.Announcement.ON_TIME), width, indent = INDENT)
            blocks += valueRow(t(ApsStrings.aimi_report_meals_late), count(RiseEpisode.Announcement.LATE), width, indent = INDENT)
            blocks += valueRow(t(ApsStrings.aimi_report_meals_none), count(RiseEpisode.Announcement.NONE), width, indent = INDENT)
        } else {
            blocks += paragraph(t(ApsStrings.aimi_report_meals_not_complete), width)
        }
        report.carbsPerDay?.let { blocks += valueRow(t(ApsStrings.aimi_report_meals_carbs), t(ApsStrings.aimi_report_grams, it), width) }
        return blocks
    }

    private fun healthBlocks(health: ReportHealth, width: Float): List<Block> {
        if (health.problems.isEmpty()) {
            return listOf(heading(t(ApsStrings.aimi_report_section_health), width), paragraph(t(ApsStrings.aimi_report_health_ok, health.days), width))
        }
        val blocks = mutableListOf(
            heading(t(ApsStrings.aimi_report_section_health), width, warning = true),
            paragraph(t(ApsStrings.aimi_report_health_problems, health.days, health.ticks), width)
        )
        health.problems.forEach { problem ->
            ReportTexts.healthKind(problem.kind)?.let { blocks += paragraph(t(it), width, BODY_BOLD) }
            val first = format.date(problem.firstDay)
            val last = format.date(problem.lastDay)
            blocks += paragraph(
                if (ReportTexts.isCountOnly(problem.kind) || health.ticks <= 0) t(ApsStrings.aimi_report_health_count, problem.count, problem.days, first, last)
                else t(ApsStrings.aimi_report_health_count_share, problem.count, problem.count * 100.0 / health.ticks, problem.days, first, last),
                width, SMALL
            )
        }
        return blocks
    }

    private fun mlBlocks(ml: ReportMl, report: AimiReport, width: Float): List<Block> {
        val blocks = mutableListOf(
            heading(t(ApsStrings.aimi_report_section_ml), width),
            valueRow(t(ApsStrings.aimi_report_ml_runs), t(ApsStrings.aimi_report_count, ml.runs), width)
        )
        ml.runsKnownFromMs?.takeIf { it > format.dayStartMs(report.firstDay) }?.let { from ->
            blocks += paragraph(t(ApsStrings.aimi_report_ml_runs_known_from, format.dateTime(from)), width, SMALL)
        }
        val withoutModel = ml.runsWithoutModel.values.sum()
        blocks += valueRow(t(ApsStrings.aimi_report_ml_without_model), t(ApsStrings.aimi_report_count, withoutModel), width)
        if (withoutModel > 0) {
            ml.reasons.forEach { (reason, count) ->
                blocks += paragraph(t(ApsStrings.aimi_report_ml_reason, t(ReportTexts.mlReason(reason)), count), width, SMALL, indent = INDENT)
            }
            blocks += paragraph(t(ApsStrings.aimi_report_ml_without_model_note), width, SMALL)
        }
        blocks += valueRow(t(ApsStrings.aimi_report_ml_errors), t(ApsStrings.aimi_report_count, ml.errorRuns), width)
        blocks += valueRow(t(ApsStrings.aimi_report_ml_models_added), t(ApsStrings.aimi_report_count, ml.modelsAdded), width)
        if (ml.activeModels.isEmpty()) {
            blocks += paragraph(t(ApsStrings.aimi_report_ml_no_active), width)
        } else {
            ml.activeModels.forEach { model ->
                val since = model.activeSinceMs
                blocks += paragraph(
                    if (since != null) t(ApsStrings.aimi_report_ml_active, model.hostId, model.modelId, format.dateTime(since))
                    else t(ApsStrings.aimi_report_ml_active_no_date, model.hostId, model.modelId),
                    width
                )
            }
        }
        return blocks
    }

    private fun highlightsBlocks(report: AimiReport, width: Float): List<Block> {
        val blocks = mutableListOf(
            heading(t(ApsStrings.aimi_report_section_highlights), width),
            paragraph(t(ApsStrings.aimi_report_highlights_intro), width, SMALL)
        )
        if (report.highlights.isEmpty()) {
            blocks += paragraph(t(ApsStrings.aimi_report_highlights_none), width)
        } else {
            report.highlights.forEach { highlight ->
                blocks += fact(t(ReportTexts.highlight(highlight, format) { t(ReportTexts.hour(it)) }), width)
            }
        }
        return blocks
    }

    private fun extraBlocks(extra: ReportPdfExtraSection): List<Block> =
        listOf(heading(extra.title, FULL)) + extra.blocks.map { block ->
            when (block) {
                is ReportPdfExtraBlock.Paragraph  -> paragraph(block.text, FULL)
                is ReportPdfExtraBlock.Badge      -> badge(block.text, FULL)
                is ReportPdfExtraBlock.Warning    -> paragraph(block.text, FULL, WARNING_TEXT)
                is ReportPdfExtraBlock.Subheading -> paragraph(block.text, FULL, BODY_BOLD)
                is ReportPdfExtraBlock.Bullet     -> bullet(block.text, FULL)
                is ReportPdfExtraBlock.Reference  -> paragraph(block.text, FULL, SMALL, indent = MARK_SPACE)
                is ReportPdfExtraBlock.Numbered   -> numbered(block.number, block.text, FULL)
            }
        }

    /** The words explained, in two columns of small text. It flows over pages like a list. */
    private fun glossarySection(withCycle: Boolean): Section =
        Section(listOf(heading(t(ApsStrings.aimi_report_section_legend), FULL)) + ReportTexts.legend(format, withCycle).map { t(it) }.chunked(2).map { row ->
            textColumns(row, FULL, GLOSSARY, gapBefore = GLOSSARY_GAP, columns = 2)
        })

    // ---- Blocks ----

    /** The same block with another [Block.gapBefore]. */
    private fun Block.withGap(gap: Float): Block = Block(height, gap, keepWithNext, draw)

    private fun heading(value: String, width: Float, warning: Boolean = false, style: PdfTextStyle = if (warning) WARNING_HEADING else HEADING): Block {
        val height = painter.measureText(value, width, style)
        return Block(height + HEADING_SPACE, keepWithNext = true) { left, top -> painter.text(left, top, width, value, style, PdfAlign.START) }
    }

    private fun paragraph(value: String, width: Float, style: PdfTextStyle = BODY, indent: Float = 0f): Block {
        val textWidth = width - indent
        return Block(painter.measureText(value, textWidth, style)) { left, top -> painter.text(left + indent, top, textWidth, value, style, PdfAlign.START) }
    }

    /** A sentence with a small square in front, for a list. */
    private fun bullet(value: String, width: Float): Block {
        val textWidth = width - MARK_SPACE
        return Block(painter.measureText(value, textWidth, BODY)) { left, top ->
            painter.rect(left + BULLET_INSET, top + BULLET_TOP, BULLET_SIZE, BULLET_SIZE, INK, null, 0f)
            painter.text(left + MARK_SPACE, top, textWidth, value, BODY, PdfAlign.START)
        }
    }

    /** A sentence with its [number] in front, for a numbered list. */
    private fun numbered(number: String, value: String, width: Float): Block {
        val textWidth = width - MARK_SPACE
        return Block(max(painter.measureText(value, textWidth, BODY), painter.measureText(number, MARK_SPACE, BODY))) { left, top ->
            painter.text(left, top, MARK_SPACE, number, BODY, PdfAlign.START)
            painter.text(left + MARK_SPACE, top, textWidth, value, BODY, PdfAlign.START)
        }
    }

    /** A fact on a tinted card, for the reading aids. */
    private fun fact(value: String, width: Float): Block {
        val textWidth = width - 2 * CARD_PAD_H
        val height = painter.measureText(value, textWidth, TABLE) + 2 * CARD_PAD_V
        return Block(height) { left, top ->
            roundedRect(left, top, width, height, CARD_RADIUS, TILE_BACKGROUND)
            painter.text(left + CARD_PAD_H, top + CARD_PAD_V, textWidth, value, TABLE, PdfAlign.START)
        }
    }

    /** A tinted label as wide as its text, for where a text comes from. */
    private fun badge(value: String, width: Float): Block {
        val size = pillSize(value, width, BADGE, arrow = false)
        return Block(size.height) { left, top -> pill(left, top, size, value, BADGE, ACCENT_BACKGROUND, null) }
    }

    /** Texts side by side in [columns] equal columns, as one row. */
    private fun textColumns(values: List<String>, width: Float, style: PdfTextStyle, gapBefore: Float, columns: Int = values.size): Block {
        val columnWidth = (width - COLUMN_GUTTER * (columns - 1)) / columns
        val height = values.maxOf { painter.measureText(it, columnWidth, style) }
        return Block(height, gapBefore) { left, top ->
            values.forEachIndexed { index, value -> painter.text(left + index * (columnWidth + COLUMN_GUTTER), top, columnWidth, value, style, PdfAlign.START) }
        }
    }

    /** A label on the left and its value on the right, as a row of a table, with an optional color mark. */
    private fun valueRow(label: String, value: String, width: Float, dot: PdfColor? = null, indent: Float = 0f, bold: Boolean = false): Block {
        val valueStyle = if (bold) TABLE_BOLD else TABLE
        val labelStyle = if (bold) TABLE_BOLD else TABLE
        val markSpace = if (dot != null) MARK_SPACE else 0f
        val valueWidth = width * VALUE_SHARE
        val labelWidth = width - valueWidth - indent - markSpace - COLUMN_GAP
        val height = max(painter.measureText(label, labelWidth, labelStyle), painter.measureText(value, valueWidth, valueStyle)) + 2 * ROW_PAD
        return Block(height, gapBefore = 0f) { left, top ->
            val x = left + indent
            if (dot != null) colorMark(x, top + ROW_PAD + DOT_TOP, dot)
            painter.text(x + markSpace, top + ROW_PAD, labelWidth, label, labelStyle, PdfAlign.START)
            painter.text(left + width - valueWidth, top + ROW_PAD, valueWidth, value, valueStyle, PdfAlign.END)
            painter.line(left, top + height, left + width, top + height, ROW_RULE, THIN, dashed = false)
        }
    }

    /** The column names of a table, with a stronger line under them. Never the last block of a page. */
    private fun tableHeader(columns: List<TableColumn>, labels: List<String>, width: Float): Block {
        val widths = columns.map { it.share * width }
        val height = labels.indices.maxOf { painter.measureText(labels[it], cellWidth(widths, it), TABLE_HEAD) } + ROW_PAD
        return Block(height, keepWithNext = true) { left, top ->
            var x = left
            labels.forEachIndexed { index, label ->
                painter.text(x, top, cellWidth(widths, index), label, TABLE_HEAD, columns[index].align)
                x += widths[index]
            }
            painter.line(left, top + height, left + width, top + height, HEAD_RULE, LINE, dashed = false)
        }
    }

    /** A row of a table, with a light line under it. A null cell stays empty. */
    private fun tableRow(columns: List<TableColumn>, cells: List<Cell?>, width: Float): Block {
        val widths = columns.map { it.share * width }
        val height = cells.indices.maxOf { index ->
            val cell = cells[index] ?: return@maxOf 0f
            val cellWidth = cellWidth(widths, index)
            if (cell.pill != null) pillSize(cell.text, cellWidth, cell.style, arrow = false).height
            else painter.measureText(cell.text, cellWidth - if (cell.dot != null) MARK_SPACE else 0f, cell.style)
        } + 2 * ROW_PAD
        return Block(height, gapBefore = 0f) { left, top ->
            var x = left
            cells.forEachIndexed { index, cell ->
                val cellWidth = cellWidth(widths, index)
                if (cell != null) {
                    val y = top + ROW_PAD
                    if (cell.pill != null) {
                        val size = pillSize(cell.text, cellWidth, cell.style, arrow = false)
                        val pillLeft = if (columns[index].align == PdfAlign.END) x + cellWidth - size.width else x
                        pill(pillLeft, y, size, cell.text, cell.style, cell.pill, null)
                    } else {
                        val markSpace = if (cell.dot != null) MARK_SPACE else 0f
                        if (cell.dot != null) colorMark(x, y + DOT_TOP, cell.dot)
                        painter.text(x + markSpace, y, cellWidth - markSpace, cell.text, cell.style, columns[index].align)
                    }
                }
                x += widths[index]
            }
            painter.line(left, top + height, left + width, top + height, ROW_RULE, THIN, dashed = false)
        }
    }

    /** The room for the text of a cell: its column, less a gap to the next column. */
    private fun cellWidth(widths: List<Float>, index: Int): Float = widths[index] - if (index < widths.size - 1) CELL_GAP else 0f

    /** The band of key number tiles, as one block: all tiles have the height of the tallest. */
    private fun tileBand(tiles: List<Tile>): Block {
        val shares = tiles.map { if (it.hero) HERO_SHARE else 1f }
        val unit = (FULL - TILE_GAP * (tiles.size - 1)) / shares.sum()
        val widths = shares.map { it * unit }
        fun valueStyle(tile: Tile) = if (tile.hero) HERO_VALUE else TILE_VALUE
        val heights = tiles.mapIndexed { index, tile ->
            val inner = widths[index] - 2 * TILE_PAD
            2 * TILE_PAD + painter.measureText(tile.label, inner, TILE_LABEL) + TILE_LINE_GAP +
                painter.measureText(tile.value, inner, valueStyle(tile)) +
                (tile.unit?.let { painter.measureText(it, inner, TILE_UNIT) } ?: 0f) +
                (tile.delta?.let { PILL_GAP + pillSize(it.text, inner, pillStyle(it.verdict), arrow = it.change != ReportChange.SAME).height } ?: 0f)
        }
        val height = heights.max()
        return Block(height) { left, top ->
            var x = left
            tiles.forEachIndexed { index, tile ->
                val width = widths[index]
                val inner = width - 2 * TILE_PAD
                roundedRect(x, top, width, height, TILE_RADIUS, if (tile.hero) ACCENT_BACKGROUND else TILE_BACKGROUND)
                val textLeft = x + TILE_PAD
                var y = top + TILE_PAD
                y += painter.text(textLeft, y, inner, tile.label, TILE_LABEL, PdfAlign.START) + TILE_LINE_GAP
                y += painter.text(textLeft, y, inner, tile.value, valueStyle(tile), PdfAlign.START)
                tile.unit?.let { y += painter.text(textLeft, y, inner, it, TILE_UNIT, PdfAlign.START) }
                tile.delta?.let { delta ->
                    val style = pillStyle(delta.verdict)
                    val size = pillSize(delta.text, inner, style, arrow = delta.change != ReportChange.SAME)
                    pill(textLeft, y + PILL_GAP, size, delta.text, style, pillBackground(delta.verdict), delta.change)
                }
                x += width + TILE_GAP
            }
        }
    }

    private class PillSize(val width: Float, val height: Float, val textWidth: Float)

    /**
     * The size of a pill for [value]. The painter does not measure the width of a text, so the width is a generous guess
     * from the number of letters, capped at [maxWidth]. A guess too small only wraps the text: the height is measured
     * with the same width, so the pill grows to hold it.
     */
    private fun pillSize(value: String, maxWidth: Float, style: PdfTextStyle, arrow: Boolean): PillSize {
        val arrowSpace = if (arrow) ARROW_SPACE else 0f
        val textWidth = min(maxWidth - 2 * PILL_PAD_H - arrowSpace, value.length * style.size * PILL_CHAR_SHARE)
        return PillSize(textWidth + 2 * PILL_PAD_H + arrowSpace, painter.measureText(value, textWidth, style) + 2 * PILL_PAD_V, textWidth)
    }

    /** A rounded label with [value], and an arrow up or down in front of it for a [change] that is not the same. */
    private fun pill(left: Float, top: Float, size: PillSize, value: String, style: PdfTextStyle, background: PdfColor, change: ReportChange?) {
        roundedRect(left, top, size.width, size.height, size.height / 2f, background)
        var textLeft = left + PILL_PAD_H
        if (change != null && change != ReportChange.SAME) {
            arrow(textLeft + ARROW_SIZE / 2f, top + size.height / 2f, up = change == ReportChange.MORE, style.color)
            textLeft += ARROW_SPACE
        }
        painter.text(textLeft, top + PILL_PAD_V, size.textWidth, value, style, PdfAlign.CENTER)
    }

    /** A small filled triangle pointing up or down, centered on ([centerX], [centerY]). */
    private fun arrow(centerX: Float, centerY: Float, up: Boolean, color: PdfColor) {
        val half = ARROW_SIZE / 2f
        val tip = if (up) centerY - half else centerY + half
        val base = if (up) centerY + half else centerY - half
        painter.path(listOf(ChartPoint(centerX - half, base), ChartPoint(centerX + half, base), ChartPoint(centerX, tip)), closed = true, fill = color, stroke = null, strokeWidth = 0f)
    }

    /** A round color mark with a thin dark edge, so it shows on paper in black and white too. */
    private fun colorMark(left: Float, top: Float, color: PdfColor) = roundedRect(left, top, DOT_SIZE, DOT_SIZE, DOT_SIZE / 2f, color, INK)

    /** A rectangle with round corners, drawn as a polygon so every platform draws the same shape. */
    private fun roundedRect(x: Float, y: Float, width: Float, height: Float, radius: Float, fill: PdfColor?, stroke: PdfColor? = null) {
        val r = min(radius, min(width, height) / 2f)
        val strokeWidth = if (stroke != null) HAIRLINE else 0f
        if (r <= 0f) {
            painter.rect(x, y, width, height, fill, stroke, strokeWidth)
            return
        }
        val corners = listOf(
            ChartPoint(x + width - r, y + r) to -90.0,
            ChartPoint(x + width - r, y + height - r) to 0.0,
            ChartPoint(x + r, y + height - r) to 90.0,
            ChartPoint(x + r, y + r) to 180.0
        )
        val points = corners.flatMap { (center, start) ->
            (0..CORNER_STEPS).map { step ->
                val angle = (start + 90.0 * step / CORNER_STEPS) * PI / 180.0
                ChartPoint(center.x + r * cos(angle).toFloat(), center.y + r * sin(angle).toFloat())
            }
        }
        painter.path(points, closed = true, fill = fill, stroke = stroke, strokeWidth = strokeWidth)
    }

    /** Legend items under a chart, in rows of [LEGEND_COLUMNS]. */
    private fun legend(items: List<LegendItem>, width: Float): Block {
        val columnWidth = (width - COLUMN_GAP * (LEGEND_COLUMNS - 1)) / LEGEND_COLUMNS
        val textWidth = columnWidth - LEGEND_SAMPLE - LEGEND_SAMPLE_GAP
        val rows = items.chunked(LEGEND_COLUMNS)
        val rowHeights = rows.map { row -> row.maxOf { painter.measureText(it.label, textWidth, SMALL) } }
        return Block(rowHeights.sum() + LEGEND_ROW_GAP * (rows.size - 1)) { left, top ->
            var y = top
            rows.forEachIndexed { rowIndex, row ->
                row.forEachIndexed { index, item ->
                    val x = left + index * (columnWidth + COLUMN_GAP)
                    if (item.line) {
                        val lineY = y + LEGEND_LINE_TOP
                        painter.line(x, lineY, x + LEGEND_SAMPLE, lineY, item.color, LINE, item.dashed)
                    } else {
                        painter.rect(x + (LEGEND_SAMPLE - DOT_SIZE) / 2f, y + LEGEND_DOT_TOP, DOT_SIZE, DOT_SIZE, item.color, INK, HAIRLINE)
                    }
                    painter.text(x + LEGEND_SAMPLE + LEGEND_SAMPLE_GAP, y, textWidth, item.label, SMALL, PdfAlign.START)
                }
                y += rowHeights[rowIndex] + LEGEND_ROW_GAP
            }
        }
    }

    /** A bar over the whole [width] made of one part per value, each as long as its share of the sum. */
    private fun stackedBar(values: List<Double>, colors: List<PdfColor>, width: Float, height: Float): Block = Block(height, gapBefore = BAR_GAP) { left, top ->
        ReportGeometry.stack(values, width).forEachIndexed { index, segment ->
            if (segment.length > 0f) painter.rect(left + segment.start, top, segment.length, height, colors[index], WHITE, BAR_SEPARATOR)
        }
        painter.rect(left, top, width, height, null, LIGHT_RULE, HAIRLINE)
    }

    /** The AGP, as on the screen: median, 25th to 75th and 10th to 90th percentile per hour, with the target lines. */
    private fun agpChart(hours: List<GlucoseHourSummary>, width: Float): Block {
        val axis = ReportGeometry.glucoseAxis(hours)
        val plotWidth = width - AXIS_WIDTH
        val tickHeight = painter.measureText(format.glucose(axis.maxMgdl), AXIS_WIDTH - AXIS_GAP, AXIS)
        val hourHeight = hourLabelsHeight(plotWidth)
        val pad = tickHeight / 2f
        return Block(pad + AGP_HEIGHT + pad + AXIS_GAP + hourHeight, gapBefore = CHART_GAP) { left, top ->
            val plotTop = top + pad
            fun onPage(points: List<ChartPoint>) = points.map { ChartPoint(left + it.x, plotTop + it.y) }
            ReportGeometry.ticks(axis).forEach { value ->
                val y = plotTop + ReportGeometry.yOf(value, axis, AGP_HEIGHT)
                painter.line(left, y, left + plotWidth, y, GRID, THIN, dashed = false)
                painter.text(left + plotWidth + AXIS_GAP, y - tickHeight / 2f, AXIS_WIDTH - AXIS_GAP, format.glucose(value), AXIS, PdfAlign.END)
            }
            for (hour in 0 until ReportGeometry.HOURS step GRID_HOURS) {
                val x = left + ReportGeometry.xOfHourStart(hour, plotWidth)
                painter.line(x, plotTop, x, plotTop + AGP_HEIGHT, GRID, THIN, dashed = true)
            }
            ReportGeometry.consecutiveRuns(hours).forEach { run ->
                if (run.size == 1) {
                    // One hour alone has no width: a vertical line and a dot show it.
                    val hour = run.single()
                    val x = left + ReportGeometry.xOfHour(hour.hour, plotWidth)
                    painter.line(
                        x, plotTop + ReportGeometry.yOf(hour.p10Mgdl, axis, AGP_HEIGHT),
                        x, plotTop + ReportGeometry.yOf(hour.p90Mgdl, axis, AGP_HEIGHT), AGP_NARROW, LINE, dashed = false
                    )
                    val y = plotTop + ReportGeometry.yOf(hour.medianMgdl, axis, AGP_HEIGHT)
                    painter.rect(x - LINE, y - LINE, 2 * LINE, 2 * LINE, AGP_MEDIAN, null, 0f)
                } else {
                    painter.path(onPage(ReportGeometry.band(run, { it.p10Mgdl }, { it.p90Mgdl }, axis, plotWidth, AGP_HEIGHT)), closed = true, fill = AGP_WIDE, stroke = null, strokeWidth = 0f)
                    painter.path(onPage(ReportGeometry.band(run, { it.p25Mgdl }, { it.p75Mgdl }, axis, plotWidth, AGP_HEIGHT)), closed = true, fill = AGP_NARROW, stroke = null, strokeWidth = 0f)
                    painter.path(onPage(ReportGeometry.line(run, { it.medianMgdl }, axis, plotWidth, AGP_HEIGHT)), closed = false, fill = null, stroke = AGP_MEDIAN, strokeWidth = MEDIAN_LINE)
                }
            }
            // The target lines go over the bands: the bands are not see-through on paper. Orange on top, red at the
            // bottom, as in the legend under the chart.
            listOf(ReportRules.LOW_MGDL to TARGET_LOW, ReportRules.HIGH_MGDL to TARGET_HIGH).forEach { (value, color) ->
                val y = plotTop + ReportGeometry.yOf(value, axis, AGP_HEIGHT)
                painter.line(left, y, left + plotWidth, y, color, LINE, dashed = true)
            }
            hourLabels(left, plotTop + AGP_HEIGHT + pad + AXIS_GAP, plotWidth)
        }
    }

    /** The share of time below 70 mg/dL per hour, with the part below 54 mg/dL darker, as on the screen. */
    private fun hypoRiskChart(hours: List<GlucoseHourSummary>, width: Float): Block {
        val axisTop = ReportGeometry.riskAxisTop(hours.map { it.belowPercent })
        val plotWidth = width - AXIS_WIDTH
        val topLabel = percent(axisTop)
        val tickHeight = painter.measureText(topLabel, AXIS_WIDTH - AXIS_GAP, AXIS)
        val hourHeight = hourLabelsHeight(plotWidth)
        val pad = tickHeight / 2f
        return Block(pad + RISK_HEIGHT + pad + AXIS_GAP + hourHeight, gapBefore = CHART_GAP) { left, top ->
            val plotTop = top + pad
            val bottom = plotTop + RISK_HEIGHT
            painter.line(left, plotTop, left + plotWidth, plotTop, GRID, THIN, dashed = false)
            painter.line(left, bottom, left + plotWidth, bottom, HEAD_RULE, THIN, dashed = false)
            painter.text(left + plotWidth + AXIS_GAP, plotTop - tickHeight / 2f, AXIS_WIDTH - AXIS_GAP, topLabel, AXIS, PdfAlign.END)
            painter.text(left + plotWidth + AXIS_GAP, bottom - tickHeight / 2f, AXIS_WIDTH - AXIS_GAP, percent(0.0), AXIS, PdfAlign.END)
            val slot = plotWidth / ReportGeometry.HOURS
            val barWidth = slot * BAR_SHARE_OF_SLOT
            hours.forEach { hour ->
                val x = left + ReportGeometry.xOfHourStart(hour.hour, plotWidth) + (slot - barWidth) / 2f
                val below = ReportGeometry.barHeight(hour.belowPercent, axisTop, RISK_HEIGHT)
                val veryLow = ReportGeometry.barHeight(hour.veryLowPercent, axisTop, RISK_HEIGHT).coerceAtMost(below)
                if (below - veryLow > 0f) painter.rect(x, bottom - below, barWidth, below - veryLow, bandColor(GlucoseBand.LOW), null, 0f)
                if (veryLow > 0f) painter.rect(x, bottom - veryLow, barWidth, veryLow, bandColor(GlucoseBand.VERY_LOW), null, 0f)
            }
            // An hour without data is not 0 %: a short grey mark shows that nothing is known there.
            ReportGeometry.hoursWithoutData(hours).forEach { hour ->
                val x = left + ReportGeometry.xOfHour(hour, plotWidth)
                painter.line(x, bottom, x, bottom - NO_DATA_MARK, MUTED, LINE, dashed = false)
            }
            hourLabels(left, bottom + pad + AXIS_GAP, plotWidth)
        }
    }

    private fun hourLabelsHeight(plotWidth: Float): Float =
        HOUR_LABELS.maxOf { painter.measureText(t(ReportTexts.hour(it)), plotWidth / HOUR_LABELS.size, AXIS) }

    private fun hourLabels(left: Float, top: Float, plotWidth: Float) {
        HOUR_LABELS.forEach { hour ->
            painter.text(left + ReportGeometry.xOfHourStart(hour, plotWidth), top, plotWidth / HOUR_LABELS.size, t(ReportTexts.hour(hour)), AXIS, PdfAlign.START)
        }
    }

    // ---- Texts ----

    /** The text of [ref]; an argument that is itself a [TextRef] (a phase inside a sentence) is resolved first. */
    private fun t(ref: TextRef, vararg args: Any?): String = ReportTexts.resolve(if (args.isEmpty()) ref else ref.withArgs(*args), text)

    private fun percent(value: Double): String = t(ApsStrings.aimi_report_percent, value)

    private fun points(value: Double): String = t(ApsStrings.aimi_report_points, value)

    private fun units(value: Double): String = t(ApsStrings.aimi_report_units, value)

    private fun minutes(startMs: Long, endMs: Long): Int = ((endMs - startMs) / MINUTE_MS).toInt()

    /**
     * The change against the period before, or null when there is no period before to compare with. Its verdict follows
     * [ReportRules.verdict]: [higherIsBetter] for time in range only.
     */
    private fun delta(current: Double, previous: Double?, same: Double, higherIsBetter: Boolean, size: (Double) -> String): Delta? {
        if (previous == null) return null
        val change = ReportRules.change(current, previous, same)
        val text = if (change == ReportChange.SAME) t(ApsStrings.aimi_report_pdf_delta_same) else size(abs(current - previous))
        return Delta(change, ReportRules.verdict(change, higherIsBetter), text)
    }

    private fun bandColor(band: GlucoseBand): PdfColor = when (band) {
        GlucoseBand.VERY_HIGH -> BAND_VERY_HIGH
        GlucoseBand.HIGH      -> BAND_HIGH
        GlucoseBand.IN_RANGE  -> BAND_IN_RANGE
        GlucoseBand.LOW       -> BAND_LOW
        GlucoseBand.VERY_LOW  -> BAND_VERY_LOW
    }

    companion object {

        // Print colors: a PDF is often printed, so they do not follow the phone theme.
        val INK = PdfColor(25, 28, 34)
        val MUTED = PdfColor(85, 90, 102)
        val LABEL = PdfColor(113, 118, 138)
        val RULE = PdfColor(150, 150, 150)
        val HEAD_RULE = PdfColor(217, 218, 225)
        val LIGHT_RULE = PdfColor(228, 229, 234)
        val ROW_RULE = PdfColor(236, 236, 241)
        val GRID = PdfColor(231, 231, 238)
        val WHITE = PdfColor(255, 255, 255)

        val ACCENT = PdfColor(106, 95, 181)
        val ACCENT_INK = PdfColor(70, 58, 150)
        val ACCENT_BACKGROUND = PdfColor(236, 234, 253)
        val TILE_BACKGROUND = PdfColor(244, 244, 247)

        /** A change for the better, a change for the worse, no change: the labels under the key numbers. */
        val BETTER_INK = PdfColor(23, 114, 69)
        val BETTER_BACKGROUND = PdfColor(226, 245, 233)
        val WORSE_INK = PdfColor(180, 35, 24)
        val WORSE_BACKGROUND = PdfColor(253, 232, 232)
        val SAME_BACKGROUND = PdfColor(236, 236, 241)
        val WARNING = WORSE_INK

        // The zones differ in lightness too, so the zone bar keeps some meaning in black and white.
        val BAND_VERY_HIGH = PdfColor(194, 65, 12)
        val BAND_HIGH = PdfColor(245, 158, 11)
        val BAND_IN_RANGE = PdfColor(22, 163, 74)
        val BAND_LOW = PdfColor(239, 68, 68)
        val BAND_VERY_LOW = PdfColor(153, 27, 27)

        val AGP_WIDE = PdfColor(231, 229, 243)
        val AGP_NARROW = PdfColor(193, 186, 224)
        val AGP_MEDIAN = PdfColor(91, 79, 166)

        /** The dashed target lines of the AGP and their legend: orange for the top of the range, red for the bottom. */
        val TARGET_HIGH = BAND_HIGH
        val TARGET_LOW = BAND_LOW

        val INSULIN_BASAL = PdfColor(34, 184, 207)
        val INSULIN_SMB = PdfColor(59, 130, 196)
        val INSULIN_BOLUS = PdfColor(94, 53, 177)
        val INSULIN_EXTENDED = PdfColor(0, 121, 107)

        val TITLE = PdfTextStyle(20f, bold = true, color = INK)
        val SUBTITLE = PdfTextStyle(8f, bold = true, color = ACCENT)
        val HEADING = PdfTextStyle(11.5f, bold = true, color = INK)
        val WARNING_HEADING = PdfTextStyle(11.5f, bold = true, color = WARNING)
        val BODY = PdfTextStyle(9.5f, bold = false, color = INK)
        val BODY_BOLD = PdfTextStyle(9.5f, bold = true, color = INK)
        val WARNING_TEXT = PdfTextStyle(9f, bold = true, color = WARNING)
        val TABLE = PdfTextStyle(9f, bold = false, color = INK)
        val TABLE_BOLD = PdfTextStyle(9f, bold = true, color = INK)
        val TABLE_HEAD = PdfTextStyle(7.5f, bold = true, color = LABEL)
        val META = PdfTextStyle(8.5f, bold = false, color = MUTED)
        val SMALL = PdfTextStyle(8.5f, bold = false, color = MUTED)
        val GLOSSARY = PdfTextStyle(7.5f, bold = false, color = MUTED)
        val AXIS = PdfTextStyle(7f, bold = false, color = LABEL)
        val TILE_LABEL = PdfTextStyle(7f, bold = true, color = LABEL)
        val TILE_VALUE = PdfTextStyle(17f, bold = true, color = INK)
        val HERO_VALUE = PdfTextStyle(22f, bold = true, color = ACCENT_INK)
        val TILE_UNIT = PdfTextStyle(8f, bold = false, color = LABEL)
        val BADGE = PdfTextStyle(8f, bold = true, color = ACCENT_INK)
        val PILL_BETTER = PdfTextStyle(7.5f, bold = true, color = BETTER_INK)
        val PILL_WORSE = PdfTextStyle(7.5f, bold = true, color = WORSE_INK)
        val PILL_SAME = PdfTextStyle(7.5f, bold = true, color = MUTED)

        /** The text style of the label of a change, by its verdict. */
        fun pillStyle(verdict: ReportVerdict): PdfTextStyle = when (verdict) {
            ReportVerdict.BETTER -> PILL_BETTER
            ReportVerdict.WORSE  -> PILL_WORSE
            ReportVerdict.SAME   -> PILL_SAME
        }

        /** The background of the label of a change, by its verdict. */
        fun pillBackground(verdict: ReportVerdict): PdfColor = when (verdict) {
            ReportVerdict.BETTER -> BETTER_BACKGROUND
            ReportVerdict.WORSE  -> WORSE_BACKGROUND
            ReportVerdict.SAME   -> SAME_BACKGROUND
        }

        /** The whole width of the text on a page, and the width of one of two columns side by side. */
        const val FULL = ReportPage.CONTENT_WIDTH
        const val COLUMN_GUTTER = 18f
        const val COLUMN_WIDTH = (FULL - COLUMN_GUTTER) / 2f

        /**
         * A section or a pair of columns up to this share of a page moves whole to the next page when it does not fit.
         * A longer one flows, so that no page is left mostly empty.
         */
        const val KEEP_TOGETHER_SHARE = 0.5f

        /** Share of a small table of a group (the cycles side by side) taken by the row names. */
        const val TABLE_FIRST_SHARE = 0.28f

        const val SECTION_GAP = 14f
        const val BLOCK_GAP = 4f
        const val HEADING_SPACE = 5f
        const val CHART_GAP = 6f
        const val BAR_GAP = 4f
        const val GLOSSARY_GAP = 5f
        const val FOOTER_GAP = 12f
        const val FOOTER_RULE_GAP = 4f
        const val FOOTER_PAGE_WIDTH = 110f
        const val FOOTER_NOTE_WIDTH = ReportPage.CONTENT_WIDTH - FOOTER_PAGE_WIDTH

        /** The widest page number the footer has room for, to measure its height before the pages are known. */
        const val LONGEST_PAGE_NUMBER = 999

        const val HEADER_LEFT_SHARE = 0.55f
        const val SUBTITLE_GAP = 2f
        const val HEADER_RULE_GAP = 8f
        const val ACCENT_RULE = 2.5f

        const val HERO_SHARE = 1.5f
        const val TILE_GAP = 7f
        const val TILE_PAD = 8f
        const val TILE_RADIUS = 9f
        const val TILE_LINE_GAP = 2f
        const val PILL_GAP = 4f
        const val PILL_PAD_H = 5f
        const val PILL_PAD_V = 1.5f
        /** A generous guess of the width of a letter, as a share of the font size, for the width of a pill. */
        const val PILL_CHAR_SHARE = 0.68f
        const val ARROW_SIZE = 5f
        const val ARROW_SPACE = 8f
        const val CORNER_STEPS = 4

        const val CARD_PAD_H = 8f
        const val CARD_PAD_V = 5f
        const val CARD_RADIUS = 8f

        const val ZONE_SHARE = 0.5f
        const val TARGET_SHARE = 0.32f
        const val TIME_SHARE = 0.18f
        const val START_SHARE = 0.4f
        const val LENGTH_SHARE = 0.2f
        const val VALUE_COLUMN_SHARE = 0.2f
        const val SEVERITY_SHARE = 0.2f
        const val CELL_GAP = 6f
        const val ROW_PAD = 3f

        const val VALUE_SHARE = 0.42f
        const val COLUMN_GAP = 8f
        const val INDENT = 14f
        const val DOT_SIZE = 7f
        const val DOT_TOP = 2f
        const val MARK_SPACE = 12f
        const val BULLET_SIZE = 3f
        const val BULLET_INSET = 2f
        const val BULLET_TOP = 4.5f

        const val LEGEND_COLUMNS = 3
        const val LEGEND_SAMPLE = 14f
        const val LEGEND_SAMPLE_GAP = 4f
        const val LEGEND_ROW_GAP = 3f
        const val LEGEND_LINE_TOP = 5f
        const val LEGEND_DOT_TOP = 1.5f

        const val THIN = 0.5f
        const val HAIRLINE = 0.25f
        const val LINE = 1.25f
        const val MEDIAN_LINE = 1.75f
        const val BAR_SEPARATOR = 1f

        const val ZONE_BAR_HEIGHT = 13f
        const val INSULIN_BAR_HEIGHT = 11f
        const val AGP_HEIGHT = 150f
        const val RISK_HEIGHT = 80f
        const val AXIS_WIDTH = 32f
        const val AXIS_GAP = 4f
        const val GRID_HOURS = 3
        const val NO_DATA_MARK = 6f
        const val BAR_SHARE_OF_SLOT = 0.7f

        val HOUR_LABELS = listOf(0, 6, 12, 18)

        private const val MINUTE_MS = 60_000L
    }
}
