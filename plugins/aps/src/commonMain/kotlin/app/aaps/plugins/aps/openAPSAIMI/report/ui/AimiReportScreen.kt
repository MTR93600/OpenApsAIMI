package app.aaps.plugins.aps.openAPSAIMI.report.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.glass.aapsGlass
import app.aaps.core.ui.compose.preference.ProvidePreferenceTheme
import app.aaps.core.ui.compose.stringResource
import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.core.utils.glucosestats.GlucoseSummary
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.DayEpisodes
import app.aaps.plugins.aps.openAPSAIMI.report.EpisodeDetector
import app.aaps.plugins.aps.openAPSAIMI.report.ReportConditions
import app.aaps.plugins.aps.openAPSAIMI.report.ReportCycle
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealth
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHighlights
import app.aaps.plugins.aps.openAPSAIMI.report.ReportInsulin
import app.aaps.plugins.aps.openAPSAIMI.report.ReportMl
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import app.aaps.plugins.aps.openAPSAIMI.report.RiseEpisode
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiCause
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiResult
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiTexts
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportRules.DAYS_PER_WEEK
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportRules.LOW_COVERAGE
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportRules.SAME_MGDL
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportRules.SAME_POINTS
import kotlin.math.abs

/**
 * The AIMI report of a period, for the discussion with the doctor. Read only.
 *
 * The numbers come from `ReportRepository` through [load]; this file only shows them. Glucose is shown in the user's
 * unit and dates in the phone's format through [format]. Shared code: the same screen runs on Android and iOS. The
 * screen has its own fixed "glass" look, see [ReportGlass].
 *
 * @param now the clock, for the time the report was made
 * @param pdf writes and shares the PDF of the report. Null where this platform cannot make a PDF: the button is then
 * not shown at all, rather than shown and dead.
 * @param ai the AI interpretation, asked only from its button. Null where the screen offers none.
 */
@Composable
internal fun AimiReportScreen(
    load: ReportLoader,
    format: ReportFormat,
    now: () -> Long,
    onBack: () -> Unit,
    pdf: ReportPdfActions? = null,
    ai: ReportAiActions? = null,
) {
    // The scope of the screen: leaving it cancels a running build. The repository keeps the days already built.
    val scope = rememberCoroutineScope()
    val holder = remember { AimiReportStateHolder(load, scope, now, pdf = pdf, ai = ai) }
    LaunchedEffect(holder) { holder.start() }
    val state by holder.state.collectAsState()
    val pdfState by holder.pdfState.collectAsState()
    val aiState by holder.aiState.collectAsState()
    val includeAi by holder.includeAiInPdf.collectAsState()
    val includeConditions by holder.includeConditionsInAi.collectAsState()

    AimiReportContent(
        state = state,
        pdfState = if (holder.pdfAvailable) pdfState else null,
        aiState = aiState,
        includeAi = includeAi,
        format = format,
        onBack = onBack,
        onSelect = holder::select,
        onExportPdf = holder::exportPdf,
        onIncludeAi = holder::setIncludeAiInPdf,
        onRetry = holder::retry,
        onRequestAi = holder::requestAi,
        includeConditions = includeConditions,
        onIncludeConditions = holder::setIncludeConditionsInAi,
    )
}

/**
 * The report screen without its state holder, so it can be shown in a preview.
 *
 * @param pdfState the PDF button, or null when this platform cannot make a PDF: the button is then not shown
 * @param includeConditions the state of the box "include cycle and inflammatory disease data in the AI analysis"
 */
