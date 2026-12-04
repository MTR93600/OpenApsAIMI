package app.aaps.plugins.aps.openAPSAIMI.report.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.stringResource
import app.aaps.core.utils.glucosestats.GlucoseHourSummary
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.report.EpisodeDetector

/** Target range of the AGP, in mg/dL: the consensus range, the same for every user. */
private const val TARGET_LOW_MGDL = 70.0
private const val TARGET_HIGH_MGDL = 180.0

/** Hours under the hourly charts. */
private val HOUR_LABELS = listOf(0, 6, 12, 18)

/** The colors of the AGP chart, shared by the chart and its legend. */
internal class AgpColors(val wideBand: Color, val narrowBand: Color, val median: Color)

@Composable
internal fun agpColors(): AgpColors {
    val primary = MaterialTheme.colorScheme.primary
    return AgpColors(wideBand = primary.copy(alpha = 0.22f), narrowBand = primary.copy(alpha = 0.42f), median = primary)
}

/** A horizontal bar made of one part per value, each as long as its share of the sum. */
@Composable
internal fun ReportStackedBar(values: List<Double>, colors: List<Color>, description: String) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(AapsSpacing.xxLarge)
            .semantics { contentDescription = description }
    ) {
        ReportGeometry.stack(values, size.width).forEachIndexed { index, segment ->
            if (segment.length > 0f) {
                drawRect(colors[index], topLeft = Offset(segment.start, 0f), size = Size(segment.length, size.height))
            }
        }
    }
}

