package app.aaps.ui.compose.dashboard.aimibrasil

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.overview.graph.BgType
import app.aaps.core.interfaces.overview.graph.BolusType
import app.aaps.core.interfaces.overview.graph.GraphDataPoint
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalDecimalFormatter
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings
import app.aaps.ui.compose.overview.graphs.GraphViewModel
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

private val WINDOW_HOURS_OPTIONS = listOf(2, 4, 6, 12, 24)
private const val MIN_WINDOW_HOURS = 1f
private const val MAX_WINDOW_HOURS = 36f
private const val MAX_PAST_SCROLL_MS = 48 * 3_600_000L

@Composable
internal fun AimiBrGlucoseGraphCard(
    graphViewModel: GraphViewModel,
    isDark: Boolean,
    visualStyle: AimiBrVisualStyle,
    zoneAccent: Color,
    nowMs: Long,
    modifier: Modifier = Modifier,
) {
    val profileUtil = LocalProfileUtil.current
    val dateUtil = LocalDateUtil.current
    val decimalFormatter = LocalDecimalFormatter.current
    val textMeasurer = rememberTextMeasurer()
    val isMmol = profileUtil.units == GlucoseUnit.MMOL

    var windowHoursFloat by remember { mutableFloatStateOf(AimiBrPrefsStore.getGraphHours().toFloat()) }
    var panOffsetMs by remember { mutableLongStateOf(0L) }
    var showPredictions by remember { mutableStateOf(AimiBrPrefsStore.getGraphShowPredictions()) }
    var showSecondary by remember { mutableStateOf(AimiBrPrefsStore.getGraphShowSecondary()) }
    var inspectTimestamp by remember { mutableStateOf<Long?>(null) }

    val bucketedData by graphViewModel.bucketedDataFlow.collectAsStateWithLifecycle()
    val rawReadings by graphViewModel.bgReadingsFlow.collectAsStateWithLifecycle()
    val predictions by graphViewModel.predictionsFlow.collectAsStateWithLifecycle()
    val basalData by graphViewModel.basalGraphFlow.collectAsStateWithLifecycle()
    val targetData by graphViewModel.targetLineFlow.collectAsStateWithLifecycle()
    val treatmentData by graphViewModel.treatmentGraphFlow.collectAsStateWithLifecycle()
    val iobData by graphViewModel.iobGraphFlow.collectAsStateWithLifecycle()
    val cobData by graphViewModel.cobGraphFlow.collectAsStateWithLifecycle()
    val chartConfig by graphViewModel.chartConfigFlow.collectAsStateWithLifecycle()

    val readings = remember(bucketedData, rawReadings) {
        (bucketedData.ifEmpty { rawReadings }).sortedBy { it.timestamp }
    }

    val futureHorizonMs = if (showPredictions && predictions.isNotEmpty()) {
        when {
            windowHoursFloat <= 3f -> 90 * 60_000L
            windowHoursFloat <= 6f -> 120 * 60_000L
            else -> 150 * 60_000L
        }
    } else {
        15 * 60_000L
    }

    val windowSpanMs = (windowHoursFloat * 3_600_000L).toLong()
    val liveEndMs = nowMs + futureHorizonMs
    val endMs = (liveEndMs + panOffsetMs).coerceIn(nowMs - MAX_PAST_SCROLL_MS + windowSpanMs, liveEndMs)
    val startMs = endMs - windowSpanMs
    val isScrolledBack = panOffsetMs < -5 * 60_000L

    val visibleReadings = remember(readings, startMs, endMs) {
        readings.filter { it.timestamp in startMs..endMs }
    }
    val visiblePredictions = remember(predictions, showPredictions, nowMs, endMs) {
        if (!showPredictions) emptyList()
        else predictions.filter { it.timestamp in (nowMs - 5 * 60_000L)..endMs }
    }

    val lowMark = chartConfig.lowMark
    val highMark = chartConfig.highMark

    val yMin = 0.0
    val yMax = remember(visibleReadings, visiblePredictions, highMark, isMmol) {
        val maxBg = visibleReadings.maxOfOrNull { it.value } ?: highMark
        val headroom = if (isMmol) 3.0 else 54.0
        val maxPred = (visiblePredictions.maxOfOrNull { it.value } ?: maxBg).coerceAtMost(maxBg + headroom)
        val rawTop = maxOf(maxBg, maxPred, highMark * 1.15)
        val step = if (isMmol) 2.0 else 40.0
        ceil(rawTop / step) * step
    }

    val txtPrimary = if (isDark) Color(0xFFE2E8F0) else Color(0xFF1E293B)
    val txtMuted = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)

    val inspectedSummary = remember(
        inspectTimestamp,
        visibleReadings,
        iobData.iob,
        cobData.cob,
        basalData.actualBasal,
        isMmol
    ) {
        val ts = inspectTimestamp ?: return@remember null
        val nearestBg = visibleReadings.minByOrNull { abs(it.timestamp - ts) }
            ?.takeIf { abs(it.timestamp - ts) <= 15 * 60_000L }
        val snapTs = nearestBg?.timestamp ?: ts
        val bgStr = nearestBg?.let {
            if (isMmol) decimalFormatter.to1Decimal(it.value) else decimalFormatter.to0Decimal(it.value)
        }
        val iobVal = iobData.iob.minByOrNull { abs(it.timestamp - snapTs) }
            ?.takeIf { abs(it.timestamp - snapTs) <= 15 * 60_000L }?.value
        val cobVal = cobData.cob.minByOrNull { abs(it.timestamp - snapTs) }
            ?.takeIf { abs(it.timestamp - snapTs) <= 15 * 60_000L }?.value
        val basalVal = basalData.actualBasal.lastOrNull { it.timestamp <= snapTs }?.value

        InspectedPointInfo(
            timestamp = snapTs,
            timeText = dateUtil.timeString(snapTs),
            bgText = bgStr,
            bgRange = nearestBg?.range,
            iobText = iobVal?.let { "${decimalFormatter.to2Decimal(it)} U" },
            cobText = cobVal?.takeIf { it > 0.5 }?.let { "${decimalFormatter.to0Decimal(it)} g" },
            basalText = basalVal?.let { "${decimalFormatter.to2Decimal(it)} U/h" },
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .aimiBrSurface(isDark = isDark, style = visualStyle, zoneAccent = zoneAccent, radius = 20.dp)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                WINDOW_HOURS_OPTIONS.forEach { hours ->
                    val selected = abs(windowHoursFloat - hours) < 0.4f
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (selected) zoneAccent.copy(alpha = if (isDark) 0.32f else 0.22f)
                                else Color.White.copy(alpha = if (isDark) 0.06f else 0.45f)
                            )
                            .border(
                                width = 1.dp,
                                color = if (selected) zoneAccent.copy(alpha = 0.70f) else Color.White.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable {
                                windowHoursFloat = hours.toFloat()
                                AimiBrPrefsStore.setGraphHours(hours)
                                inspectTimestamp = null
                            }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = "${hours}h",
                            fontSize = 10.5.sp,
                            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                            color = if (selected) txtPrimary else txtMuted
                        )
                    }
                }

                if (isScrolledBack) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF38BDF8).copy(alpha = 0.25f))
                            .border(1.dp, Color(0xFF38BDF8).copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                            .clickable {
                                panOffsetMs = 0L
                                inspectTimestamp = null
                            }
                            .padding(horizontal = 6.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = "Agora ➔",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color(0xFF38BDF8)
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                GraphToggleChip(
                    label = stringResource(UiStrings.aimibr_graph_predictions),
                    active = showPredictions,
                    accent = Color(0xFF38BDF8),
                    isDark = isDark,
                    txtPrimary = txtPrimary,
                    txtMuted = txtMuted,
                    onClick = {
                        showPredictions = !showPredictions
                        AimiBrPrefsStore.setGraphShowPredictions(showPredictions)
                    }
                )
                GraphToggleChip(
                    label = "IOB / COB",
                    active = showSecondary,
                    accent = Color(0xFFF59E0B),
                    isDark = isDark,
                    txtPrimary = txtPrimary,
                    txtMuted = txtMuted,
                    onClick = {
                        showSecondary = !showSecondary
                        AimiBrPrefsStore.setGraphShowSecondary(showSecondary)
                    }
                )
            }
        }

        if (inspectedSummary != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isDark) Color(0xFF1E293B).copy(alpha = 0.92f) else Color.White.copy(alpha = 0.94f))
                    .border(1.dp, zoneAccent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .clickable { inspectTimestamp = null }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = inspectedSummary.timeText,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = txtMuted
                )
                inspectedSummary.bgText?.let { bg ->
                    val bgColor = when (inspectedSummary.bgRange) {
                        BgRange.LOW -> Color(0xFFEF4444)
                        BgRange.HIGH -> Color(0xFFF59E0B)
                        else -> Color(0xFF10B981)
                    }
                    Text(
                        text = bg,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Black,
                        color = bgColor
                    )
                }
                inspectedSummary.iobText?.let {
                    Text("IOB: $it", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
                }
                inspectedSummary.cobText?.let {
                    Text("COB: $it", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFFF59E0B))
                }
                inspectedSummary.basalText?.let {
                    Text("Basal: $it", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFF818CF8))
                }
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(215.dp)
                .pointerInput(startMs, endMs) {
                    detectTapGestures(
                        onTap = { offset ->
                            val leftPad = 32.dp.toPx()
                            val rightPad = 8.dp.toPx()
                            val plotW = (size.width - leftPad - rightPad).coerceAtLeast(1f)
                            val frac = ((offset.x - leftPad) / plotW).coerceIn(0f, 1f)
                            val tappedTs = startMs + ((endMs - startMs) * frac).toLong()
                            inspectTimestamp = if (inspectTimestamp != null && abs(tappedTs - inspectTimestamp!!) < 8 * 60_000L) {
                                null
                            } else {
                                tappedTs
                            }
                        }
                    )
                }
                .pointerInput(nowMs, futureHorizonMs) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (zoom != 1f && zoom.isFinite()) {
                            windowHoursFloat = (windowHoursFloat / zoom).coerceIn(MIN_WINDOW_HOURS, MAX_WINDOW_HOURS)
                        }
                        val leftPad = 32.dp.toPx()
                        val rightPad = 8.dp.toPx()
                        val plotW = (size.width - leftPad - rightPad).coerceAtLeast(1f)
                        val currentSpanMs = (windowHoursFloat * 3_600_000L).toLong()
                        val deltaMs = -((pan.x / plotW) * currentSpanMs).toLong()
                        val minOffset = -MAX_PAST_SCROLL_MS + currentSpanMs
                        panOffsetMs = (panOffsetMs + deltaMs).coerceIn(minOffset.coerceAtMost(0L), 0L)
                    }
                }
        ) {
            val leftPad = 32.dp.toPx()
            val rightPad = 8.dp.toPx()
            val topPad = 14.dp.toPx()
            val bottomPad = 20.dp.toPx()
            val plotLeft = leftPad
            val plotRight = size.width - rightPad
            val plotTop = topPad
            val plotBottom = size.height - bottomPad
            val plotW = (plotRight - plotLeft).coerceAtLeast(1f)
            val plotH = (plotBottom - plotTop).coerceAtLeast(1f)
            val spanMs = (endMs - startMs).coerceAtLeast(1L).toDouble()
            val ySpan = (yMax - yMin).coerceAtLeast(1.0)

            fun xOf(ts: Long): Float = plotLeft + (((ts - startMs) / spanMs) * plotW).toFloat()
            fun yOf(v: Double): Float = plotBottom - (((v - yMin) / ySpan) * plotH).toFloat()

            val yHigh = yOf(highMark).coerceIn(plotTop, plotBottom)
            val yLow = yOf(lowMark).coerceIn(plotTop, plotBottom)
            if (yLow > yHigh) {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF10B981).copy(alpha = 0.08f),
                            Color(0xFF10B981).copy(alpha = 0.18f),
                            Color(0xFF10B981).copy(alpha = 0.08f),
                        ),
                        startY = yHigh,
                        endY = yLow
                    ),
                    topLeft = Offset(plotLeft, yHigh),
                    size = Size(plotW, yLow - yHigh)
                )
            }

            val axisTextStyle = TextStyle(
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = txtMuted
            )
            val gridStep = if (isMmol) 2.0 else 50.0
            var gridVal = gridStep
            while (gridVal < yMax) {
                val gy = yOf(gridVal)
                if (gy in plotTop..plotBottom) {
                    drawLine(
                        color = txtMuted.copy(alpha = 0.14f),
                        start = Offset(plotLeft, gy),
                        end = Offset(plotRight, gy),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                    )
                    val labelStr = if (isMmol) decimalFormatter.to1Decimal(gridVal) else gridVal.roundToInt().toString()
                    val measured = textMeasurer.measure(labelStr, axisTextStyle)
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(
                            x = (plotLeft - 5.dp.toPx() - measured.size.width).coerceAtLeast(0f),
                            y = gy - measured.size.height / 2f
                        )
                    )
                }
                gridVal += gridStep
            }

            drawLine(
                color = Color(0xFFEF4444).copy(alpha = 0.50f),
                start = Offset(plotLeft, yLow),
                end = Offset(plotRight, yLow),
                strokeWidth = 1.1.dp.toPx()
            )
            drawLine(
                color = Color(0xFFF59E0B).copy(alpha = 0.50f),
                start = Offset(plotLeft, yHigh),
                end = Offset(plotRight, yHigh),
                strokeWidth = 1.1.dp.toPx()
            )

            val targets = targetData.targets.filter { it.timestamp in startMs..endMs }.sortedBy { it.timestamp }
            if (targets.size >= 2) {
                val targetPath = Path()
                targets.forEachIndexed { idx, pt ->
                    val px = xOf(pt.timestamp).coerceIn(plotLeft, plotRight)
                    val py = yOf(pt.value).coerceIn(plotTop, plotBottom)
                    if (idx == 0) targetPath.moveTo(px, py) else targetPath.lineTo(px, py)
                }
                drawPath(
                    path = targetPath,
                    color = txtPrimary.copy(alpha = 0.25f),
                    style = Stroke(width = 2.dp.toPx())
                )
            }

            // Insulina basal bem destacada na base do gráfico
            val maxBasal = basalData.maxBasal.coerceAtLeast(0.1)
            val basalCeilingY = yOf(lowMark * 0.85)
            val basalHeightPx = (plotBottom - basalCeilingY).coerceAtLeast(24.dp.toPx())

            drawStepSeries(
                points = basalData.actualBasal,
                startMs = startMs,
                endMs = nowMs.coerceAtMost(endMs),
                xOf = ::xOf,
                yOfRate = { rate -> plotBottom - ((rate / maxBasal).coerceIn(0.0, 1.0).toFloat() * basalHeightPx) },
                baseY = plotBottom,
                strokeColor = Color(0xFF38BDF8).copy(alpha = 0.92f),
                fillColor = Color(0xFF38BDF8).copy(alpha = 0.28f),
                strokeWidthPx = 2.dp.toPx(),
                dashed = false
            )
            drawStepSeries(
                points = basalData.profileBasal,
                startMs = startMs,
                endMs = nowMs.coerceAtMost(endMs),
                xOf = ::xOf,
                yOfRate = { rate -> plotBottom - ((rate / maxBasal).coerceIn(0.0, 1.0).toFloat() * basalHeightPx) },
                baseY = plotBottom,
                strokeColor = if (isDark) Color(0xFF93C5FD).copy(alpha = 0.80f) else Color(0xFF0284C7).copy(alpha = 0.75f),
                fillColor = null,
                strokeWidthPx = 1.5.dp.toPx(),
                dashed = true
            )

            val timeTextStyle = TextStyle(
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = txtMuted
            )
            val hourStepMs = when {
                windowHoursFloat <= 2.5f -> 30 * 60_000L
                windowHoursFloat <= 6.5f -> 3_600_000L
                windowHoursFloat <= 14f -> 2 * 3_600_000L
                else -> 4 * 3_600_000L
            }
            val firstHour = ((startMs / hourStepMs) + 1) * hourStepMs
            var tickMs = firstHour
            while (tickMs < endMs) {
                val tx = xOf(tickMs)
                if (tx in plotLeft..plotRight) {
                    drawLine(
                        color = txtMuted.copy(alpha = 0.14f),
                        start = Offset(tx, plotTop),
                        end = Offset(tx, plotBottom),
                        strokeWidth = 1.dp.toPx()
                    )
                    val fullTime = dateUtil.timeString(tickMs)
                    val hrLabel = if (hourStepMs < 3_600_000L) fullTime else fullTime.substringBefore(":") + "h"
                    val measured = textMeasurer.measure(hrLabel, timeTextStyle)
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(
                            x = (tx - measured.size.width / 2f).coerceIn(plotLeft, (plotRight - measured.size.width).coerceAtLeast(plotLeft)),
                            y = plotBottom + 3.dp.toPx()
                        )
                    )
                }
                tickMs += hourStepMs
            }

            val nowX = xOf(nowMs)
            if (nowX in plotLeft..plotRight) {
                drawLine(
                    color = txtPrimary.copy(alpha = 0.65f),
                    start = Offset(nowX, plotTop),
                    end = Offset(nowX, plotBottom),
                    strokeWidth = 1.4.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
                )
            }

            if (showPredictions && visiblePredictions.isNotEmpty()) {
                val predStyles = listOf(
                    BgType.IOB_PREDICTION to Color(0xFF38BDF8),
                    BgType.COB_PREDICTION to Color(0xFFFB923C),
                    BgType.A_COB_PREDICTION to Color(0xFFFBBF24),
                    BgType.UAM_PREDICTION to Color(0xFFA78BFA),
                    BgType.ZT_PREDICTION to Color(0xFF2DD4BF),
                )
                predStyles.forEach { (type, color) ->
                    val pts = visiblePredictions.filter { it.type == type }.sortedBy { it.timestamp }
                    pts.forEach { pt ->
                        val px = xOf(pt.timestamp)
                        val py = yOf(pt.value).coerceIn(plotTop, plotBottom)
                        if (px in plotLeft..plotRight) {
                            drawCircle(
                                color = color.copy(alpha = 0.85f),
                                radius = 2.dp.toPx(),
                                center = Offset(px, py)
                            )
                        }
                    }
                }
            }

            visibleReadings.forEach { pt ->
                val px = xOf(pt.timestamp)
                val py = yOf(pt.value).coerceIn(plotTop, plotBottom)
                if (px in plotLeft..plotRight) {
                    val dotColor = when (pt.range) {
                        BgRange.LOW -> Color(0xFFFF5252)
                        BgRange.HIGH -> Color(0xFFFFB300)
                        BgRange.IN_RANGE -> Color(0xFF00E676)
                    }
                    drawCircle(
                        color = dotColor.copy(alpha = 0.28f),
                        radius = 4.6.dp.toPx(),
                        center = Offset(px, py)
                    )
                    drawCircle(
                        color = dotColor,
                        radius = 2.7.dp.toPx(),
                        center = Offset(px, py)
                    )
                }
            }

            fun bgAt(ts: Long): Double {
                val nearest = visibleReadings.minByOrNull { abs(it.timestamp - ts) }
                return if (nearest != null && abs(nearest.timestamp - ts) <= 15 * 60_000L) nearest.value
                else (lowMark + highMark) / 2.0
            }

            // SMBs na base com contorno
            treatmentData.boluses.filter { it.isValid && it.bolusType == BolusType.SMB && it.timestamp in startMs..endMs }.forEach { smb ->
                val px = xOf(smb.timestamp)
                if (px in plotLeft..plotRight) {
                    val r = 4.8.dp.toPx()
                    val path = Path().apply {
                        moveTo(px, plotBottom - r * 1.8f)
                        lineTo(px + r, plotBottom)
                        lineTo(px - r, plotBottom)
                        close()
                    }
                    drawPath(path, Color(0xFF38BDF8))
                    drawPath(path, Color.Black.copy(alpha = 0.6f), style = Stroke(width = 1.dp.toPx()))
                }
            }

            // Aplicações de Bolus com setas maiores e badge legível
            val bolusLabelStyle = TextStyle(
                fontSize = 10.sp,
                fontWeight = FontWeight.Black,
                color = if (isDark) Color(0xFFE0F2FE) else Color(0xFF0369A1)
            )
            treatmentData.boluses.filter { it.isValid && it.bolusType == BolusType.NORMAL && it.timestamp in startMs..endMs }.forEach { bolus ->
                val px = xOf(bolus.timestamp)
                if (px in plotLeft..plotRight) {
                    val anchorY = yOf(bgAt(bolus.timestamp)).coerceIn(plotTop + 24.dp.toPx(), plotBottom - 12.dp.toPx())
                    val tipY = anchorY - 6.dp.toPx()
                    val baseY = tipY - 11.dp.toPx()
                    val halfW = 6.5.dp.toPx()
                    val path = Path().apply {
                        moveTo(px - halfW, baseY)
                        lineTo(px + halfW, baseY)
                        lineTo(px, tipY)
                        close()
                    }
                    drawPath(path, Color(0xFF0EA5E9))
                    drawPath(path, Color.White.copy(alpha = 0.85f), style = Stroke(width = 1.2.dp.toPx(), join = StrokeJoin.Round))

                    val lbl = "${decimalFormatter.to2Decimal(bolus.amount).trimEnd('0').trimEnd('.').trimEnd(',')}U"
                    val measured = textMeasurer.measure(lbl, bolusLabelStyle)
                    val labelX = (px - measured.size.width / 2f).coerceIn(plotLeft, (plotRight - measured.size.width).coerceAtLeast(plotLeft))
                    val labelY = (baseY - measured.size.height - 3.dp.toPx()).coerceAtLeast(0f)

                    drawRoundRect(
                        color = if (isDark) Color(0xFF0C4A6E).copy(alpha = 0.90f) else Color(0xFFE0F2FE).copy(alpha = 0.95f),
                        topLeft = Offset(labelX - 3.dp.toPx(), labelY - 1.dp.toPx()),
                        size = Size(measured.size.width + 6.dp.toPx(), measured.size.height + 2.dp.toPx()),
                        cornerRadius = CornerRadius(4.dp.toPx())
                    )
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(x = labelX, y = labelY)
                    )
                }
            }

            // Carboidratos com setas maiores e badge legível
            val carbLabelStyle = TextStyle(
                fontSize = 10.sp,
                fontWeight = FontWeight.Black,
                color = if (isDark) Color(0xFFFEF3C7) else Color(0xFF92400E)
            )
            treatmentData.carbs.filter { it.isValid && it.timestamp in startMs..endMs }.forEach { carb ->
                val px = xOf(carb.timestamp)
                if (px in plotLeft..plotRight) {
                    val anchorY = yOf(bgAt(carb.timestamp)).coerceIn(plotTop + 12.dp.toPx(), plotBottom - 26.dp.toPx())
                    val tipY = anchorY + 6.dp.toPx()
                    val baseY = tipY + 11.dp.toPx()
                    val halfW = 6.5.dp.toPx()
                    val path = Path().apply {
                        moveTo(px, tipY)
                        lineTo(px + halfW, baseY)
                        lineTo(px - halfW, baseY)
                        close()
                    }
                    drawPath(path, Color(0xFFF59E0B))
                    drawPath(path, Color.White.copy(alpha = 0.85f), style = Stroke(width = 1.2.dp.toPx(), join = StrokeJoin.Round))

                    val lbl = "${decimalFormatter.to0Decimal(carb.amount)}g"
                    val measured = textMeasurer.measure(lbl, carbLabelStyle)
                    val labelX = (px - measured.size.width / 2f).coerceIn(plotLeft, (plotRight - measured.size.width).coerceAtLeast(plotLeft))
                    val labelY = (baseY + 3.dp.toPx()).coerceAtMost((plotBottom - measured.size.height).coerceAtLeast(plotTop))

                    drawRoundRect(
                        color = if (isDark) Color(0xFF78350F).copy(alpha = 0.90f) else Color(0xFFFEF3C7).copy(alpha = 0.95f),
                        topLeft = Offset(labelX - 3.dp.toPx(), labelY - 1.dp.toPx()),
                        size = Size(measured.size.width + 6.dp.toPx(), measured.size.height + 2.dp.toPx()),
                        cornerRadius = CornerRadius(4.dp.toPx())
                    )
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(x = labelX, y = labelY)
                    )
                }
            }

            inspectedSummary?.let { info ->
                val ix = xOf(info.timestamp)
                if (ix in plotLeft..plotRight) {
                    drawLine(
                        color = zoneAccent,
                        start = Offset(ix, plotTop),
                        end = Offset(ix, plotBottom),
                        strokeWidth = 1.8.dp.toPx()
                    )
                }
            }
        }

        if (showSecondary) {
            AimiBrSecondaryIobCobStrip(
                iobPoints = iobData.iob,
                cobPoints = cobData.cob,
                startMs = startMs,
                endMs = endMs,
                nowMs = nowMs,
                inspectTimestamp = inspectedSummary?.timestamp,
                isDark = isDark,
                txtMuted = txtMuted,
                zoneAccent = zoneAccent,
            )
        }
    }
}