@Composable
internal fun AimiReportContent(
    state: ReportUiState,
    pdfState: PdfExportState?,
    aiState: ReportAiState,
    includeAi: Boolean,
    format: ReportFormat,
    onBack: () -> Unit,
    onSelect: (ReportPeriod) -> Unit,
    onExportPdf: () -> Unit,
    onIncludeAi: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onRequestAi: () -> Unit,
    includeConditions: Boolean = false,
    onIncludeConditions: (Boolean) -> Unit = {},
) {
    val ready = state.content is ReportContent.Ready
    // The choice exists only when there is a validated AI text to put in the PDF.
    val includeAiChoice = if (aiState is ReportAiState.Ready) includeAi else null
    ProvidePreferenceTheme {
        // The fixed palette of this screen, so the material parts (progress, check box, text buttons) read on the glass.
        MaterialTheme(colorScheme = ReportGlass.colorScheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes) {
            GlassBackground {
                Scaffold(
                    containerColor = Color.Transparent,
                    contentColor = ReportGlass.text,
                    topBar = {
                        GlassTopBar(
                            onBack = onBack,
                            pdfState = pdfState,
                            pdfEnabled = ready && pdfState != PdfExportState.Writing,
                            onExportPdf = onExportPdf,
                        )
                    },
                ) { padding ->
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                        contentPadding = PaddingValues(
                            start = AapsSpacing.extraLarge,
                            end = AapsSpacing.extraLarge,
                            top = AapsSpacing.small,
                            bottom = AapsSpacing.xxLarge,
                        ),
                        verticalArrangement = Arrangement.spacedBy(AapsSpacing.large),
                    ) {
                        item { PeriodSelector(selected = state.period, onSelect = onSelect) }
                        if (pdfState != null && (pdfState != PdfExportState.Idle || includeAiChoice != null)) {
                            item { PdfOptions(pdfState = pdfState, includeAi = includeAiChoice, onIncludeAi = onIncludeAi) }
                        }
                        when (val content = state.content) {
                            is ReportContent.Loading -> item { LoadingCard(content) }
                            ReportContent.Failed     -> item { ErrorCard(onRetry = onRetry) }
                            is ReportContent.Ready   -> reportItems(content.report, content.generatedAtMs, format) {
                                // The box is offered only when the report has cycle or condition numbers to send.
                                val conditionsAvailable = content.report.cycle != null || content.report.conditions != null
                                AiSection(
                                    state = aiState,
                                    format = format,
                                    onRequest = onRequestAi,
                                    includeConditions = includeConditions.takeIf { conditionsAvailable },
                                    onIncludeConditions = onIncludeConditions,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The back button in a glass circle, the title, and the "PDF" pill on the right when this platform can make a PDF. */
@Composable
private fun GlassTopBar(onBack: () -> Unit, pdfState: PdfExportState?, pdfEnabled: Boolean, onExportPdf: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(horizontal = AapsSpacing.extraLarge, vertical = AapsSpacing.medium),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium + AapsSpacing.small),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .size(ReportGlass.buttonSize)
                .aapsGlass(ReportGlass.tokens, ReportGlass.pillRadius, fill = SolidColor(ReportGlass.buttonFill), edge = ReportGlass.buttonBorder, shadow = false),
        ) {
            Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(CoreUiStrings.back), tint = ReportGlass.text)
        }
        Text(
            text = stringResource(ApsStrings.aimi_report_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = ReportGlass.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (pdfState != null) PdfButton(writing = pdfState == PdfExportState.Writing, enabled = pdfEnabled, onClick = onExportPdf)
    }
}

/** The "PDF" pill. While the file is written it shows a small progress circle in place of its icon. */
@Composable
private fun PdfButton(writing: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .heightIn(min = ReportGlass.buttonSize)
            .alpha(if (enabled || writing) 1f else DISABLED_ALPHA)
            .aapsGlass(ReportGlass.tokens, ReportGlass.pillRadius, fill = SolidColor(ReportGlass.pdfFill), edge = ReportGlass.pdfBorder)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = AapsSpacing.large + AapsSpacing.extraSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
    ) {
        if (writing) {
            CircularProgressIndicator(modifier = Modifier.size(AapsSpacing.extraLarge), color = ReportGlass.text, strokeWidth = AapsSpacing.extraSmall)
        } else {
            // The icon names the action for a screen reader; the short "PDF" is what people see.
            Icon(
                imageVector = Icons.Filled.PictureAsPdf,
                contentDescription = stringResource(ApsStrings.aimi_report_pdf_export),
                tint = ReportGlass.text,
                modifier = Modifier.size(AapsSpacing.extraLarge + AapsSpacing.extraSmall),
            )
        }
        Text(stringResource(ApsStrings.aimi_report_pdf_button), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = ReportGlass.text)
    }
}

/**
 * The PDF feedback and choice, in a small glass row under the period: the progress while the file is written, a
 * visible message when it failed, and the "Include the AI interpretation" box.
 *
 * @param includeAi the state of the box, or null to show no box
 */
@Composable
private fun PdfOptions(pdfState: PdfExportState, includeAi: Boolean?, onIncludeAi: (Boolean) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .aapsGlass(ReportGlass.tokens, ReportGlass.tileRadius, fill = ReportGlass.tileFill, edge = ReportGlass.tileBorder)
            .padding(horizontal = AapsSpacing.large, vertical = AapsSpacing.small),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.extraSmall),
    ) {
        if (pdfState == PdfExportState.Writing) {
            Row(modifier = Modifier.padding(vertical = AapsSpacing.small), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(modifier = Modifier.size(AapsSpacing.extraLarge), color = ReportGlass.text, strokeWidth = AapsSpacing.extraSmall)
                Spacer(modifier = Modifier.width(AapsSpacing.medium))
                Text(stringResource(ApsStrings.aimi_report_pdf_writing), style = MaterialTheme.typography.bodyMedium, color = ReportGlass.textBody)
            }
        }
        if (includeAi != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = includeAi, onCheckedChange = onIncludeAi)
                Text(stringResource(ApsStrings.aimi_report_pdf_include_ai), style = MaterialTheme.typography.bodyMedium, color = ReportGlass.textBody)
            }
        }
        if (pdfState == PdfExportState.Failed) {
            Text(
                text = stringResource(ApsStrings.aimi_report_pdf_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = ReportGlass.alertText,
                modifier = Modifier.padding(vertical = AapsSpacing.small),
            )
        }
    }
}

/** One floating glass pill, one segment per period; the chosen one is white with dark text. */
@Composable
private fun PeriodSelector(selected: ReportPeriod, onSelect: (ReportPeriod) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .aapsGlass(ReportGlass.tokens, ReportGlass.pillRadius, fill = SolidColor(ReportGlass.selectorFill), edge = ReportGlass.selectorBorder)
            .padding(AapsSpacing.extraSmall + AapsSpacing.extraSmall / 2)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.extraSmall),
    ) {
        ReportPeriod.entries.forEach { period ->
            val chosen = period == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = ReportGlass.segmentHeight)
                    .clip(CircleShape)
                    .background(if (chosen) ReportGlass.selectedFill else Color.Transparent)
                    .selectable(selected = chosen, role = Role.Tab, onClick = { onSelect(period) }),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(ReportTexts.period(period)),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (chosen) ReportGlass.selectedText else ReportGlass.textNote,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    modifier = Modifier.padding(horizontal = AapsSpacing.extraSmall),
                )
            }
        }
    }
}

@Composable
private fun LoadingCard(loading: ReportContent.Loading) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_loading)
        if (loading.total > 0) {
            LinearProgressIndicator(
                progress = { loading.done.toFloat() / loading.total },
                modifier = Modifier.fillMaxWidth(),
            )
            Body(stringResource(ApsStrings.aimi_report_loading_progress, (loading.done + 1).coerceAtMost(loading.total), loading.total))
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Note(stringResource(ApsStrings.aimi_report_loading_note))
    }
}

@Composable
private fun ErrorCard(onRetry: () -> Unit) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_error, warning = true)
        TextButton(onClick = onRetry) { Text(stringResource(ApsStrings.aimi_report_retry)) }
    }
}

