package app.aaps.plugins.aps.openAPSAIMI.report.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.AapsTopAppBar
import app.aaps.core.ui.compose.preference.ProvidePreferenceTheme
import app.aaps.core.ui.compose.stringResource
import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.core.utils.glucosestats.GlucoseSummary
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.DayEpisodes
import app.aaps.plugins.aps.openAPSAIMI.report.EpisodeDetector
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealth
import app.aaps.plugins.aps.openAPSAIMI.report.ReportInsulin
import app.aaps.plugins.aps.openAPSAIMI.report.ReportMl
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import app.aaps.plugins.aps.openAPSAIMI.report.RiseEpisode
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
 * unit and dates in the phone's format through [format]. Shared code: the same screen runs on Android and iOS.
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
    )
}

/**
 * The report screen without its state holder, so it can be shown in a preview.
 *
 * @param pdfState the PDF button, or null when this platform cannot make a PDF: the button is then not shown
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
) {
    ProvidePreferenceTheme {
        Scaffold(
            topBar = {
                AapsTopAppBar(
                    title = { Text(stringResource(ApsStrings.aimi_report_title)) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(CoreUiStrings.back),
                            )
                        }
                    },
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
                    top = AapsSpacing.medium,
                    bottom = AapsSpacing.medium,
                ),
                verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium),
            ) {
                item { PeriodChips(selected = state.period, onSelect = onSelect) }
                if (pdfState != null) {
                    item {
                        PdfExportRow(
                            ready = state.content is ReportContent.Ready,
                            pdfState = pdfState,
                            onExport = onExportPdf,
                            // The choice exists only when there is a validated AI text to put in the PDF.
                            includeAi = if (aiState is ReportAiState.Ready) includeAi else null,
                            onIncludeAi = onIncludeAi,
                        )
                    }
                }
                when (val content = state.content) {
                    is ReportContent.Loading -> item { LoadingCard(content) }
                    ReportContent.Failed     -> item { ErrorCard(onRetry = onRetry) }
                    is ReportContent.Ready   -> reportItems(content.report, content.generatedAtMs, format) {
                        AiSection(aiState, format, onRequest = onRequestAi)
                    }
                }
            }
        }
    }
}

@Composable
private fun PeriodChips(selected: ReportPeriod, onSelect: (ReportPeriod) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)) {
        ReportPeriod.entries.forEach { period ->
            FilterChip(
                selected = period == selected,
                onClick = { onSelect(period) },
                label = { Text(stringResource(ReportTexts.period(period))) },
            )
        }
    }
}

/**
 * The "Export PDF" button, with the progress while the file is written and a visible message when it failed.
 *
 * @param includeAi the state of the "Include the AI interpretation" box, or null to show no box
 */
