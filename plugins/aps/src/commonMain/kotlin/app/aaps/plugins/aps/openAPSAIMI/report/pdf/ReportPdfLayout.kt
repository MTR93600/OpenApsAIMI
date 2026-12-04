package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.core.utils.glucosestats.GlucoseHourSummary
import app.aaps.core.utils.glucosestats.GlucoseSummary
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.EpisodeDetector
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealth
import app.aaps.plugins.aps.openAPSAIMI.report.ReportInsulin
import app.aaps.plugins.aps.openAPSAIMI.report.ReportMl
import app.aaps.plugins.aps.openAPSAIMI.report.RiseEpisode
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ChartPoint
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportChange
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportFormat
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportGeometry
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportRules
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportTexts
import kotlin.math.abs
import kotlin.math.max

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

    /** A smaller grey line, for a badge or a warning. */
    data class Note(override val text: String) : ReportPdfExtraBlock

    /** A bold line over a group of blocks. */
    data class Subheading(override val text: String) : ReportPdfExtraBlock

    /** One item of a list, with the same mark as the other lists of the PDF. */
    data class Bullet(override val text: String) : ReportPdfExtraBlock
}

/**
 * The pages of the AIMI report PDF, for the doctor. Shared code: the same pages on Android and iOS. The platform only
 * draws, through [painter].
 *
 * The content follows the screen (`AimiReportScreen`) and uses the same numbers ([AimiReport]), the same rules
 * ([ReportRules]) and the same chart geometry ([ReportGeometry]). The PDF adds the hypos and long high periods one by
 * one, and a footer on every page with the page number and a note that this is not medical advice.
 *
 * Page breaks: the layout is a list of sections, each a list of blocks (a heading, a row, a paragraph, a chart). A
 * section that fits on one page is never cut: it moves to the next page whole. A longer section, such as a long list
 * of hypos, flows block by block. A block is never cut, so a chart is always on one page, and a heading always stays
 * with the block under it.
 *
 * Without sensor data the report keeps only what is still true: the notice, insulin, technical health and ML. A
 * count of zero hypos over days without data would read like a good result.
 *
 * Colors are chosen to stay readable in black and white: every colored part also has its number written next to it.
 *
 * @param text turns a text reference into text in the phone language
 * @param format glucose in the user's unit, dates in the phone's format
 */