/** @param aiSection the AI card, put after the facts and before the words explained, apart from the facts. */
private fun LazyListScope.reportItems(report: AimiReport, generatedAtMs: Long, format: ReportFormat, aiSection: @Composable () -> Unit) {
    if (report.cgmCoverage < LOW_COVERAGE) item { LowCoverageWarning() }
    val glucose = report.glucose
    item { GlucoseSection(report, glucose, format) }
    if (glucose != null) {
        item { KpiTiles(glucose, report.previousGlucose, format) }
        item { AgpSection(glucose, format) }
        item { HypoRiskSection(glucose, format) }
    }
    item { InsulinSection(report.insulin) }
    item { EventsSection(report.episodes, report.daysWithCgm) }
    item { HighlightsSection(report, format) }
    report.health?.let { health -> item { HealthSection(health, format) } }
    report.ml?.let { ml -> item { MlSection(ml, report, format) } }
    item { MealsSection(report) }
    item { BodySection(report, format) }
    report.cycle?.let { cycle -> item { CycleSection(cycle, report, format) } }
    report.conditions?.let { conditions -> item { ConditionsSection(conditions, report, format) } }
    item { aiSection() }
    item { LegendSection(format, withCycle = report.cycle != null) }
    item { FooterSection(report, generatedAtMs, format) }
}

@Composable
private fun LowCoverageWarning() {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_low_coverage_title, warning = true)
        Body(stringResource(ApsStrings.aimi_report_low_coverage_warning))
    }
}

/**
 * The glucose result: the period under the title, ONE large number (the time in range) with its consensus target in a
 * pill, the bar of the five ranges, and one row per range with its consensus target next to it.
 */
@Composable
private fun GlucoseSection(report: AimiReport, glucose: GlucoseSummary?, format: ReportFormat) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_section_glucose)
        Note(stringResource(ApsStrings.aimi_report_dates, format.date(report.firstDay), format.date(report.lastDay)))
        Note(stringResource(ApsStrings.aimi_report_cgm_coverage, report.cgmCoverage * 100.0))
        Note(stringResource(ApsStrings.aimi_report_valid_days, report.validDays, report.period.days))
        Note(stringResource(ApsStrings.aimi_report_units_note, format.glucoseUnit))
        if (glucose == null) {
            Body(stringResource(ApsStrings.aimi_report_no_glucose))
            return@GlassCard
        }
        val previous = report.previousGlucose
        val inRange = glucose.bandPercent[GlucoseBand.IN_RANGE] ?: 0.0
        Spacer(modifier = Modifier.height(AapsSpacing.small))
        Row(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium + AapsSpacing.small)) {
            Text(
                text = stringResource(ApsStrings.aimi_report_percent, inRange),
                style = MaterialTheme.typography.displayLarge,
                fontWeight = FontWeight.ExtraBold,
                color = ReportGlass.text,
                maxLines = 1,
                modifier = Modifier.alignByBaseline(),
            )
            Text(
                text = stringResource(ApsStrings.aimi_report_hero_tir_caption),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = ReportGlass.textNote,
                modifier = Modifier
                    .alignByBaseline()
                    .weight(1f),
            )
        }
        // Time in range is the main figure: it carries the change against the period before.
        changeText(inRange, previous?.bandPercent?.get(GlucoseBand.IN_RANGE), SAME_POINTS) { stringResource(ApsStrings.aimi_report_points, it) }
            ?.let { Faint(it) }
        val met = ReportRules.meetsInRangeTarget(inRange)
        GlassPill(
            text = stringResource(ApsStrings.aimi_report_consensus_tir, ReportRules.TARGET_IN_RANGE_MIN_PERCENT),
            fill = if (met) ReportGlass.goodFill else ReportGlass.warnFill,
            borderColor = if (met) ReportGlass.goodBorder else ReportGlass.warnBorder,
            textColor = if (met) ReportGlass.goodText else ReportGlass.warnText,
            icon = if (met) Icons.Filled.Check else null,
        )
        Spacer(modifier = Modifier.height(AapsSpacing.small))
        val lowToHigh = ReportRules.BANDS_HIGH_TO_LOW.asReversed()
        ReportStackedBar(
            values = lowToHigh.map { glucose.bandPercent[it] ?: 0.0 },
            colors = lowToHigh.map { ReportGlass.band(it) },
            description = stringResource(ApsStrings.aimi_report_tir_title),
        )
        Spacer(modifier = Modifier.height(AapsSpacing.extraSmall))
        ReportRules.BANDS_HIGH_TO_LOW.forEach { band ->
            ZoneRow(
                label = stringResource(ReportTexts.band(band, format)),
                // The target of the time in range is in the pill above.
                target = if (band == GlucoseBand.IN_RANGE) null else stringResource(ReportTexts.consensusTarget(band)),
                value = stringResource(ApsStrings.aimi_report_percent, glucose.bandPercent[band] ?: 0.0),
                dot = ReportGlass.band(band),
            )
        }
        ValueRow(
            label = stringResource(ApsStrings.aimi_report_time_below),
            value = stringResource(ApsStrings.aimi_report_percent, glucose.belowPercent),
            detail = changeText(glucose.belowPercent, previous?.belowPercent, SAME_POINTS) { stringResource(ApsStrings.aimi_report_points, it) },
        )
    }
}

/** One range: its color, its name, its consensus target in small text, and its share of the time. */
@Composable
private fun ZoneRow(label: String, target: String?, value: String, dot: Color) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Dot(dot)
        Spacer(modifier = Modifier.width(AapsSpacing.medium))
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = ReportGlass.textBody)
            target?.let { Faint(it) }
        }
        Spacer(modifier = Modifier.width(AapsSpacing.medium))
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = ReportGlass.text)
    }
}