@Composable
private fun AimiBrSecondaryIobCobStrip(
    iobPoints: List<GraphDataPoint>,
    cobPoints: List<GraphDataPoint>,
    startMs: Long,
    endMs: Long,
    nowMs: Long,
    inspectTimestamp: Long?,
    isDark: Boolean,
    txtMuted: Color,
    zoneAccent: Color,
) {
    val textMeasurer = rememberTextMeasurer()
    val visIob = remember(iobPoints, startMs, endMs) {
        iobPoints.filter { it.timestamp in startMs..endMs }.sortedBy { it.timestamp }
    }
    val visCob = remember(cobPoints, startMs, endMs) {
        cobPoints.filter { it.timestamp in startMs..endMs }.sortedBy { it.timestamp }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = if (isDark) 0.22f else 0.04f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val leftPad = 32.dp.toPx()
            val rightPad = 8.dp.toPx()
            val topPad = 6.dp.toPx()
            val bottomPad = 6.dp.toPx()
            val plotLeft = leftPad
            val plotRight = size.width - rightPad
            val plotTop = topPad
            val plotBottom = size.height - bottomPad
            val plotW = (plotRight - plotLeft).coerceAtLeast(1f)
            val plotH = (plotBottom - plotTop).coerceAtLeast(1f)
            val spanMs = (endMs - startMs).coerceAtLeast(1L).toDouble()

            fun xOf(ts: Long): Float = plotLeft + (((ts - startMs) / spanMs) * plotW).toFloat()

            val maxIob = (visIob.maxOfOrNull { abs(it.value) } ?: 2.0).coerceAtLeast(1.0)
            val minIob = (visIob.minOfOrNull { it.value } ?: 0.0).coerceAtMost(0.0)
            val iobSpan = (maxIob - minIob).coerceAtLeast(1.0)
            val zeroY = plotBottom - (((0.0 - minIob) / iobSpan) * plotH).toFloat()

            drawLine(
                color = txtMuted.copy(alpha = 0.20f),
                start = Offset(plotLeft, zeroY),
                end = Offset(plotRight, zeroY),
                strokeWidth = 1.dp.toPx()
            )

            val iobAxisStyle = TextStyle(fontSize = 8.5.sp, fontWeight = FontWeight.Bold, color = Color(0xFF38BDF8))
            val measuredMax = textMeasurer.measure("${maxIob.roundToInt()}U", iobAxisStyle)
            drawText(
                textLayoutResult = measuredMax,
                topLeft = Offset(
                    x = (plotLeft - 5.dp.toPx() - measuredMax.size.width).coerceAtLeast(0f),
                    y = plotTop
                )
            )

            if (visIob.size >= 2) {
                val linePath = Path()
                val fillPath = Path()
                visIob.forEachIndexed { idx, pt ->
                    val px = xOf(pt.timestamp).coerceIn(plotLeft, plotRight)
                    val py = plotBottom - (((pt.value - minIob) / iobSpan) * plotH).toFloat().coerceIn(0f, plotH)
                    if (idx == 0) {
                        linePath.moveTo(px, py)
                        fillPath.moveTo(px, zeroY)
                        fillPath.lineTo(px, py)
                    } else {
                        linePath.lineTo(px, py)
                        fillPath.lineTo(px, py)
                    }
                    if (idx == visIob.lastIndex) {
                        fillPath.lineTo(px, zeroY)
                        fillPath.close()
                    }
                }
                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(Color(0xFF38BDF8).copy(alpha = 0.26f), Color.Transparent),
                        startY = plotTop,
                        endY = plotBottom
                    )
                )
                drawPath(
                    path = linePath,
                    color = Color(0xFF38BDF8),
                    style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            val maxCob = (visCob.maxOfOrNull { it.value } ?: 20.0).coerceAtLeast(10.0)
            if (visCob.size >= 2) {
                val cobLine = Path()
                val cobFill = Path()
                visCob.forEachIndexed { idx, pt ->
                    val px = xOf(pt.timestamp).coerceIn(plotLeft, plotRight)
                    val py = plotBottom - ((pt.value / maxCob).coerceIn(0.0, 1.0).toFloat() * plotH)
                    if (idx == 0) {
                        cobLine.moveTo(px, py)
                        cobFill.moveTo(px, plotBottom)
                        cobFill.lineTo(px, py)
                    } else {
                        cobLine.lineTo(px, py)
                        cobFill.lineTo(px, py)
                    }
                    if (idx == visCob.lastIndex) {
                        cobFill.lineTo(px, plotBottom)
                        cobFill.close()
                    }
                }
                drawPath(
                    path = cobFill,
                    brush = Brush.verticalGradient(
                        colors = listOf(Color(0xFFF59E0B).copy(alpha = 0.22f), Color.Transparent),
                        startY = plotTop,
                        endY = plotBottom
                    )
                )
                drawPath(
                    path = cobLine,
                    color = Color(0xFFF59E0B),
                    style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            val nowX = xOf(nowMs)
            if (nowX in plotLeft..plotRight) {
                drawLine(
                    color = txtMuted.copy(alpha = 0.45f),
                    start = Offset(nowX, plotTop),
                    end = Offset(nowX, plotBottom),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                )
            }

            inspectTimestamp?.let { ts ->
                val ix = xOf(ts)
                if (ix in plotLeft..plotRight) {
                    drawLine(
                        color = zoneAccent,
                        start = Offset(ix, plotTop),
                        end = Offset(ix, plotBottom),
                        strokeWidth = 1.5.dp.toPx()
                    )
                }
            }
        }

        Text(
            text = "IOB / COB",
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = txtMuted.copy(alpha = 0.75f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 8.dp, bottom = 3.dp)
        )
    }
}

@Composable
private fun GraphToggleChip(
    label: String,
    active: Boolean,
    accent: Color,
    isDark: Boolean,
    txtPrimary: Color,
    txtMuted: Color,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (active) accent.copy(alpha = if (isDark) 0.24f else 0.18f)
                else Color.White.copy(alpha = if (isDark) 0.05f else 0.40f)
            )
            .border(
                width = 1.dp,
                color = if (active) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.10f),
                shape = RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (active) txtPrimary else txtMuted
        )
    }
}