@Composable
private fun PdfExportRow(ready: Boolean, pdfState: PdfExportState, onExport: () -> Unit, includeAi: Boolean?, onIncludeAi: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onExport, enabled = ready && pdfState != PdfExportState.Writing) {
                Icon(imageVector = Icons.Filled.PictureAsPdf, contentDescription = null)
                Spacer(modifier = Modifier.width(AapsSpacing.medium))
                Text(stringResource(ApsStrings.aimi_report_pdf_export))
            }
            if (pdfState == PdfExportState.Writing) {
                Spacer(modifier = Modifier.width(AapsSpacing.extraLarge))
                CircularProgressIndicator(modifier = Modifier.size(AapsSpacing.xxLarge))
                Spacer(modifier = Modifier.width(AapsSpacing.medium))
                Text(stringResource(ApsStrings.aimi_report_pdf_writing), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (includeAi != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = includeAi, onCheckedChange = onIncludeAi)
                Text(stringResource(ApsStrings.aimi_report_pdf_include_ai), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (pdfState == PdfExportState.Failed) {
            Text(
                text = stringResource(ApsStrings.aimi_report_pdf_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun LoadingCard(loading: ReportContent.Loading) {
    ReportCard(title = ApsStrings.aimi_report_loading) {
        if (loading.total > 0) {
            LinearProgressIndicator(
                progress = { loading.done.toFloat() / loading.total },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = stringResource(ApsStrings.aimi_report_loading_progress, (loading.done + 1).coerceAtMost(loading.total), loading.total),
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Note(stringResource(ApsStrings.aimi_report_loading_note))
    }
}

@Composable
private fun ErrorCard(onRetry: () -> Unit) {
    ReportCard(title = ApsStrings.aimi_report_error, warning = true) {
        TextButton(onClick = onRetry) { Text(stringResource(ApsStrings.aimi_report_retry)) }
    }
}

/** @param aiSection the AI card, put after the facts and before the words explained, apart from the facts. */
private fun LazyListScope.reportItems(report: AimiReport, generatedAtMs: Long, format: ReportFormat, aiSection: @Composable () -> Unit) {
    item { HeaderSection(report, format) }
    if (report.cgmCoverage < LOW_COVERAGE) item { LowCoverageWarning() }
    val glucose = report.glucose
    if (glucose == null) {
        item { ReportCard(title = ApsStrings.aimi_report_section_glucose) { Text(stringResource(ApsStrings.aimi_report_no_glucose)) } }
    } else {
        item { GlucoseSection(glucose, report.previousGlucose, format) }
        item { AgpSection(glucose, format) }
    }
    item { HighlightsSection(report, format) }
    item { EventsSection(report.episodes, report.daysWithCgm) }
    item { InsulinSection(report.insulin) }
    if (glucose != null) item { HypoRiskSection(glucose, format) }
    report.health?.let { health -> item { HealthSection(health, format) } }
    report.ml?.let { ml -> item { MlSection(ml, report, format) } }
    item { MealsSection(report) }
    item { aiSection() }
    item { LegendSection() }
    item { FooterSection(report, generatedAtMs, format) }
}

@Composable
private fun HeaderSection(report: AimiReport, format: ReportFormat) {
    ReportCard(title = ApsStrings.aimi_report_section_period) {
        Text(
            text = stringResource(ApsStrings.aimi_report_dates, format.date(report.firstDay), format.date(report.lastDay)),
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(stringResource(ApsStrings.aimi_report_cgm_coverage, report.cgmCoverage * 100.0), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(ApsStrings.aimi_report_valid_days, report.validDays, report.period.days), style = MaterialTheme.typography.bodyMedium)
        Note(stringResource(ApsStrings.aimi_report_units_note, format.glucoseUnit))
    }
}

@Composable
private fun LowCoverageWarning() {
    ReportCard(title = ApsStrings.aimi_report_low_coverage_title, warning = true) {
        Text(stringResource(ApsStrings.aimi_report_low_coverage_warning), style = MaterialTheme.typography.bodyMedium)
    }
}

/** The five consensus bands, from the highest to the lowest as the consensus shows them. */
private class BandRow(val band: GlucoseBand, val color: Color, val label: String)

@Composable
private fun bandRows(format: ReportFormat): List<BandRow> {
    val colors = AapsTheme.generalColors
    return ReportRules.BANDS_HIGH_TO_LOW.map { band ->
        val color = when (band) {
            GlucoseBand.VERY_HIGH -> colors.bgVeryHigh
            GlucoseBand.HIGH      -> colors.bgHigh
            GlucoseBand.IN_RANGE  -> colors.bgInRange
            GlucoseBand.LOW       -> colors.bgLow
            GlucoseBand.VERY_LOW  -> colors.bgVeryLow
        }
        BandRow(band, color, stringResource(ReportTexts.band(band, format)))
    }
}

@Composable
private fun GlucoseSection(glucose: GlucoseSummary, previous: GlucoseSummary?, format: ReportFormat) {
    val rows = bandRows(format)
    val lowToHigh = rows.asReversed()
    ReportCard(title = ApsStrings.aimi_report_section_glucose) {
        Text(stringResource(ApsStrings.aimi_report_tir_title), style = MaterialTheme.typography.titleSmall)
        ReportStackedBar(
            values = lowToHigh.map { glucose.bandPercent[it.band] ?: 0.0 },
            colors = lowToHigh.map { it.color },
            description = stringResource(ApsStrings.aimi_report_tir_title),
        )
        rows.forEach { row ->
            val percent = glucose.bandPercent[row.band] ?: 0.0
            ValueRow(
                label = row.label,
                value = stringResource(ApsStrings.aimi_report_percent, percent),
                dot = row.color,
                // Time in range is the main figure: its row carries the change against the period before.
                detail = if (row.band == GlucoseBand.IN_RANGE) {
                    changeText(percent, previous?.bandPercent?.get(GlucoseBand.IN_RANGE), SAME_POINTS) { stringResource(ApsStrings.aimi_report_points, it) }
                } else {
                    null
                },
            )
        }
        ValueRow(
            label = stringResource(ApsStrings.aimi_report_time_below),
            value = stringResource(ApsStrings.aimi_report_percent, glucose.belowPercent),
            detail = changeText(glucose.belowPercent, previous?.belowPercent, SAME_POINTS) { stringResource(ApsStrings.aimi_report_points, it) },
        )
        ValueRow(
            label = stringResource(ApsStrings.aimi_report_mean),
            value = format.glucoseWithUnit(glucose.meanMgdl),
            detail = changeText(glucose.meanMgdl, previous?.meanMgdl, SAME_MGDL) { format.glucoseWithUnit(it) },
        )
        ValueRow(
            label = stringResource(ApsStrings.aimi_report_gmi),
            value = stringResource(ApsStrings.aimi_report_percent, glucose.gmiPercent),
            detail = changeText(glucose.gmiPercent, previous?.gmiPercent, SAME_POINTS) { stringResource(ApsStrings.aimi_report_points, it) },
        )
        ValueRow(
            label = stringResource(ApsStrings.aimi_report_cv),
            value = stringResource(ApsStrings.aimi_report_percent, glucose.coefficientOfVariation),
            detail = changeText(glucose.coefficientOfVariation, previous?.coefficientOfVariation, SAME_POINTS) { stringResource(ApsStrings.aimi_report_points, it) },
        )
        ValueRow(label = stringResource(ApsStrings.aimi_report_lbgi), value = stringResource(ApsStrings.aimi_report_decimal, glucose.lbgi))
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

@Composable
private fun AgpSection(glucose: GlucoseSummary, format: ReportFormat) {
    val colors = agpColors()
    val glucoseColors = AapsTheme.generalColors
    ReportCard(title = ApsStrings.aimi_report_agp_title) {
        Note(stringResource(ApsStrings.aimi_report_agp_description))
        ReportAgpChart(glucose.hourly, format)
        LegendDot(stringResource(ApsStrings.aimi_report_agp_median), colors.median)
        LegendDot(stringResource(ApsStrings.aimi_report_agp_p25_p75), colors.narrowBand)
        LegendDot(stringResource(ApsStrings.aimi_report_agp_p10_p90), colors.wideBand)
        LegendDot(stringResource(ApsStrings.aimi_report_agp_target, format.glucoseWithUnit(70.0), format.glucoseWithUnit(180.0)), glucoseColors.bgInRange)
    }
}

@Composable
private fun HighlightsSection(report: AimiReport, format: ReportFormat) {
    ReportCard(title = ApsStrings.aimi_report_section_highlights) {
        Note(stringResource(ApsStrings.aimi_report_highlights_intro))
        if (report.highlights.isEmpty()) {
            Text(stringResource(ApsStrings.aimi_report_highlights_none), style = MaterialTheme.typography.bodyMedium)
        } else {
            val hours = (0 until ReportGeometry.HOURS).map { stringResource(ReportTexts.hour(it)) }
            report.highlights.forEach { highlight ->
                val ref = ReportTexts.highlight(highlight, format) { hours[it] }
                Text(stringResource(ref), style = MaterialTheme.typography.bodyMedium)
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
    ReportCard(title = ApsStrings.aimi_report_section_events) {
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
    ReportCard(title = ApsStrings.aimi_report_section_insulin) {
        if (insulin == null) {
            Text(stringResource(ApsStrings.aimi_report_insulin_none), style = MaterialTheme.typography.bodyMedium)
            return@ReportCard
        }
        val colors = AapsTheme.elementColors
        Note(stringResource(ApsStrings.aimi_report_insulin_days, insulin.days))
        ReportStackedBar(
            values = listOf(insulin.basalPerDay, insulin.smbPerDay, insulin.userBolusPerDay, insulin.extendedPerDay),
            colors = listOf(colors.tempBasal, colors.insulin, colors.bolusWizard, colors.extendedBolus),
            description = stringResource(ApsStrings.aimi_report_insulin_total),
        )
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_total), stringResource(ApsStrings.aimi_report_units, insulin.pumpTotalPerDay))
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_basal), stringResource(ApsStrings.aimi_report_units, insulin.basalPerDay), dot = colors.tempBasal)
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_profile_basal), stringResource(ApsStrings.aimi_report_units, insulin.profileBasalPerDay))
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_smb), stringResource(ApsStrings.aimi_report_units, insulin.smbPerDay), dot = colors.insulin)
        insulin.prebolusPerDay?.let { prebolus ->
            ValueRow(stringResource(ApsStrings.aimi_report_insulin_prebolus), stringResource(ApsStrings.aimi_report_units, prebolus), indent = true)
        }
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_user_bolus), stringResource(ApsStrings.aimi_report_units, insulin.userBolusPerDay), dot = colors.bolusWizard)
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_extended), stringResource(ApsStrings.aimi_report_units, insulin.extendedPerDay), dot = colors.extendedBolus)
        if (insulin.basalInsulinPerDay > 0.0) {
            ValueRow(stringResource(ApsStrings.aimi_report_insulin_long_acting), stringResource(ApsStrings.aimi_report_units, insulin.basalInsulinPerDay))
        }
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_zero_basal), stringResource(ApsStrings.aimi_report_percent, insulin.zeroBasalShare * 100.0))
        ValueRow(stringResource(ApsStrings.aimi_report_insulin_high_temp), stringResource(ApsStrings.aimi_report_percent, insulin.highTempShare * 100.0))
    }
}

@Composable
private fun HypoRiskSection(glucose: GlucoseSummary, format: ReportFormat) {
    ReportCard(title = ApsStrings.aimi_report_section_hypo_risk) {
        Note(stringResource(ApsStrings.aimi_report_hypo_risk_description, format.glucoseWithUnit(EpisodeDetector.HYPO_MGDL)))
        val highest = glucose.hourly.maxByOrNull { it.belowPercent }
        if (highest == null || highest.belowPercent <= 0.0) {
            Text(stringResource(ApsStrings.aimi_report_hypo_risk_none), style = MaterialTheme.typography.bodyMedium)
        } else {
            ReportHypoRiskChart(glucose.hourly, format)
            if (ReportGeometry.hoursWithoutData(glucose.hourly).isNotEmpty()) {
                Note(stringResource(ApsStrings.aimi_report_hypo_risk_no_data))
            }
            Text(
                text = stringResource(
                    ApsStrings.aimi_report_hypo_risk_highest,
                    stringResource(ApsStrings.aimi_report_percent, highest.belowPercent),
                    stringResource(ReportTexts.hour(highest.hour)),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun HealthSection(health: ReportHealth, format: ReportFormat) {
    if (health.problems.isEmpty()) {
        ReportCard(title = ApsStrings.aimi_report_section_health) {
            Text(stringResource(ApsStrings.aimi_report_health_ok, health.days), style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    ReportCard(title = ApsStrings.aimi_report_section_health, warning = true) {
        Text(stringResource(ApsStrings.aimi_report_health_problems, health.days, health.ticks), style = MaterialTheme.typography.bodyMedium)
        health.problems.forEach { problem ->
            Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.extraSmall)) {
                ReportTexts.healthKind(problem.kind)?.let { Text(stringResource(it), style = MaterialTheme.typography.titleSmall) }
                val first = format.date(problem.firstDay)
                val last = format.date(problem.lastDay)
                val counts = if (ReportTexts.isCountOnly(problem.kind) || health.ticks <= 0) {
                    stringResource(ApsStrings.aimi_report_health_count, problem.count, problem.days, first, last)
                } else {
                    stringResource(ApsStrings.aimi_report_health_count_share, problem.count, problem.count * 100.0 / health.ticks, problem.days, first, last)
                }
                Text(counts, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun MlSection(ml: ReportMl, report: AimiReport, format: ReportFormat) {
    ReportCard(title = ApsStrings.aimi_report_section_ml) {
        ValueRow(stringResource(ApsStrings.aimi_report_ml_runs), stringResource(ApsStrings.aimi_report_count, ml.runs))
        ml.runsKnownFromMs?.takeIf { it > format.dayStartMs(report.firstDay) }?.let { from ->
            Note(stringResource(ApsStrings.aimi_report_ml_runs_known_from, format.dateTime(from)))
        }
        val withoutModel = ml.runsWithoutModel.values.sum()
        ValueRow(stringResource(ApsStrings.aimi_report_ml_without_model), stringResource(ApsStrings.aimi_report_count, withoutModel))
        if (withoutModel > 0) {
            ml.runsWithoutModel.entries.sortedByDescending { it.value }.forEach { (reason, count) ->
                Text(stringResource(ApsStrings.aimi_report_ml_reason, reason, count), style = MaterialTheme.typography.bodySmall)
            }
            Note(stringResource(ApsStrings.aimi_report_ml_without_model_note))
        }
        ValueRow(stringResource(ApsStrings.aimi_report_ml_errors), stringResource(ApsStrings.aimi_report_count, ml.errorRuns))
        ValueRow(stringResource(ApsStrings.aimi_report_ml_models_added), stringResource(ApsStrings.aimi_report_count, ml.modelsAdded))
        if (ml.activeModels.isEmpty()) {
            Text(stringResource(ApsStrings.aimi_report_ml_no_active), style = MaterialTheme.typography.bodyMedium)
        } else {
            ml.activeModels.forEach { model ->
                val since = model.activeSinceMs
                Text(
                    text = if (since != null) stringResource(ApsStrings.aimi_report_ml_active, model.hostId, model.modelId, format.dateTime(since))
                    else stringResource(ApsStrings.aimi_report_ml_active_no_date, model.hostId, model.modelId),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun MealsSection(report: AimiReport) {
    ReportCard(title = ApsStrings.aimi_report_section_meals) {
        if (report.announcementsComplete) {
            // Rises on the way out of a hypo are left out, as in the reading aids: rescue carbs are rarely logged.
            val rises = report.episodes.rises.filterNot { it.afterHypo }
            fun count(kind: RiseEpisode.Announcement): Int = rises.count { it.announcement == kind }
            ValueRow(stringResource(ApsStrings.aimi_report_meals_rises), stringResource(ApsStrings.aimi_report_count, rises.size))
            ValueRow(stringResource(ApsStrings.aimi_report_meals_on_time), stringResource(ApsStrings.aimi_report_count, count(RiseEpisode.Announcement.ON_TIME)), indent = true)
            ValueRow(stringResource(ApsStrings.aimi_report_meals_late), stringResource(ApsStrings.aimi_report_count, count(RiseEpisode.Announcement.LATE)), indent = true)
            ValueRow(stringResource(ApsStrings.aimi_report_meals_none), stringResource(ApsStrings.aimi_report_count, count(RiseEpisode.Announcement.NONE)), indent = true)
        } else {
            Text(stringResource(ApsStrings.aimi_report_meals_not_complete), style = MaterialTheme.typography.bodyMedium)
        }
        report.carbsPerDay?.let { carbs ->
            ValueRow(stringResource(ApsStrings.aimi_report_meals_carbs), stringResource(ApsStrings.aimi_report_grams, carbs))
        }
    }
}

@Composable
private fun LegendSection() {
    ReportCard(title = ApsStrings.aimi_report_section_legend) {
        ReportTexts.LEGEND.forEach { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun FooterSection(report: AimiReport, generatedAtMs: Long, format: ReportFormat) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
    ) {
        Note(stringResource(ApsStrings.aimi_report_footer_period, format.date(report.firstDay), format.date(report.lastDay), report.period.days))
        Note(stringResource(ApsStrings.aimi_report_footer_generated, format.dateTime(generatedAtMs)))
        Text(
            text = stringResource(ApsStrings.aimi_report_footer_disclaimer),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}


/**
 * The AI interpretation, in its own card. Its badge says that an AI wrote it, with the provider, the model and the
 * date, and a line says it is not medical advice, so it is never read as one of the facts above. Nothing is sent
 * before the user presses the button.
 */
@Composable
private fun AiSection(state: ReportAiState, format: ReportFormat, onRequest: () -> Unit) {
    ReportCard(title = ApsStrings.aimi_report_ai_title) {
        when (state) {
            ReportAiState.Off       -> Note(stringResource(ApsStrings.aimi_report_ai_off))
            ReportAiState.Idle      -> {
                Note(stringResource(ApsStrings.aimi_report_ai_intro))
                Button(onClick = onRequest) { Text(stringResource(ApsStrings.aimi_report_ai_button)) }
            }

            ReportAiState.Running   -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Note(stringResource(ApsStrings.aimi_report_ai_running))
            }

            is ReportAiState.Ready  -> AiInterpretation(state.result, format)
            is ReportAiState.Hidden -> {
                Note(stringResource(ReportAiTexts.hidden(state.issues)))
                TextButton(onClick = onRequest) { Text(stringResource(ApsStrings.aimi_report_ai_retry)) }
            }

            is ReportAiState.Failed -> {
                Note(stringResource(ReportAiTexts.failed(state.kind)))
                TextButton(onClick = onRequest) { Text(stringResource(ApsStrings.aimi_report_ai_retry)) }
            }
        }
    }
}

@Composable
private fun ColumnScope.AiInterpretation(result: ReportAiResult, format: ReportFormat) {
    val ai = result.interpretation
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
        Text(
            text = stringResource(ReportAiTexts.badge(result, format.dateTime)),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = AapsSpacing.medium, vertical = AapsSpacing.small),
        )
    }
    Text(stringResource(ApsStrings.aimi_report_ai_not_advice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    Text(stringResource(ApsStrings.aimi_report_ai_summary), style = MaterialTheme.typography.titleSmall)
    Text(ai.summary, style = MaterialTheme.typography.bodyMedium)
    if (ai.causes.isNotEmpty()) {
        Text(stringResource(ApsStrings.aimi_report_ai_causes), style = MaterialTheme.typography.titleSmall)
        ai.causes.forEach { AiItem(stringResource(ReportAiTexts.cause(it))) }
    }
    if (ai.discussionPoints.isNotEmpty()) {
        Text(stringResource(ApsStrings.aimi_report_ai_discussion), style = MaterialTheme.typography.titleSmall)
        ai.discussionPoints.forEach { AiItem(it) }
    }
    if (ai.questionsForDoctor.isNotEmpty()) {
        Text(stringResource(ApsStrings.aimi_report_ai_questions), style = MaterialTheme.typography.titleSmall)
        ai.questionsForDoctor.forEach { AiItem(it) }
    }
}

/** One item of an AI list, with a small dot in front. */
@Composable
private fun AiItem(text: String) {
    Row(verticalAlignment = Alignment.Top) {
        Surface(
            modifier = Modifier.padding(top = AapsSpacing.medium).size(AapsSpacing.small),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        ) {}
        Spacer(modifier = Modifier.width(AapsSpacing.medium))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * A section of the report, on the shared [AapsCard]. A [warning] card has a warning icon and its title in the error
 * color, so a problem stands out without a second card style.
 */
@Composable
private fun ReportCard(
    title: TextRef? = null,
    warning: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(AapsSpacing.extraLarge),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
        ) {
            if (warning) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(imageVector = Icons.Filled.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    title?.let {
                        Spacer(modifier = Modifier.width(AapsSpacing.medium))
                        Text(stringResource(it), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
                    }
                }
            } else {
                title?.let { Text(stringResource(it), style = MaterialTheme.typography.titleMedium) }
            }
            content()
        }
    }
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
            Surface(modifier = Modifier.padding(top = AapsSpacing.small).size(AapsSpacing.large), shape = CircleShape, color = dot) {}
            Spacer(modifier = Modifier.width(AapsSpacing.medium))
        }
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Spacer(modifier = Modifier.width(AapsSpacing.medium))
        Column(horizontalAlignment = Alignment.End) {
            Text(value, style = MaterialTheme.typography.bodyMedium)
            detail?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(modifier = Modifier.size(AapsSpacing.large), shape = CircleShape, color = color) {}
        Spacer(modifier = Modifier.width(AapsSpacing.small))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