/** The mean, the GMI, the CV and the LBGI, each in a tile with what it means and the change against the period before. */
@Composable
private fun KpiTiles(glucose: GlucoseSummary, previous: GlucoseSummary?, format: ReportFormat) {
    @Composable
    fun points(value: Double, before: Double?): String? = changeText(value, before, SAME_POINTS) { stringResource(ApsStrings.aimi_report_points, it) }
    Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
        TileRow(
            first = {
                KpiTile(
                    label = stringResource(ApsStrings.aimi_report_mean),
                    value = format.glucoseWithUnit(glucose.meanMgdl),
                    note = format.otherGlucose?.let { other -> stringResource(ApsStrings.aimi_report_mean_other_unit, other(glucose.meanMgdl), format.otherGlucoseUnit) },
                    change = changeText(glucose.meanMgdl, previous?.meanMgdl, SAME_MGDL) { format.glucoseWithUnit(it) },
                    modifier = it,
                )
            },
            second = {
                KpiTile(
                    label = stringResource(ApsStrings.aimi_report_gmi),
                    value = stringResource(ApsStrings.aimi_report_percent, glucose.gmiPercent),
                    note = stringResource(ApsStrings.aimi_report_gmi_note),
                    change = points(glucose.gmiPercent, previous?.gmiPercent),
                    modifier = it,
                )
            },
        )
        TileRow(
            first = {
                KpiTile(
                    label = stringResource(ApsStrings.aimi_report_cv),
                    value = stringResource(ApsStrings.aimi_report_percent, glucose.coefficientOfVariation),
                    note = stringResource(ReportTexts.cvNote(glucose.coefficientOfVariation)),
                    change = points(glucose.coefficientOfVariation, previous?.coefficientOfVariation),
                    modifier = it,
                )
            },
            second = {
                KpiTile(
                    label = stringResource(ApsStrings.aimi_report_lbgi),
                    value = stringResource(ApsStrings.aimi_report_decimal, glucose.lbgi),
                    note = stringResource(ReportTexts.lbgiNote(glucose.lbgi)),
                    change = null,
                    modifier = it,
                )
            },
        )
    }
}

/** Two tiles side by side, as high as the higher one. */
@Composable
private fun TileRow(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium),
    ) {
        first(
            Modifier
                .weight(1f)
                .fillMaxHeight()
        )
        second(
            Modifier
                .weight(1f)
                .fillMaxHeight()
        )
    }
}

@Composable
private fun KpiTile(label: String, value: String, note: String?, change: String?, modifier: Modifier) {
    GlassTile(modifier = modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = ReportGlass.textLabel)
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = ReportGlass.text)
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = ReportGlass.textNote) }
        change?.let { Faint(it) }
    }
}

/** The change against the period before, or null when there is no period before to compare with. */
@Composable
private fun changeText(current: Double, previous: Double?, same: Double, size: @Composable (Double) -> String): String? {
    if (previous == null) return null
    val size = abs(current - previous)
    return when (ReportRules.change(current, previous, same)) {
        ReportChange.SAME -> stringResource(ApsStrings.aimi_report_change_same)
        ReportChange.MORE -> stringResource(ApsStrings.aimi_report_change_more, size(size))
        ReportChange.LESS -> stringResource(ApsStrings.aimi_report_change_less, size(size))
    }
}

/** The AGP, with a legend that matches the drawing: the bands, the median and the two dashed target lines. */
@Composable
private fun AgpSection(glucose: GlucoseSummary, format: ReportFormat) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_agp_title)
        Note(stringResource(ApsStrings.aimi_report_agp_description))
        ReportAgpChart(glucose.hourly, format)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AapsSpacing.large),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.extraSmall),
        ) {
            LegendSwatch(stringResource(ApsStrings.aimi_report_agp_median), ReportGlass.agpMedian)
            LegendSwatch(stringResource(ApsStrings.aimi_report_agp_p25_p75), ReportGlass.agpNarrowBand)
            LegendSwatch(stringResource(ApsStrings.aimi_report_agp_p10_p90), ReportGlass.agpWideBand)
        }
        LegendDash(stringResource(ApsStrings.aimi_report_pdf_agp_target_high, format.glucoseWithUnit(ReportRules.HIGH_MGDL)), ReportGlass.high)
        LegendDash(stringResource(ApsStrings.aimi_report_pdf_agp_target_low, format.glucoseWithUnit(ReportRules.LOW_MGDL)), ReportGlass.low)
    }
}

/** The hourly hypo risk, with its highest hour as a red alert pill. */
@Composable
private fun HypoRiskSection(glucose: GlucoseSummary, format: ReportFormat) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_section_hypo_risk)
        Note(stringResource(ApsStrings.aimi_report_hypo_risk_description, format.glucoseWithUnit(EpisodeDetector.HYPO_MGDL)))
        val highest = ReportHighlights.hypoRiskPeak(glucose)
        if (highest == null) {
            Body(stringResource(ApsStrings.aimi_report_hypo_risk_none))
        } else {
            ReportHypoRiskChart(glucose.hourly, format)
            if (ReportGeometry.hoursWithoutData(glucose.hourly).isNotEmpty()) {
                Note(stringResource(ApsStrings.aimi_report_hypo_risk_no_data))
            }
            Spacer(modifier = Modifier.height(AapsSpacing.extraSmall))
            GlassPill(
                text = stringResource(
                    ApsStrings.aimi_report_hypo_risk_highest,
                    stringResource(ApsStrings.aimi_report_percent, highest.belowPercent),
                    stringResource(ReportTexts.hour(highest.hour)),
                ),
                fill = ReportGlass.alertFill,
                borderColor = ReportGlass.alertBorder,
                textColor = ReportGlass.alertText,
                icon = Icons.Filled.Warning,
            )
        }
    }
}