class ReportPdfLayout(
    private val painter: ReportPainter,
    private val text: (TextRef) -> String,
    private val format: ReportFormat
) {

    /** One part of a page: it is [height] points high and draws itself from the top it is given. */
    private class Block(val height: Float, val draw: (top: Float) -> Unit)

    /** A section of the report: its first block is the heading. */
    private class Section(val blocks: List<Block>)

    private class Placed(val page: Int, val top: Float, val block: Block)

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
        val placed = paginate(sections(report, generatedAtMs, extraSections), bodyBottom = footerTop - FOOTER_GAP)
        val pages = (placed.maxOfOrNull { it.page } ?: 0) + 1
        for (page in 0 until pages) {
            painter.newPage()
            placed.filter { it.page == page }.forEach { it.block.draw(it.top) }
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
        sections.forEach { section ->
            val blocks = section.blocks
            val height = blocks.sumOf { it.height.toDouble() }.toFloat() + BLOCK_GAP * (blocks.size - 1)
            // A section that fits on one page is never cut: it starts on the next page instead.
            if (!empty && y + SECTION_GAP + height > bodyBottom && height <= bodyHeight) breakPage()
            blocks.forEachIndexed { index, block ->
                // A heading stays with the block under it.
                val need = if (index == 0 && blocks.size > 1) block.height + BLOCK_GAP + blocks[1].height else block.height
                var gap = when {
                    empty      -> 0f
                    index == 0 -> SECTION_GAP
                    else       -> BLOCK_GAP
                }
                if (!empty && y + gap + need > bodyBottom) {
                    breakPage()
                    gap = 0f
                }
                y += gap
                placed += Placed(page, y, block)
                y += block.height
                empty = false
            }
        }
        return placed
    }

    private fun drawFooter(top: Float, note: String, page: Int, pages: Int) {
        painter.line(ReportPage.MARGIN, top, ReportPage.MARGIN + ReportPage.CONTENT_WIDTH, top, RULE, THIN, dashed = false)
        val textTop = top + FOOTER_RULE_GAP
        painter.text(ReportPage.MARGIN, textTop, FOOTER_NOTE_WIDTH, note, SMALL, PdfAlign.START)
        painter.text(ReportPage.MARGIN + FOOTER_NOTE_WIDTH, textTop, FOOTER_PAGE_WIDTH, t(ApsStrings.aimi_report_pdf_page, page, pages), SMALL, PdfAlign.END)
    }

    // ---- Sections ----

    private fun sections(report: AimiReport, generatedAtMs: Long, extraSections: List<ReportPdfExtraSection>): List<Section> = buildList {
        add(headerSection(report, generatedAtMs))
        if (report.cgmCoverage < ReportRules.LOW_COVERAGE) {
            add(Section(listOf(heading(t(ApsStrings.aimi_report_low_coverage_title), warning = true), paragraph(t(ApsStrings.aimi_report_low_coverage_warning)))))
        }
        val glucose = report.glucose
        if (glucose == null) {
            add(Section(listOf(heading(t(ApsStrings.aimi_report_section_glucose)), paragraph(t(ApsStrings.aimi_report_no_glucose)))))
            add(insulinSection(report.insulin))
            report.health?.let { add(healthSection(it)) }
            report.ml?.let { add(mlSection(it, report)) }
            extraSections.forEach { add(extraSection(it)) }
            return@buildList
        }
        add(glucoseSection(glucose, report.previousGlucose))
        add(hypoRiskSection(glucose))
        add(agpSection(glucose))
        add(eventsSection(report))
        hypoListSection(report)?.let { add(it) }
        hyperListSection(report)?.let { add(it) }
        add(insulinSection(report.insulin))
        add(mealsSection(report))
        report.health?.let { add(healthSection(it)) }
        report.ml?.let { add(mlSection(it, report)) }
        add(highlightsSection(report))
        extraSections.forEach { add(extraSection(it)) }
        add(legendSection())
    }

    private fun headerSection(report: AimiReport, generatedAtMs: Long): Section = Section(
        listOf(
            heading(t(ApsStrings.aimi_report_title), style = TITLE),
            paragraph(t(ApsStrings.aimi_report_footer_period, format.date(report.firstDay), format.date(report.lastDay), report.period.days), BODY_BOLD),
            paragraph(t(ApsStrings.aimi_report_footer_generated, format.dateTime(generatedAtMs))),
            paragraph(t(ApsStrings.aimi_report_cgm_coverage, report.cgmCoverage * 100.0)),
            paragraph(t(ApsStrings.aimi_report_valid_days, report.validDays, report.period.days)),
            paragraph(t(ApsStrings.aimi_report_units_note, format.glucoseUnit), SMALL),
            paragraph(t(ApsStrings.aimi_report_footer_disclaimer), SMALL)
        )
    )

    private fun glucoseSection(glucose: GlucoseSummary, previous: GlucoseSummary?): Section {
        val lowToHigh = ReportRules.BANDS_HIGH_TO_LOW.asReversed()
        val blocks = mutableListOf(
            heading(t(ApsStrings.aimi_report_section_glucose)),
            paragraph(t(ApsStrings.aimi_report_tir_title), BODY_BOLD),
            stackedBar(lowToHigh.map { glucose.bandPercent[it] ?: 0.0 }, lowToHigh.map { bandColor(it) }, TIR_BAR_HEIGHT)
        )
        ReportRules.BANDS_HIGH_TO_LOW.forEach { band ->
            val percent = glucose.bandPercent[band] ?: 0.0
            blocks += valueRow(
                label = t(ReportTexts.band(band, format)),
                value = percent(percent),
                detail = if (band == GlucoseBand.IN_RANGE) change(percent, previous?.bandPercent?.get(GlucoseBand.IN_RANGE), ReportRules.SAME_POINTS, ::points) else null,
                dot = bandColor(band)
            )
        }
        blocks += valueRow(t(ApsStrings.aimi_report_time_below), percent(glucose.belowPercent), change(glucose.belowPercent, previous?.belowPercent, ReportRules.SAME_POINTS, ::points))
        blocks += valueRow(
            t(ApsStrings.aimi_report_mean), format.glucoseWithUnit(glucose.meanMgdl),
            change(glucose.meanMgdl, previous?.meanMgdl, ReportRules.SAME_MGDL) { format.glucoseWithUnit(it) }
        )
        blocks += valueRow(t(ApsStrings.aimi_report_gmi), percent(glucose.gmiPercent), change(glucose.gmiPercent, previous?.gmiPercent, ReportRules.SAME_POINTS, ::points))
        blocks += valueRow(
            t(ApsStrings.aimi_report_cv), percent(glucose.coefficientOfVariation),
            change(glucose.coefficientOfVariation, previous?.coefficientOfVariation, ReportRules.SAME_POINTS, ::points)
        )
        blocks += valueRow(t(ApsStrings.aimi_report_lbgi), t(ApsStrings.aimi_report_decimal, glucose.lbgi))
        return Section(blocks)
    }

    private fun hypoRiskSection(glucose: GlucoseSummary): Section {
        val blocks = mutableListOf(
            heading(t(ApsStrings.aimi_report_section_hypo_risk)),
            paragraph(t(ApsStrings.aimi_report_hypo_risk_description, format.glucoseWithUnit(EpisodeDetector.HYPO_MGDL)), SMALL)
        )
        val highest = glucose.hourly.maxByOrNull { it.belowPercent }
        if (highest == null || highest.belowPercent <= 0.0) {
            blocks += paragraph(t(ApsStrings.aimi_report_hypo_risk_none))
        } else {
            blocks += hypoRiskChart(glucose.hourly)
            if (ReportGeometry.hoursWithoutData(glucose.hourly).isNotEmpty()) blocks += paragraph(t(ApsStrings.aimi_report_hypo_risk_no_data), SMALL)
            blocks += paragraph(t(ApsStrings.aimi_report_hypo_risk_highest, percent(highest.belowPercent), t(ReportTexts.hour(highest.hour))))
        }
        return Section(blocks)
    }

    private fun agpSection(glucose: GlucoseSummary): Section = Section(
        listOf(
            heading(t(ApsStrings.aimi_report_agp_title)),
            paragraph(t(ApsStrings.aimi_report_agp_description), SMALL),
            agpChart(glucose.hourly),
            legendRow(t(ApsStrings.aimi_report_agp_median), AGP_MEDIAN),
            legendRow(t(ApsStrings.aimi_report_agp_p25_p75), AGP_NARROW),
            legendRow(t(ApsStrings.aimi_report_agp_p10_p90), AGP_WIDE),
            legendRow(t(ApsStrings.aimi_report_agp_target, format.glucoseWithUnit(ReportRules.LOW_MGDL), format.glucoseWithUnit(ReportRules.HIGH_MGDL)), TARGET)
        )
    )

    private fun eventsSection(report: AimiReport): Section {
        val episodes = report.episodes
        // Events are only seen on days with sensor data, so the rate is per week of such days. No days, no rate.
        fun count(count: Int): String =
            if (report.daysWithCgm > 0) t(ApsStrings.aimi_report_count_per_week, count, count * ReportRules.DAYS_PER_WEEK / report.daysWithCgm)
            else t(ApsStrings.aimi_report_count, count)
        return Section(
            listOf(
                heading(t(ApsStrings.aimi_report_section_events)),
                valueRow(t(ApsStrings.aimi_report_events_hypos), count(episodes.hypos.size)),
                valueRow(t(ApsStrings.aimi_report_events_severe_hypos), count(episodes.hypos.count { it.severe })),
                valueRow(t(ApsStrings.aimi_report_events_hypers), count(episodes.hypers.size)),
                valueRow(t(ApsStrings.aimi_report_events_rises), count(episodes.rises.size)),
                valueRow(t(ApsStrings.aimi_report_events_rebounds), count(episodes.hypos.count { it.rebound })),
                valueRow(t(ApsStrings.aimi_report_events_slow_recoveries), count(episodes.hypos.count { it.slowRecovery }))
            )
        )
    }

    /** Each hypo with its start, its length and its lowest value. Null when there is none: the events say 0. */
    private fun hypoListSection(report: AimiReport): Section? {
        val hypos = report.episodes.hypos.sortedBy { it.startMs }
        if (hypos.isEmpty()) return null
        return Section(listOf(heading(t(ApsStrings.aimi_report_pdf_hypo_list))) + hypos.map { hypo ->
            val row = if (hypo.severe) ApsStrings.aimi_report_pdf_hypo_row_severe else ApsStrings.aimi_report_pdf_hypo_row
            paragraph(t(row, format.dateTime(hypo.startMs), minutes(hypo.startMs, hypo.endMs), format.glucoseWithUnit(hypo.minMgdl)), LIST)
        })
    }

    private fun hyperListSection(report: AimiReport): Section? {
        val hypers = report.episodes.hypers.sortedBy { it.startMs }
        if (hypers.isEmpty()) return null
        return Section(listOf(heading(t(ApsStrings.aimi_report_pdf_hyper_list))) + hypers.map { hyper ->
            paragraph(t(ApsStrings.aimi_report_pdf_hyper_row, format.dateTime(hyper.startMs), minutes(hyper.startMs, hyper.endMs), format.glucoseWithUnit(hyper.maxMgdl)), LIST)
        })
    }

    private fun insulinSection(insulin: ReportInsulin?): Section {
        val title = heading(t(ApsStrings.aimi_report_section_insulin))
        if (insulin == null) return Section(listOf(title, paragraph(t(ApsStrings.aimi_report_insulin_none))))
        val blocks = mutableListOf(
            title,
            paragraph(t(ApsStrings.aimi_report_insulin_days, insulin.days), SMALL),
            stackedBar(
                listOf(insulin.basalPerDay, insulin.smbPerDay, insulin.userBolusPerDay, insulin.extendedPerDay),
                listOf(INSULIN_BASAL, INSULIN_SMB, INSULIN_BOLUS, INSULIN_EXTENDED),
                INSULIN_BAR_HEIGHT
            ),
            valueRow(t(ApsStrings.aimi_report_insulin_total), units(insulin.pumpTotalPerDay)),
            valueRow(t(ApsStrings.aimi_report_insulin_basal), units(insulin.basalPerDay), dot = INSULIN_BASAL),
            valueRow(t(ApsStrings.aimi_report_insulin_profile_basal), units(insulin.profileBasalPerDay)),
            valueRow(t(ApsStrings.aimi_report_insulin_smb), units(insulin.smbPerDay), dot = INSULIN_SMB)
        )
        insulin.prebolusPerDay?.let { blocks += valueRow(t(ApsStrings.aimi_report_insulin_prebolus), units(it), indent = INDENT) }
        blocks += valueRow(t(ApsStrings.aimi_report_insulin_user_bolus), units(insulin.userBolusPerDay), dot = INSULIN_BOLUS)
        blocks += valueRow(t(ApsStrings.aimi_report_insulin_extended), units(insulin.extendedPerDay), dot = INSULIN_EXTENDED)
        if (insulin.basalInsulinPerDay > 0.0) blocks += valueRow(t(ApsStrings.aimi_report_insulin_long_acting), units(insulin.basalInsulinPerDay))
        blocks += valueRow(t(ApsStrings.aimi_report_insulin_zero_basal), percent(insulin.zeroBasalShare * 100.0))
        blocks += valueRow(t(ApsStrings.aimi_report_insulin_high_temp), percent(insulin.highTempShare * 100.0))
        return Section(blocks)
    }

    private fun mealsSection(report: AimiReport): Section {
        val blocks = mutableListOf(heading(t(ApsStrings.aimi_report_section_meals)))
        if (report.announcementsComplete) {
            // Rises on the way out of a hypo are left out, as in the reading aids: rescue carbs are rarely logged.
            val rises = report.episodes.rises.filterNot { it.afterHypo }
            fun count(kind: RiseEpisode.Announcement): String = t(ApsStrings.aimi_report_count, rises.count { it.announcement == kind })
            blocks += valueRow(t(ApsStrings.aimi_report_meals_rises), t(ApsStrings.aimi_report_count, rises.size))
            blocks += valueRow(t(ApsStrings.aimi_report_meals_on_time), count(RiseEpisode.Announcement.ON_TIME), indent = INDENT)
            blocks += valueRow(t(ApsStrings.aimi_report_meals_late), count(RiseEpisode.Announcement.LATE), indent = INDENT)
            blocks += valueRow(t(ApsStrings.aimi_report_meals_none), count(RiseEpisode.Announcement.NONE), indent = INDENT)
        } else {
            blocks += paragraph(t(ApsStrings.aimi_report_meals_not_complete))
        }
        report.carbsPerDay?.let { blocks += valueRow(t(ApsStrings.aimi_report_meals_carbs), t(ApsStrings.aimi_report_grams, it)) }
        return Section(blocks)
    }

    private fun healthSection(health: ReportHealth): Section {
        if (health.problems.isEmpty()) {
            return Section(listOf(heading(t(ApsStrings.aimi_report_section_health)), paragraph(t(ApsStrings.aimi_report_health_ok, health.days))))
        }
        val blocks = mutableListOf(
            heading(t(ApsStrings.aimi_report_section_health), warning = true),
            paragraph(t(ApsStrings.aimi_report_health_problems, health.days, health.ticks))
        )
        health.problems.forEach { problem ->
            ReportTexts.healthKind(problem.kind)?.let { blocks += paragraph(t(it), BODY_BOLD) }
            val first = format.date(problem.firstDay)
            val last = format.date(problem.lastDay)
            blocks += paragraph(
                if (ReportTexts.isCountOnly(problem.kind) || health.ticks <= 0) t(ApsStrings.aimi_report_health_count, problem.count, problem.days, first, last)
                else t(ApsStrings.aimi_report_health_count_share, problem.count, problem.count * 100.0 / health.ticks, problem.days, first, last),
                SMALL
            )
        }
        return Section(blocks)
    }

    private fun mlSection(ml: ReportMl, report: AimiReport): Section {
        val blocks = mutableListOf(
            heading(t(ApsStrings.aimi_report_section_ml)),
            valueRow(t(ApsStrings.aimi_report_ml_runs), t(ApsStrings.aimi_report_count, ml.runs))
        )
        ml.runsKnownFromMs?.takeIf { it > format.dayStartMs(report.firstDay) }?.let { from ->
            blocks += paragraph(t(ApsStrings.aimi_report_ml_runs_known_from, format.dateTime(from)), SMALL)
        }
        val withoutModel = ml.runsWithoutModel.values.sum()
        blocks += valueRow(t(ApsStrings.aimi_report_ml_without_model), t(ApsStrings.aimi_report_count, withoutModel))
        if (withoutModel > 0) {
            ml.runsWithoutModel.entries.sortedByDescending { it.value }.forEach { (reason, count) ->
                blocks += paragraph(t(ApsStrings.aimi_report_ml_reason, reason, count), SMALL, indent = INDENT)
            }
            blocks += paragraph(t(ApsStrings.aimi_report_ml_without_model_note), SMALL)
        }
        blocks += valueRow(t(ApsStrings.aimi_report_ml_errors), t(ApsStrings.aimi_report_count, ml.errorRuns))
        blocks += valueRow(t(ApsStrings.aimi_report_ml_models_added), t(ApsStrings.aimi_report_count, ml.modelsAdded))
        if (ml.activeModels.isEmpty()) {
            blocks += paragraph(t(ApsStrings.aimi_report_ml_no_active))
        } else {
            ml.activeModels.forEach { model ->
                val since = model.activeSinceMs
                blocks += paragraph(
                    if (since != null) t(ApsStrings.aimi_report_ml_active, model.hostId, model.modelId, format.dateTime(since))
                    else t(ApsStrings.aimi_report_ml_active_no_date, model.hostId, model.modelId)
                )
            }
        }
        return Section(blocks)
    }

    private fun highlightsSection(report: AimiReport): Section {
        val blocks = mutableListOf(
            heading(t(ApsStrings.aimi_report_section_highlights)),
            paragraph(t(ApsStrings.aimi_report_highlights_intro), SMALL)
        )
        if (report.highlights.isEmpty()) {
            blocks += paragraph(t(ApsStrings.aimi_report_highlights_none))
        } else {
            report.highlights.forEach { highlight ->
                blocks += bullet(t(ReportTexts.highlight(highlight, format) { t(ReportTexts.hour(it)) }))
            }
        }
        return Section(blocks)
    }

    private fun extraSection(extra: ReportPdfExtraSection): Section =
        Section(listOf(heading(extra.title)) + extra.blocks.map { block ->
            when (block) {
                is ReportPdfExtraBlock.Paragraph  -> paragraph(block.text)
                is ReportPdfExtraBlock.Note       -> paragraph(block.text, SMALL)
                is ReportPdfExtraBlock.Subheading -> paragraph(block.text, BODY_BOLD)
                is ReportPdfExtraBlock.Bullet     -> bullet(block.text)
            }
        })

    private fun legendSection(): Section =
        Section(listOf(heading(t(ApsStrings.aimi_report_section_legend))) + ReportTexts.LEGEND.map { paragraph(t(it), SMALL) })

    // ---- Blocks ----

    private fun heading(value: String, warning: Boolean = false, style: PdfTextStyle = if (warning) WARNING_HEADING else HEADING): Block {
        val height = painter.measureText(value, ReportPage.CONTENT_WIDTH, style)
        return Block(height + HEADING_RULE_GAP) { top ->
            painter.text(ReportPage.MARGIN, top, ReportPage.CONTENT_WIDTH, value, style, PdfAlign.START)
            val y = top + height + HEADING_RULE_GAP / 2f
            painter.line(ReportPage.MARGIN, y, ReportPage.MARGIN + ReportPage.CONTENT_WIDTH, y, RULE, THIN, dashed = false)
        }
    }

    private fun paragraph(value: String, style: PdfTextStyle = BODY, indent: Float = 0f): Block {
        val width = ReportPage.CONTENT_WIDTH - indent
        return Block(painter.measureText(value, width, style)) { top -> painter.text(ReportPage.MARGIN + indent, top, width, value, style, PdfAlign.START) }
    }

    /** A sentence with a small square in front, for a list. */
    private fun bullet(value: String): Block {
        val width = ReportPage.CONTENT_WIDTH - MARK_SPACE
        return Block(painter.measureText(value, width, BODY)) { top ->
            painter.rect(ReportPage.MARGIN + BULLET_INSET, top + BULLET_TOP, BULLET_SIZE, BULLET_SIZE, INK, null, 0f)
            painter.text(ReportPage.MARGIN + MARK_SPACE, top, width, value, BODY, PdfAlign.START)
        }
    }

    /** A label on the left and its value on the right, with an optional color square and a smaller line under the value. */
    private fun valueRow(label: String, value: String, detail: String? = null, dot: PdfColor? = null, indent: Float = 0f): Block {
        val markSpace = if (dot != null) MARK_SPACE else 0f
        val valueWidth = ReportPage.CONTENT_WIDTH * VALUE_SHARE
        val labelWidth = ReportPage.CONTENT_WIDTH - valueWidth - indent - markSpace - COLUMN_GAP
        val labelHeight = painter.measureText(label, labelWidth, BODY)
        val valueHeight = painter.measureText(value, valueWidth, BODY)
        val detailHeight = detail?.let { painter.measureText(it, valueWidth, SMALL) } ?: 0f
        return Block(max(labelHeight, valueHeight + detailHeight)) { top ->
            val left = ReportPage.MARGIN + indent
            if (dot != null) painter.rect(left, top + DOT_TOP, DOT_SIZE, DOT_SIZE, dot, INK, HAIRLINE)
            painter.text(left + markSpace, top, labelWidth, label, BODY, PdfAlign.START)
            val valueLeft = ReportPage.MARGIN + ReportPage.CONTENT_WIDTH - valueWidth
            painter.text(valueLeft, top, valueWidth, value, BODY, PdfAlign.END)
            detail?.let { painter.text(valueLeft, top + valueHeight, valueWidth, it, SMALL, PdfAlign.END) }
        }
    }

    /** A color square and its meaning, under a chart. */
    private fun legendRow(label: String, color: PdfColor): Block {
        val width = ReportPage.CONTENT_WIDTH - MARK_SPACE
        return Block(painter.measureText(label, width, SMALL)) { top ->
            painter.rect(ReportPage.MARGIN, top + LEGEND_DOT_TOP, DOT_SIZE, DOT_SIZE, color, INK, HAIRLINE)
            painter.text(ReportPage.MARGIN + MARK_SPACE, top, width, label, SMALL, PdfAlign.START)
        }
    }

    /** A bar over the whole width made of one part per value, each as long as its share of the sum. */
    private fun stackedBar(values: List<Double>, colors: List<PdfColor>, height: Float): Block = Block(height) { top ->
        ReportGeometry.stack(values, ReportPage.CONTENT_WIDTH).forEachIndexed { index, segment ->
            if (segment.length > 0f) painter.rect(ReportPage.MARGIN + segment.start, top, segment.length, height, colors[index], WHITE, HAIRLINE)
        }
        painter.rect(ReportPage.MARGIN, top, ReportPage.CONTENT_WIDTH, height, null, INK, HAIRLINE)
    }

    /** The AGP, as on the screen: median, 25th to 75th and 10th to 90th percentile per hour, with the target lines. */
    private fun agpChart(hours: List<GlucoseHourSummary>): Block {
        val axis = ReportGeometry.glucoseAxis(hours)
        val plotWidth = ReportPage.CONTENT_WIDTH - AXIS_WIDTH
        val tickHeight = painter.measureText(format.glucose(axis.maxMgdl), AXIS_WIDTH - AXIS_GAP, AXIS)
        val hourHeight = hourLabelsHeight(plotWidth)
        val pad = tickHeight / 2f
        return Block(pad + AGP_HEIGHT + pad + AXIS_GAP + hourHeight) { top ->
            val left = ReportPage.MARGIN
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
                    painter.path(onPage(ReportGeometry.line(run, { it.medianMgdl }, axis, plotWidth, AGP_HEIGHT)), closed = false, fill = null, stroke = AGP_MEDIAN, strokeWidth = LINE)
                }
            }
            // The target lines go over the bands: the bands are not see-through on paper.
            listOf(ReportRules.LOW_MGDL, ReportRules.HIGH_MGDL).forEach { value ->
                val y = plotTop + ReportGeometry.yOf(value, axis, AGP_HEIGHT)
                painter.line(left, y, left + plotWidth, y, TARGET, LINE, dashed = true)
            }
            hourLabels(left, plotTop + AGP_HEIGHT + pad + AXIS_GAP, plotWidth)
        }
    }

    /** The share of time below 70 mg/dL per hour, with the part below 54 mg/dL darker, as on the screen. */
    private fun hypoRiskChart(hours: List<GlucoseHourSummary>): Block {
        val axisTop = ReportGeometry.riskAxisTop(hours.map { it.belowPercent })
        val plotWidth = ReportPage.CONTENT_WIDTH - AXIS_WIDTH
        val topLabel = percent(axisTop)
        val tickHeight = painter.measureText(topLabel, AXIS_WIDTH - AXIS_GAP, AXIS)
        val hourHeight = hourLabelsHeight(plotWidth)
        val pad = tickHeight / 2f
        return Block(pad + RISK_HEIGHT + pad + AXIS_GAP + hourHeight) { top ->
            val left = ReportPage.MARGIN
            val plotTop = top + pad
            val bottom = plotTop + RISK_HEIGHT
            painter.line(left, plotTop, left + plotWidth, plotTop, GRID, THIN, dashed = false)
            painter.line(left, bottom, left + plotWidth, bottom, RULE, THIN, dashed = false)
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

    private fun t(ref: TextRef, vararg args: Any?): String = text(if (args.isEmpty()) ref else ref.withArgs(*args))

    private fun percent(value: Double): String = t(ApsStrings.aimi_report_percent, value)

    private fun points(value: Double): String = t(ApsStrings.aimi_report_points, value)

    private fun units(value: Double): String = t(ApsStrings.aimi_report_units, value)

    private fun minutes(startMs: Long, endMs: Long): Int = ((endMs - startMs) / MINUTE_MS).toInt()

    /** The change against the period before, or null when there is no period before to compare with. */
    private fun change(current: Double, previous: Double?, same: Double, size: (Double) -> String): String? {
        if (previous == null) return null
        val sizeText = size(abs(current - previous))
        return when (ReportRules.change(current, previous, same)) {
            ReportChange.SAME -> t(ApsStrings.aimi_report_change_same)
            ReportChange.MORE -> t(ApsStrings.aimi_report_change_more, sizeText)
            ReportChange.LESS -> t(ApsStrings.aimi_report_change_less, sizeText)
        }
    }

    private fun bandColor(band: GlucoseBand): PdfColor = when (band) {
        GlucoseBand.VERY_HIGH -> BAND_VERY_HIGH
        GlucoseBand.HIGH      -> BAND_HIGH
        GlucoseBand.IN_RANGE  -> BAND_IN_RANGE
        GlucoseBand.LOW       -> BAND_LOW
        GlucoseBand.VERY_LOW  -> BAND_VERY_LOW
    }

    companion object {

        // Print colors: a PDF is often printed, so they do not follow the phone theme. Each differs in lightness too.
        val INK = PdfColor(33, 33, 33)
        val MUTED = PdfColor(97, 97, 97)
        val RULE = PdfColor(150, 150, 150)
        val GRID = PdfColor(215, 215, 215)
        val WHITE = PdfColor(255, 255, 255)
        val WARNING = PdfColor(183, 28, 28)

        val BAND_VERY_HIGH = PdfColor(191, 54, 12)
        val BAND_HIGH = PdfColor(255, 179, 0)
        val BAND_IN_RANGE = PdfColor(46, 125, 50)
        val BAND_LOW = PdfColor(229, 57, 53)
        val BAND_VERY_LOW = PdfColor(127, 0, 0)

        val AGP_WIDE = PdfColor(197, 214, 236)
        val AGP_NARROW = PdfColor(125, 158, 206)
        val AGP_MEDIAN = PdfColor(21, 52, 110)
        /** Both target lines and their legend: one color for one range. */
        val TARGET = BAND_IN_RANGE

        val INSULIN_BASAL = PdfColor(120, 144, 156)
        val INSULIN_SMB = PdfColor(30, 136, 229)
        val INSULIN_BOLUS = PdfColor(94, 53, 177)
        val INSULIN_EXTENDED = PdfColor(0, 121, 107)

        val TITLE = PdfTextStyle(20f, bold = true, color = INK)
        val HEADING = PdfTextStyle(13f, bold = true, color = INK)
        val WARNING_HEADING = PdfTextStyle(13f, bold = true, color = WARNING)
        val BODY = PdfTextStyle(10f, bold = false, color = INK)
        val BODY_BOLD = PdfTextStyle(10f, bold = true, color = INK)
        val LIST = PdfTextStyle(9f, bold = false, color = INK)
        val SMALL = PdfTextStyle(8.5f, bold = false, color = MUTED)
        val AXIS = PdfTextStyle(7.5f, bold = false, color = MUTED)

        const val SECTION_GAP = 16f
        const val BLOCK_GAP = 4f
        const val HEADING_RULE_GAP = 6f
        const val FOOTER_GAP = 12f
        const val FOOTER_RULE_GAP = 4f
        const val FOOTER_PAGE_WIDTH = 110f
        const val FOOTER_NOTE_WIDTH = ReportPage.CONTENT_WIDTH - FOOTER_PAGE_WIDTH

        /** The widest page number the footer has room for, to measure its height before the pages are known. */
        const val LONGEST_PAGE_NUMBER = 999

        const val VALUE_SHARE = 0.36f
        const val COLUMN_GAP = 8f
        const val INDENT = 16f
        const val DOT_SIZE = 7f
        const val DOT_TOP = 2.5f
        const val LEGEND_DOT_TOP = 1.5f
        const val MARK_SPACE = 12f
        const val BULLET_SIZE = 3f
        const val BULLET_INSET = 2f
        const val BULLET_TOP = 4.5f

        const val THIN = 0.5f
        const val HAIRLINE = 0.25f
        const val LINE = 1.25f

        const val TIR_BAR_HEIGHT = 16f
        const val INSULIN_BAR_HEIGHT = 12f
        const val AGP_HEIGHT = 170f
        const val RISK_HEIGHT = 100f
        const val AXIS_WIDTH = 40f
        const val AXIS_GAP = 4f
        const val GRID_HOURS = 3
        const val NO_DATA_MARK = 6f
        const val BAR_SHARE_OF_SLOT = 0.7f

        val HOUR_LABELS = listOf(0, 6, 12, 18)

        private const val MINUTE_MS = 60_000L
    }
}