/** The AGP: median, 25th to 75th and 10th to 90th percentile per hour, with the target lines. */
@Composable
internal fun ReportAgpChart(hours: List<GlucoseHourSummary>, format: ReportFormat) {
    val colors = agpColors()
    val glucoseColors = AapsTheme.generalColors
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val axis = ReportGeometry.glucoseAxis(hours)
    val runs = ReportGeometry.consecutiveRuns(hours)
    val description = stringResource(ApsStrings.aimi_report_agp_title)
    val axisWidth = AapsSpacing.xxLarge + AapsSpacing.extraLarge
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)
    ) {
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(AapsSpacing.chartHeight)
                .semantics { contentDescription = description }
        ) {
            val stroke = AapsSpacing.chartLineStroke.toPx()
            val guide = AapsSpacing.chartGuideStroke.toPx()
            val dash = PathEffect.dashPathEffect(floatArrayOf(AapsSpacing.medium.toPx(), AapsSpacing.small.toPx()))
            ReportGeometry.ticks(axis).forEach { value ->
                val y = ReportGeometry.yOf(value, axis, size.height)
                drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = guide)
            }
            for (hour in 0 until ReportGeometry.HOURS step 3) {
                val x = ReportGeometry.xOfHourStart(hour, size.width)
                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = guide, pathEffect = dash)
            }
            listOf(TARGET_LOW_MGDL to glucoseColors.bgLow, TARGET_HIGH_MGDL to glucoseColors.bgHigh).forEach { (value, color) ->
                val y = ReportGeometry.yOf(value, axis, size.height)
                drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = stroke, pathEffect = dash)
            }
            fun pathOf(points: List<ChartPoint>, close: Boolean): Path = Path().apply {
                points.forEachIndexed { index, point -> if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y) }
                if (close) close()
            }
            runs.forEach { run ->
                if (run.size == 1) {
                    // One hour alone has no width: a vertical line and a dot show it.
                    val hour = run.single()
                    val x = ReportGeometry.xOfHour(hour.hour, size.width)
                    drawLine(
                        colors.narrowBand,
                        Offset(x, ReportGeometry.yOf(hour.p10Mgdl, axis, size.height)),
                        Offset(x, ReportGeometry.yOf(hour.p90Mgdl, axis, size.height)),
                        strokeWidth = stroke
                    )
                    drawCircle(colors.median, radius = stroke, center = Offset(x, ReportGeometry.yOf(hour.medianMgdl, axis, size.height)))
                } else {
                    drawPath(pathOf(ReportGeometry.band(run, { it.p10Mgdl }, { it.p90Mgdl }, axis, size.width, size.height), close = true), colors.wideBand)
                    drawPath(pathOf(ReportGeometry.band(run, { it.p25Mgdl }, { it.p75Mgdl }, axis, size.width, size.height), close = true), colors.narrowBand)
                    drawPath(
                        pathOf(ReportGeometry.line(run, { it.medianMgdl }, axis, size.width, size.height), close = false),
                        colors.median,
                        style = Stroke(width = stroke, cap = StrokeCap.Round)
                    )
                }
            }
        }
        Column(
            modifier = Modifier
                .width(axisWidth)
                .height(AapsSpacing.chartHeight),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.End
        ) {
            ReportGeometry.ticks(axis).forEach { value ->
                Text(format.glucose(value), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    HourAxis(axisWidth + AapsSpacing.medium)
}

/** The share of time below 70 mg/dL per hour, with the part below 54 mg/dL darker. */
@Composable
internal fun ReportHypoRiskChart(hours: List<GlucoseHourSummary>, format: ReportFormat) {
    val glucoseColors = AapsTheme.generalColors
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val noDataColor = MaterialTheme.colorScheme.outline
    val top = ReportGeometry.riskAxisTop(hours.map { it.belowPercent })
    val description = stringResource(ApsStrings.aimi_report_hypo_risk_description, format.glucoseWithUnit(EpisodeDetector.HYPO_MGDL))
    val axisWidth = AapsSpacing.xxLarge + AapsSpacing.extraLarge
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)
    ) {
        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(AapsSpacing.chartHeight)
                .semantics { contentDescription = description }
        ) {
            val guide = AapsSpacing.chartGuideStroke.toPx()
            drawLine(gridColor, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = guide)
            drawLine(gridColor, Offset(0f, size.height), Offset(size.width, size.height), strokeWidth = guide)
            val slot = size.width / ReportGeometry.HOURS
            val barWidth = slot * BAR_SHARE_OF_SLOT
            hours.forEach { hour ->
                val left = ReportGeometry.xOfHourStart(hour.hour, size.width) + (slot - barWidth) / 2f
                val below = ReportGeometry.barHeight(hour.belowPercent, top, size.height)
                val veryLow = ReportGeometry.barHeight(hour.veryLowPercent, top, size.height).coerceAtMost(below)
                drawRect(glucoseColors.bgLow, topLeft = Offset(left, size.height - below), size = Size(barWidth, below - veryLow))
                drawRect(glucoseColors.bgVeryLow, topLeft = Offset(left, size.height - veryLow), size = Size(barWidth, veryLow))
            }
            // An hour without data is not 0 %: a thin grey mark shows that nothing is known there.
            val markHeight = AapsSpacing.large.toPx()
            ReportGeometry.hoursWithoutData(hours).forEach { hour ->
                val x = ReportGeometry.xOfHour(hour, size.width)
                drawLine(noDataColor, Offset(x, size.height), Offset(x, size.height - markHeight), strokeWidth = AapsSpacing.chartLineStroke.toPx())
            }
        }
        Column(
            modifier = Modifier
                .width(axisWidth)
                .height(AapsSpacing.chartHeight),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.End
        ) {
            Text(stringResource(ApsStrings.aimi_report_percent, top), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(ApsStrings.aimi_report_percent, 0.0), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    HourAxis(axisWidth + AapsSpacing.medium)
}

/** The hours under an hourly chart, with [endSpace] left free for the value axis. */
@Composable
private fun HourAxis(endSpace: Dp) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.weight(1f)) {
            HOUR_LABELS.forEach { hour ->
                Text(
                    stringResource(ReportTexts.hour(hour)),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(modifier = Modifier.width(endSpace))
    }
}

/** Width of a bar as a share of its hour, so bars of hours next to each other do not touch. */
private const val BAR_SHARE_OF_SLOT = 0.7f