@Composable
private fun HighlightsSection(report: AimiReport, format: ReportFormat) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_section_highlights)
        Note(stringResource(ApsStrings.aimi_report_highlights_intro))
        if (report.highlights.isEmpty()) {
            Body(stringResource(ApsStrings.aimi_report_highlights_none))
        } else {
            val hours = (0 until ReportGeometry.HOURS).map { stringResource(ReportTexts.hour(it)) }
            report.highlights.forEach { highlight ->
                Body(reportString(ReportTexts.highlight(highlight, format) { hours[it] }))
            }
        }
    }
}

@Composable
private fun EventsSection(episodes: DayEpisodes, daysWithCgm: Int) {
    // Events are only seen on days with sensor data, so the rate is per week of such days. No days, no rate.
    @Composable
    fun countText(count: Int): String =
        if (daysWithCgm > 0) stringResource(ApsStrings.aimi_report_count_per_week, count, count * DAYS_PER_WEEK / daysWithCgm)
        else stringResource(ApsStrings.aimi_report_count, count)
    GlassCard {
        CardTitle(ApsStrings.aimi_report_section_events)
        ValueRow(stringResource(ApsStrings.aimi_report_events_hypos), countText(episodes.hypos.size))
        ValueRow(stringResource(ApsStrings.aimi_report_events_severe_hypos), countText(episodes.hypos.count { it.severe }))
        ValueRow(stringResource(ApsStrings.aimi_report_events_hypers), countText(episodes.hypers.size))
        ValueRow(stringResource(ApsStrings.aimi_report_events_rises), countText(episodes.rises.size))
        ValueRow(stringResource(ApsStrings.aimi_report_events_rebounds), countText(episodes.hypos.count { it.rebound }))
        ValueRow(stringResource(ApsStrings.aimi_report_events_slow_recoveries), countText(episodes.hypos.count { it.slowRecovery }))
    }
}

@Composable
private fun InsulinSection(insulin: ReportInsulin?) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_section_insulin)
        if (insulin == null) {
            Body(stringResource(ApsStrings.aimi_report_insulin_none))
            return@GlassCard
        }
        Note(stringResource(ApsStrings.aimi_report_insulin_days, insulin.days))
        ReportStackedBar(
            values = listOf(insulin.basalPerDay, insulin.smbPerDay, insulin.userBolusPerDay, insulin.extendedPerDay),
            colors = listOf(ReportGlass.basal, ReportGlass.smb, ReportGlass.userBolus, ReportGlass.extendedBolus),
            description = stringResource(ApsStrings.aimi_report_insulin_total),
        )
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_total), stringResource(ApsStrings.aimi_report_units, insulin.pumpTotalPerDay))
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_basal), stringResource(ApsStrings.aimi_report_units, insulin.basalPerDay), dot = ReportGlass.basal)
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_profile_basal), stringResource(ApsStrings.aimi_report_units, insulin.profileBasalPerDay), indent = true)
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_smb), stringResource(ApsStrings.aimi_report_units, insulin.smbPerDay), dot = ReportGlass.smb)
        insulin.prebolusPerDay?.let { prebolus ->
            ValueRow(stringResource(ApsStrings.aimi_report_insulin_prebolus), stringResource(ApsStrings.aimi_report_units, prebolus), indent = true)
        }
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_user_bolus), stringResource(ApsStrings.aimi_report_units, insulin.userBolusPerDay), dot = ReportGlass.userBolus)
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_extended), stringResource(ApsStrings.aimi_report_units, insulin.extendedPerDay), dot = ReportGlass.extendedBolus)
        if (insulin.basalInsulinPerDay > 0.0) {
            ValueRow(stringResource(ApsStrings.aimi_report_insulin_long_acting), stringResource(ApsStrings.aimi_report_units, insulin.basalInsulinPerDay))
        }
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_zero_basal), stringResource(ApsStrings.aimi_report_percent, insulin.zeroBasalShare * 100.0))
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_high_temp), stringResource(ApsStrings.aimi_report_percent, insulin.highTempShare * 100.0))
    }
}

@Composable
private fun HealthSection(health: ReportHealth, format: ReportFormat) {
    GlassCard {
        if (health.problems.isEmpty()) {
            CardTitle(ApsStrings.aimi_report_section_health)
            Body(stringResource(ApsStrings.aimi_report_health_ok, health.days))
            return@GlassCard
        }
        CardTitle(ApsStrings.aimi_report_section_health, warning = true)
        Body(stringResource(ApsStrings.aimi_report_health_problems, health.days, health.ticks))
        health.problems.forEach { problem ->
            Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.extraSmall)) {
                ReportTexts.healthKind(problem.kind)?.let { Text(stringResource(it), style = MaterialTheme.typography.titleSmall, color = ReportGlass.text) }
                val first = format.date(problem.firstDay)
                val last = format.date(problem.lastDay)
                val counts = if (ReportTexts.isCountOnly(problem.kind) || health.ticks <= 0) {
                    stringResource(ApsStrings.aimi_report_health_count, problem.count, problem.days, first, last)
                } else {
                    stringResource(ApsStrings.aimi_report_health_count_share, problem.count, problem.count * 100.0 / health.ticks, problem.days, first, last)
                }
                Note(counts)
            }
        }
    }
}