private fun DrawScope.drawStepSeries(
    points: List<GraphDataPoint>,
    startMs: Long,
    endMs: Long,
    xOf: (Long) -> Float,
    yOfRate: (Double) -> Float,
    baseY: Float,
    strokeColor: Color,
    fillColor: Color?,
    strokeWidthPx: Float = 1.5.dp.toPx(),
    dashed: Boolean,
) {
    val sorted = points.sortedBy { it.timestamp }
    if (sorted.isEmpty()) return
    val inWindow = sorted.filter { it.timestamp in startMs..endMs }.toMutableList()
    val before = sorted.lastOrNull { it.timestamp < startMs }
    if (before != null) {
        inWindow.add(0, GraphDataPoint(startMs, before.value))
    }
    if (inWindow.isEmpty()) return
    if (inWindow.last().timestamp < endMs) {
        inWindow.add(GraphDataPoint(endMs, inWindow.last().value))
    }

    val linePath = Path()
    val fillPath = Path()
    var prevX = xOf(inWindow.first().timestamp)
    var prevY = yOfRate(inWindow.first().value)

    linePath.moveTo(prevX, prevY)
    fillPath.moveTo(prevX, baseY)
    fillPath.lineTo(prevX, prevY)

    for (i in 1 until inWindow.size) {
        val nextX = xOf(inWindow[i].timestamp)
        val nextY = yOfRate(inWindow[i].value)
        linePath.lineTo(nextX, prevY)
        linePath.lineTo(nextX, nextY)
        fillPath.lineTo(nextX, prevY)
        fillPath.lineTo(nextX, nextY)
        prevX = nextX
        prevY = nextY
    }
    fillPath.lineTo(prevX, baseY)
    fillPath.close()

    if (fillColor != null) {
        drawPath(path = fillPath, color = fillColor)
    }
    drawPath(
        path = linePath,
        color = strokeColor,
        style = Stroke(
            width = strokeWidthPx,
            pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())) else null
        )
    )
}

private data class InspectedPointInfo(
    val timestamp: Long,
    val timeText: String,
    val bgText: String?,
    val bgRange: BgRange?,
    val iobText: String?,
    val cobText: String?,
    val basalText: String?,
)