@Composable
private fun MlSection(ml: ReportMl, report: AimiReport, format: ReportFormat) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_section_ml)
        ValueRow(stringResource(ApsStrings.aimi_report_ml_runs), stringResource(ApsStrings.aimi_report_count, ml.runs))
        ml.runsKnownFromMs?.takeIf { it > format.dayStartMs(report.firstDay) }?.let { from ->
            Note(stringResource(ApsStrings.aimi_report_ml_runs_known_from, format.dateTime(from)))
        }
        val withoutModel = ml.runsWithoutModel.values.sum()
        ValueRow(stringResource(ApsStrings.aimi_report_ml_without_model), stringResource(ApsStrings.aimi_report_count, withoutModel))
        if (withoutModel > 0) {
            ml.reasons.forEach { (reason, count) ->
                Note(stringResource(ApsStrings.aimi_report_ml_reason, stringResource(ReportTexts.mlReason(reason)), count))
            }
            Note(stringResource(ApsStrings.aimi_report_ml_without_model_note))
        }
        ValueRow(stringResource(ApsStrings.aimi_report_ml_errors), stringResource(ApsStrings.aimi_report_count, ml.errorRuns))
        ValueRow(stringResource(ApsStrings.aimi_report_ml_models_added), stringResource(ApsStrings.aimi_report_count, ml.modelsAdded))
        if (ml.activeModels.isEmpty()) {
            Body(stringResource(ApsStrings.aimi_report_ml_no_active))
        } else {
            ml.activeModels.forEach { model ->
                val since = model.activeSinceMs
                Body(
                    if (since != null) stringResource(ApsStrings.aimi_report_ml_active, model.hostId, model.modelId, format.dateTime(since))
                    else stringResource(ApsStrings.aimi_report_ml_active_no_date, model.hostId, model.modelId)
                )
            }
        }
    }
}

@Composable
private fun MealsSection(report: AimiReport) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_section_meals)
        if (report.announcementsComplete) {
            // Rises on the way out of a hypo are left out, as in the reading aids: rescue carbs are rarely logged.
            val rises = report.episodes.rises.filterNot { it.afterHypo }
            fun count(kind: RiseEpisode.Announcement): Int = rises.count { it.announcement == kind }
            ValueRow(stringResource(ApsStrings.aimi_report_meals_rises), stringResource(ApsStrings.aimi_report_count, rises.size))
            ValueRow(stringResource(ApsStrings.aimi_report_meals_on_time), stringResource(ApsStrings.aimi_report_count, count(RiseEpisode.Announcement.ON_TIME)), indent = true)
            ValueRow(stringResource(ApsStrings.aimi_report_meals_late), stringResource(ApsStrings.aimi_report_count, count(RiseEpisode.Announcement.LATE)), indent = true)
            ValueRow(stringResource(ApsStrings.aimi_report_meals_none), stringResource(ApsStrings.aimi_report_count, count(RiseEpisode.Announcement.NONE)), indent = true)
        } else {
            Body(stringResource(ApsStrings.aimi_report_meals_not_complete))
        }
        report.carbsPerDay?.let { carbs ->
            ValueRow(stringResource(ApsStrings.aimi_report_meals_carbs), stringResource(ApsStrings.aimi_report_grams, carbs))
        }
    }
}

/** "Lifestyle and body": steps, sleep, declared stress and heart rate, each with the data it rests on. */
@Composable
private fun BodySection(report: AimiReport, format: ReportFormat) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_section_body)
        val groups = ReportTexts.bodyGroups(report.body, format)
        if (groups.isEmpty()) {
            Body(stringResource(ApsStrings.aimi_report_body_none))
            return@GlassCard
        }
        Note(stringResource(ApsStrings.aimi_report_body_intro))
        groups.forEach { GroupBlock(it) }
    }
}

/**
 * "Woman cycle": the days behind it, one group per phase with what WCycle applied, then the cycles side by side. Read
 * only: nothing here changes WCycle.
 */
@Composable
private fun CycleSection(cycle: ReportCycle, report: AimiReport, format: ReportFormat) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_section_cycle)
        Note(reportString(ReportTexts.cycleIntro()))
        ReportTexts.cycleOverview(cycle, report.period.days).forEach { GroupLine(it) }
        ReportTexts.cyclePhaseGroups(cycle, format).forEach { GroupBlock(it) }
        Faint(reportString(ReportTexts.cycleAppliedNote))
        GroupBlock(ReportTexts.cycleComparison(cycle))
    }
}

/** "Inflammatory and other conditions": what is set now, then one group per recorded status, then declared illness. */
@Composable
private fun ConditionsSection(conditions: ReportConditions, report: AimiReport, format: ReportFormat) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_section_conditions)
        Note(reportString(ReportTexts.conditionsIntro()))
        GroupBlock(ReportTexts.conditionsDeclared(conditions))
        ReportTexts.conditionGroups(conditions, format, report.period.days).forEach { GroupBlock(it) }
    }
}

/** A subtitle and its lines, as the body, cycle and condition sections draw them. */
@Composable
private fun GroupBlock(group: ReportBodyGroup) {
    SubTitle(reportString(group.title))
    group.lines.forEach { GroupLine(it) }
}

@Composable
private fun GroupLine(line: ReportBodyLine) {
    when (line) {
        is ReportBodyLine.Row      -> ValueRow(reportString(line.label), reportString(line.value))
        is ReportBodyLine.Coverage -> Faint(reportString(line.text))
        is ReportBodyLine.Text     -> Body(reportString(line.text))
        is ReportBodyLine.Table    -> GroupTable(line)
    }
}

/** A small table: the first column is wider, the other columns share the rest; values are aligned to the end. */
@Composable
private fun GroupTable(table: ReportBodyLine.Table) {
    @Composable
    fun TableRow(cells: List<TextRef>, header: Boolean) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            cells.forEachIndexed { index, cell ->
                Text(
                    text = reportString(cell),
                    style = if (header) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall,
                    fontWeight = if (header || index == 0) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (header) ReportGlass.textNote else ReportGlass.textBody,
                    textAlign = if (index == 0) TextAlign.Start else TextAlign.End,
                    modifier = Modifier.weight(if (index == 0) TABLE_FIRST_COLUMN_WEIGHT else 1f),
                )
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.extraSmall)) {
        TableRow(table.header, header = true)
        table.rows.forEach { TableRow(it, header = false) }
    }
}

@Composable
private fun LegendSection(format: ReportFormat, withCycle: Boolean) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_section_legend)
        ReportTexts.legend(format, withCycle).forEach { Note(stringResource(it)) }
    }
}

@Composable
private fun FooterSection(report: AimiReport, generatedAtMs: Long, format: ReportFormat) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AapsSpacing.small),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
    ) {
        Note(stringResource(ApsStrings.aimi_report_footer_period, format.date(report.firstDay), format.date(report.lastDay), report.period.days))
        Note(stringResource(ApsStrings.aimi_report_footer_generated, format.dateTime(generatedAtMs)))
        Text(
            text = stringResource(ApsStrings.aimi_report_footer_disclaimer),
            style = MaterialTheme.typography.bodyMedium,
            color = ReportGlass.textBody,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * The AI interpretation, in its own card. Its badge says that an AI wrote it, with the provider, the model and the
 * date, and an amber box says it is not medical advice, so it is never read as one of the facts above. Nothing is sent
 * before the user presses the button.
 *
 * @param includeConditions the state of the box "include cycle and inflammatory disease data", or null when the report
 * has no such data: the box is then not shown
 */
@Composable
private fun AiSection(
    state: ReportAiState,
    format: ReportFormat,
    onRequest: () -> Unit,
    includeConditions: Boolean?,
    onIncludeConditions: (Boolean) -> Unit,
) {
    GlassCard {
        CardTitle(ApsStrings.aimi_report_ai_title)
        when (state) {
            ReportAiState.Off       -> Note(stringResource(ApsStrings.aimi_report_ai_off))
            ReportAiState.Idle      -> {
                Note(stringResource(ApsStrings.aimi_report_ai_intro))
                includeConditions?.let { IncludeConditionsBox(it, onIncludeConditions) }
                GlassButton(text = stringResource(ApsStrings.aimi_report_ai_button), onClick = onRequest)
            }

            ReportAiState.Running   -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Note(stringResource(ApsStrings.aimi_report_ai_running))
            }

            is ReportAiState.Ready  -> {
                AiInterpretation(state.result, format)
                if (includeConditions != null || state.result.conditionsIncluded) {
                    Faint(stringResource(ReportAiTexts.conditionsLine(state.result.conditionsIncluded)))
                }
            }

            is ReportAiState.Hidden -> {
                Note(stringResource(ReportAiTexts.hidden(state.issues)))
                includeConditions?.let { IncludeConditionsBox(it, onIncludeConditions) }
                TextButton(onClick = onRequest) { Text(stringResource(ApsStrings.aimi_report_ai_retry)) }
            }

            is ReportAiState.Failed -> {
                Note(stringResource(ReportAiTexts.failed(state.kind)))
                includeConditions?.let { IncludeConditionsBox(it, onIncludeConditions) }
                TextButton(onClick = onRequest) { Text(stringResource(ApsStrings.aimi_report_ai_retry)) }
            }
        }
    }
}

/** The separate choice to send the cycle and condition numbers to the AI too. Off unless the person ticks it. */
@Composable
private fun IncludeConditionsBox(checked: Boolean, onChange: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.extraSmall)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = checked, onCheckedChange = onChange)
            Text(stringResource(ApsStrings.aimi_report_ai_include_conditions), style = MaterialTheme.typography.bodyMedium, color = ReportGlass.textBody)
        }
        Faint(stringResource(ApsStrings.aimi_report_ai_include_conditions_note))
    }
}

@Composable
private fun ColumnScope.AiInterpretation(result: ReportAiResult, format: ReportFormat) {
    val ai = result.interpretation
    GlassPill(
        text = stringResource(ReportAiTexts.badge(result, stringResource(ReportAiTexts.language(result.language)), format.dateTime)),
        fill = ReportGlass.buttonFill,
        borderColor = ReportGlass.buttonBorder,
        textColor = ReportGlass.textBody,
        icon = Icons.Filled.AutoAwesome,
    )
    Text(
        text = stringResource(ApsStrings.aimi_report_ai_not_advice),
        style = MaterialTheme.typography.bodySmall,
        color = ReportGlass.warnText,
        modifier = Modifier
            .fillMaxWidth()
            .aapsGlass(ReportGlass.tokens, ReportGlass.boxRadius, fill = SolidColor(ReportGlass.warnFill), edge = ReportGlass.warnBorder, shadow = false)
            .padding(horizontal = AapsSpacing.large, vertical = AapsSpacing.medium),
    )
    SubTitle(ApsStrings.aimi_report_ai_summary)
    Body(ai.summary)
    if (ai.causes.isNotEmpty()) {
        SubTitle(ApsStrings.aimi_report_ai_causes)
        ai.causes.forEach { cause ->
            AiItem(cause.text)
            AiReference(cause, format)
        }
    }
    if (ai.discussionPoints.isNotEmpty()) {
        SubTitle(ApsStrings.aimi_report_ai_discussion)
        ai.discussionPoints.forEach { AiItem(it) }
    }
    if (ai.questionsForDoctor.isNotEmpty()) {
        SubTitle(ApsStrings.aimi_report_ai_questions)
        ai.questionsForDoctor.forEachIndexed { i, question -> AiNumberedItem(i + 1, question) }
    }
}

/**
 * The number a cause rests on, in a small violet pill under it: "Ref.: time below 70 mg/dL - 3.7 %". The path of the
 * AI input is never shown; a path with no label shows only the value.
 */
@Composable
private fun AiReference(cause: ReportAiCause, format: ReportFormat) {
    val label = ReportAiTexts.referenceLabel(cause.evidencePath, format)?.let { reportString(it) }
    val value = stringResource(ReportAiTexts.referenceValue(cause.evidencePath, cause.evidenceValue, format))
    Row {
        Spacer(modifier = Modifier.width(AapsSpacing.small + AapsSpacing.large))
        Text(
            text = stringResource(ReportAiTexts.reference(cause.evidencePath, label, value)),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = ReportGlass.refText,
            modifier = Modifier
                .aapsGlass(ReportGlass.tokens, ReportGlass.refRadius, fill = SolidColor(ReportGlass.refFill), edge = ReportGlass.refBorder, shadow = false)
                .padding(horizontal = AapsSpacing.medium, vertical = AapsSpacing.extraSmall),
        )
    }
}

/** One question for the doctor, with its [number] in a small glass circle in front. */
@Composable
private fun AiNumberedItem(number: Int, text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .size(ReportGlass.numberSize)
                .aapsGlass(ReportGlass.tokens, ReportGlass.pillRadius, fill = SolidColor(ReportGlass.buttonFill), edge = ReportGlass.buttonBorder, shadow = false),
            contentAlignment = Alignment.Center,
        ) {
            // A plain number, the same in every language.
            Text(number.toString(), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = ReportGlass.text)
        }
        Spacer(modifier = Modifier.width(AapsSpacing.medium))
        Body(text)
    }
}

/** One item of an AI list, with a small dot in front. */
@Composable
private fun AiItem(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .padding(top = AapsSpacing.medium)
                .size(AapsSpacing.small)
                .background(ReportGlass.textNote, CircleShape)
        )
        Spacer(modifier = Modifier.width(AapsSpacing.medium))
        Body(text)
    }
}

/** A violet glass pill button, for an action inside a card. */
@Composable
private fun GlassButton(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = ReportGlass.buttonSize)
            .aapsGlass(ReportGlass.tokens, ReportGlass.pillRadius, fill = SolidColor(ReportGlass.pdfFill), edge = ReportGlass.pdfBorder)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = AapsSpacing.extraLarge),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = ReportGlass.text)
    }
}

/**
 * The title of a card. A [warning] title has a warning icon and the alert color, so a problem stands out without a
 * second card style.
 */
@Composable
private fun CardTitle(title: TextRef, warning: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (warning) {
            Icon(imageVector = Icons.Filled.Warning, contentDescription = null, tint = ReportGlass.warnText)
            Spacer(modifier = Modifier.width(AapsSpacing.medium))
        }
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (warning) ReportGlass.warnText else ReportGlass.text,
        )
    }
}

/** A title inside a card, smaller than the card title. */
@Composable
private fun SubTitle(title: TextRef) = SubTitle(stringResource(title))

/** A title inside a card, already resolved. */
@Composable
private fun SubTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = ReportGlass.text,
        modifier = Modifier.padding(top = AapsSpacing.small),
    )
}

/** A label on the left and its value on the right, with an optional color dot and a smaller line under the value. */
@Composable
private fun ValueRow(label: String, value: String, detail: String? = null, dot: Color? = null, indent: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (indent) Modifier.padding(start = AapsSpacing.extraLarge) else Modifier),
        verticalAlignment = Alignment.Top,
    ) {
        if (dot != null) {
            Dot(dot, Modifier.padding(top = AapsSpacing.small))
            Spacer(modifier = Modifier.width(AapsSpacing.medium))
        }
        Text(label, style = MaterialTheme.typography.bodyMedium, color = ReportGlass.textBody, modifier = Modifier.weight(1f))
        Spacer(modifier = Modifier.width(AapsSpacing.medium))
        Column(horizontalAlignment = Alignment.End) {
            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = ReportGlass.text)
            detail?.let { Faint(it) }
        }
    }
}

@Composable
private fun Dot(color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(AapsSpacing.medium + AapsSpacing.extraSmall)
            .background(color, CircleShape)
    )
}

/** A legend entry with a small square of the color of a band or a line. */
@Composable
private fun LegendSwatch(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(AapsSpacing.medium + AapsSpacing.extraSmall)
                .background(color, MaterialTheme.shapes.extraSmall)
        )
        Spacer(modifier = Modifier.width(AapsSpacing.small))
        Text(label, style = MaterialTheme.typography.labelSmall, color = ReportGlass.textNote)
    }
}

/** A legend entry with a short dashed line, drawn as the target lines of the AGP are. */
@Composable
private fun LegendDash(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(
            modifier = Modifier
                .width(AapsSpacing.xxLarge)
                .height(AapsSpacing.medium)
        ) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(AapsSpacing.medium.toPx(), AapsSpacing.small.toPx()))
            drawLine(color, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), strokeWidth = AapsSpacing.chartLineStroke.toPx(), pathEffect = dash)
        }
        Spacer(modifier = Modifier.width(AapsSpacing.small))
        Text(label, style = MaterialTheme.typography.labelSmall, color = ReportGlass.textNote)
    }
}

@Composable
private fun Body(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = ReportGlass.textBody)
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = ReportGlass.textSub)
}

@Composable
private fun Faint(text: String) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = ReportGlass.textFaint)
}

/**
 * The text of [ref], with an argument that is itself a [TextRef] (the name of a phase inside a sentence) resolved first:
 * `stringResource` does not resolve such an argument. Same rule as `ReportTexts.resolve`, for Compose.
 */
@Composable
private fun reportString(ref: TextRef): String {
    val args = ReportTexts.argsOf(ref)
    if (args.none { it is TextRef }) return stringResource(ref)
    val resolved = args.map { if (it is TextRef) reportString(it) else it }
    return stringResource(ReportTexts.replaceArgs(ref, resolved))
}

/** The first column of a small table (the row name) is this many times as wide as a value column. */
private const val TABLE_FIRST_COLUMN_WEIGHT = 1.4f

/** How much a disabled button fades. */
private const val DISABLED_ALPHA = 0.45f
