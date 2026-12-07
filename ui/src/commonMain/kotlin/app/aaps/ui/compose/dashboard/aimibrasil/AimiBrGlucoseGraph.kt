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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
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

private const val DEFAULT_WINDOW_HOURS = 6f
private const val MIN_WINDOW_HOURS = 0.5f // Permite dar zoom até 30 minutos
private const val MAX_WINDOW_HOURS = 72f  // Permite afastar até 72 horas na tela
private const val MAX_PAST_SCROLL_MS = 72 * 3_600_000L
private const val MAX_FUTURE_SCROLL_MS = 6 * 3_600_000L // Até 6h à frente para previsões
private val GRAPH_EXTRA_TOUCH_SIDE = 75.dp

@Composable
internal fun AimiBrGlucoseGraphCard(
    graphViewModel: GraphViewModel,
    isDark: Boolean,
    visualStyle: AimiBrVisualStyle,
    zoneAccent: Color,
    nowMs: Long,
    modifier: Modifier = Modifier,
    fillAvailableHeight: Boolean = false,
    flatBorderless: Boolean = false,
) {
    val profileUtil = LocalProfileUtil.current
    val dateUtil = LocalDateUtil.current
    val decimalFormatter = LocalDecimalFormatter.current
    val textMeasurer = rememberTextMeasurer()
    val isMmol = profileUtil.units == GlucoseUnit.MMOL
    val density = LocalDensity.current
    var graphWidthPx by remember { mutableIntStateOf(0) }

    var windowHoursFloat by remember {
        mutableFloatStateOf(
            AimiBrPrefsStore.getGraphHours().toFloat().coerceIn(MIN_WINDOW_HOURS, MAX_WINDOW_HOURS)
        )
    }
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
        val oldestBucket = bucketedData.minOfOrNull { it.timestamp } ?: Long.MAX_VALUE
        val olderRaw = rawReadings.filter { it.timestamp < oldestBucket }
        (olderRaw + bucketedData).sortedBy { it.timestamp }
    }

    val windowSpanMs = (windowHoursFloat * 3_600_000L).toLong()

    val seventyFivePercentOffsetMs = remember(windowSpanMs, showPredictions) {
        if (showPredictions) (windowSpanMs * 0.25).toLong() else 15 * 60_000L
    }

    val minEndMs = (nowMs - MAX_PAST_SCROLL_MS + windowSpanMs).coerceAtMost(nowMs + MAX_FUTURE_SCROLL_MS)
    val maxEndMs = nowMs + MAX_FUTURE_SCROLL_MS
    val endMs = (nowMs + seventyFivePercentOffsetMs + panOffsetMs).coerceIn(minEndMs, maxEndMs)
    val startMs = endMs - windowSpanMs

    val currentNowOffsetMs = endMs - nowMs
    val isAwayFromShortcut = abs(currentNowOffsetMs - seventyFivePercentOffsetMs) > 5 * 60_000L

    val currentStartMs by rememberUpdatedState(startMs)
    val currentEndMs by rememberUpdatedState(endMs)
    val currentNowMs by rememberUpdatedState(nowMs)
    val currentWindowHours by rememberUpdatedState(windowHoursFloat)
    val currentPanOffsetMs by rememberUpdatedState(panOffsetMs)
    val currentSeventyFiveOffset by rememberUpdatedState(seventyFivePercentOffsetMs)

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
        modifier = modifier.padding(horizontal = 2.dp, vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isAwayFromShortcut) {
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
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = "Agora ➔",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color(0xFF38BDF8)
                        )
                    }
                }
                val zoomLabel = if (windowHoursFloat < 1f) {
                    "${(windowHoursFloat * 60).roundToInt()}m"
                } else {
                    "${windowHoursFloat.roundToInt()}h"
                }
                Text(
                    text = zoomLabel,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = txtMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            windowHoursFloat = DEFAULT_WINDOW_HOURS
                            panOffsetMs = 0L
                            AimiBrPrefsStore.setGraphHours(DEFAULT_WINDOW_HOURS.roundToInt())
                        }
                        .padding(horizontal = 5.dp, vertical = 3.dp)
                )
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

        val graphBoxModifier = if (fillAvailableHeight) {
            Modifier
                .fillMaxWidth()
                .weight(1f)
        } else {
            Modifier
                .fillMaxWidth()
                .height(215.dp)
        }

        Box(
            modifier = graphBoxModifier.onSizeChanged { graphWidthPx = it.width }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val plotLeft = 32.dp.toPx()
                val plotRight = size.width - 8.dp.toPx()
                val plotTop = 14.dp.toPx()
                val plotBottom = size.height - 20.dp.toPx()
                val plotW = (plotRight - plotLeft).coerceAtLeast(1f)
                val plotH = (plotBottom - plotTop).coerceAtLeast(1f)
                val spanMs = (endMs - startMs).coerceAtLeast(1L).toDouble()
                val ySpan = (yMax - yMin).coerceAtLeast(1.0)

                val safeTop = minOf(plotTop, plotBottom)
                val safeBottom = maxOf(plotTop, plotBottom)

                fun xOf(ts: Long): Float = plotLeft + (((ts - startMs) / spanMs) * plotW).toFloat()
                fun yOf(v: Double): Float = (plotBottom - (((v - yMin) / ySpan) * plotH).toFloat()).coerceIn(safeTop, safeBottom)

                val yHigh = yOf(highMark)
                val yLow = yOf(lowMark)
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
                    if (gy in safeTop..safeBottom) {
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
                        val py = yOf(pt.value)
                        if (idx == 0) targetPath.moveTo(px, py) else targetPath.lineTo(px, py)
                    }
                    drawPath(
                        path = targetPath,
                        color = txtPrimary.copy(alpha = 0.25f),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }

                val maxBasal = basalData.maxBasal.coerceAtLeast(0.1)
                val basalCeilingY = yOf(lowMark * 0.85)
                val basalHeightPx = (safeBottom - basalCeilingY).coerceAtLeast(24.dp.toPx())

                drawStepSeries(
                    points = basalData.actualBasal,
                    startMs = startMs,
                    endMs = nowMs.coerceAtMost(endMs),
                    xOf = ::xOf,
                    yOfRate = { rate -> (safeBottom - ((rate / maxBasal).coerceIn(0.0, 1.0).toFloat() * basalHeightPx)).coerceIn(safeTop, safeBottom) },
                    baseY = safeBottom,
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
                    yOfRate = { rate -> (safeBottom - ((rate / maxBasal).coerceIn(0.0, 1.0).toFloat() * basalHeightPx)).coerceIn(safeTop, safeBottom) },
                    baseY = safeBottom,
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
                    windowHoursFloat <= 1.2f -> 15 * 60_000L
                    windowHoursFloat <= 2.5f -> 30 * 60_000L
                    windowHoursFloat <= 6.5f -> 3_600_000L
                    windowHoursFloat <= 14f -> 2 * 3_600_000L
                    windowHoursFloat <= 28f -> 4 * 3_600_000L
                    windowHoursFloat <= 48f -> 6 * 3_600_000L
                    else -> 12 * 3_600_000L
                }
                val firstHour = ((startMs / hourStepMs) + 1) * hourStepMs
                var tickMs = firstHour
                while (tickMs < endMs) {
                    val tx = xOf(tickMs)
                    if (tx in plotLeft..plotRight) {
                        drawLine(
                            color = txtMuted.copy(alpha = 0.14f),
                            start = Offset(tx, safeTop),
                            end = Offset(tx, safeBottom),
                            strokeWidth = 1.dp.toPx()
                        )
                        val fullTime = dateUtil.timeString(tickMs)
                        val hrLabel = if (hourStepMs < 3_600_000L) fullTime else fullTime.substringBefore(":") + "h"
                        val measured = textMeasurer.measure(hrLabel, timeTextStyle)
                        drawText(
                            textLayoutResult = measured,
                            topLeft = Offset(
                                x = (tx - measured.size.width / 2f).coerceIn(plotLeft, (plotRight - measured.size.width).coerceAtLeast(plotLeft)),
                                y = safeBottom + 3.dp.toPx()
                            )
                        )
                    }
                    tickMs += hourStepMs
                }

                val nowX = xOf(nowMs)
                if (nowX in plotLeft..plotRight) {
                    drawLine(
                        color = txtPrimary.copy(alpha = 0.65f),
                        start = Offset(nowX, safeTop),
                        end = Offset(nowX, safeBottom),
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
                            val py = yOf(pt.value)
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

                val dotRadius = if (windowHoursFloat > 36f) 1.8.dp.toPx() else 2.7.dp.toPx()
                visibleReadings.forEach { pt ->
                    val px = xOf(pt.timestamp)
                    val py = yOf(pt.value)
                    if (px in plotLeft..plotRight) {
                        val dotColor = when (pt.range) {
                            BgRange.LOW -> Color(0xFFFF5252)
                            BgRange.HIGH -> Color(0xFFFFB300)
                            BgRange.IN_RANGE -> Color(0xFF00E676)
                        }
                        if (windowHoursFloat <= 36f) {
                            drawCircle(
                                color = dotColor.copy(alpha = 0.28f),
                                radius = 4.6.dp.toPx(),
                                center = Offset(px, py)
                            )
                        }
                        drawCircle(
                            color = dotColor,
                            radius = dotRadius,
                            center = Offset(px, py)
                        )
                    }
                }

                fun bgAt(ts: Long): Double {
                    val nearest = visibleReadings.minByOrNull { abs(it.timestamp - ts) }
                    return if (nearest != null && abs(nearest.timestamp - ts) <= 15 * 60_000L) nearest.value
                    else (lowMark + highMark) / 2.0
                }

                // Insulina (SMB / Bolus): destaque reforçado para permanecer legível mesmo sem fundo
                treatmentData.boluses.filter { it.isValid && it.bolusType == BolusType.SMB && it.timestamp in startMs..endMs }.forEach { smb ->
                    val px = xOf(smb.timestamp)
                    if (px in plotLeft..plotRight) {
                        val r = 5.4.dp.toPx()
                        val path = Path().apply {
                            moveTo(px, safeBottom - r * 1.85f)
                            lineTo(px + r, safeBottom)
                            lineTo(px - r, safeBottom)
                            close()
                        }
                        drawCircle(
                            color = Color(0xFF38BDF8).copy(alpha = 0.28f),
                            radius = r * 1.5f,
                            center = Offset(px, safeBottom - r * 0.65f)
                        )
                        drawPath(path, Color(0xFF38BDF8))
                        drawPath(path, Color.White.copy(alpha = 0.9f), style = Stroke(width = 1.2.dp.toPx(), join = StrokeJoin.Round))
                    }
                }

                val bolusLabelStyle = TextStyle(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black,
                    color = if (isDark) Color(0xFFF0F9FF) else Color(0xFF075985)
                )
                treatmentData.boluses.filter { it.isValid && it.bolusType == BolusType.NORMAL && it.timestamp in startMs..endMs }.forEach { bolus ->
                    val px = xOf(bolus.timestamp)
                    if (px in plotLeft..plotRight) {
                        val anchorY = yOf(bgAt(bolus.timestamp))
                        val tipY = anchorY - 6.dp.toPx()
                        val baseY = tipY - 11.dp.toPx()
                        val halfW = 7.dp.toPx()
                        val path = Path().apply {
                            moveTo(px - halfW, baseY)
                            lineTo(px + halfW, baseY)
                            lineTo(px, tipY)
                            close()
                        }
                        drawCircle(
                            color = Color(0xFF0EA5E9).copy(alpha = 0.24f),
                            radius = 11.dp.toPx(),
                            center = Offset(px, (tipY + baseY) / 2f)
                        )
                        drawPath(path, Color(0xFF0EA5E9))
                        drawPath(path, Color.White.copy(alpha = 0.95f), style = Stroke(width = 1.3.dp.toPx(), join = StrokeJoin.Round))

                        val lbl = "${decimalFormatter.to2Decimal(bolus.amount).trimEnd('0').trimEnd('.').trimEnd(',')}U"
                        val measured = textMeasurer.measure(lbl, bolusLabelStyle)
                        val labelX = (px - measured.size.width / 2f).coerceIn(plotLeft, (plotRight - measured.size.width).coerceAtLeast(plotLeft))
                        val labelY = (baseY - measured.size.height - 3.dp.toPx()).coerceAtLeast(0f)

                        drawRoundRect(
                            color = if (isDark) Color(0xFF0C4A6E).copy(alpha = 0.96f) else Color(0xFFE0F2FE).copy(alpha = 0.98f),
                            topLeft = Offset(labelX - 3.dp.toPx(), labelY - 1.dp.toPx()),
                            size = Size(measured.size.width + 6.dp.toPx(), measured.size.height + 2.dp.toPx()),
                            cornerRadius = CornerRadius(4.dp.toPx())
                        )
                        drawRoundRect(
                            color = Color(0xFF38BDF8).copy(alpha = 0.85f),
                            topLeft = Offset(labelX - 3.dp.toPx(), labelY - 1.dp.toPx()),
                            size = Size(measured.size.width + 6.dp.toPx(), measured.size.height + 2.dp.toPx()),
                            cornerRadius = CornerRadius(4.dp.toPx()),
                            style = Stroke(width = 1.dp.toPx())
                        )
                        drawText(
                            textLayoutResult = measured,
                            topLeft = Offset(x = labelX, y = labelY)
                        )
                    }
                }

                // Carboidratos: destaque reforçado para permanecer legível mesmo sem fundo
                val carbLabelStyle = TextStyle(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Black,
                    color = if (isDark) Color(0xFFFFFBEB) else Color(0xFF78350F)
                )
                treatmentData.carbs.filter { it.isValid && it.timestamp in startMs..endMs }.forEach { carb ->
                    val px = xOf(carb.timestamp)
                    if (px in plotLeft..plotRight) {
                        val anchorY = yOf(bgAt(carb.timestamp))
                        val tipY = anchorY + 6.dp.toPx()
                        val baseY = tipY + 11.dp.toPx()
                        val halfW = 7.dp.toPx()
                        val path = Path().apply {
                            moveTo(px, tipY)
                            lineTo(px + halfW, baseY)
                            lineTo(px - halfW, baseY)
                            close()
                        }
                        drawCircle(
                            color = Color(0xFFF59E0B).copy(alpha = 0.24f),
                            radius = 11.dp.toPx(),
                            center = Offset(px, (tipY + baseY) / 2f)
                        )
                        drawPath(path, Color(0xFFF59E0B))
                        drawPath(path, Color.White.copy(alpha = 0.95f), style = Stroke(width = 1.3.dp.toPx(), join = StrokeJoin.Round))

                        val lbl = "${decimalFormatter.to0Decimal(carb.amount)}g"
                        val measured = textMeasurer.measure(lbl, carbLabelStyle)
                        val labelX = (px - measured.size.width / 2f).coerceIn(plotLeft, (plotRight - measured.size.width).coerceAtLeast(plotLeft))
                        val labelY = (baseY + 3.dp.toPx()).coerceAtLeast(0f)

                        drawRoundRect(
                            color = if (isDark) Color(0xFF78350F).copy(alpha = 0.96f) else Color(0xFFFEF3C7).copy(alpha = 0.98f),
                            topLeft = Offset(labelX - 3.dp.toPx(), labelY - 1.dp.toPx()),
                            size = Size(measured.size.width + 6.dp.toPx(), measured.size.height + 2.dp.toPx()),
                            cornerRadius = CornerRadius(4.dp.toPx())
                        )
                        drawRoundRect(
                            color = Color(0xFFFBBF24).copy(alpha = 0.90f),
                            topLeft = Offset(labelX - 3.dp.toPx(), labelY - 1.dp.toPx()),
                            size = Size(measured.size.width + 6.dp.toPx(), measured.size.height + 2.dp.toPx()),
                            cornerRadius = CornerRadius(4.dp.toPx()),
                            style = Stroke(width = 1.dp.toPx())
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
                            start = Offset(ix, safeTop),
                            end = Offset(ix, safeBottom),
                            strokeWidth = 1.8.dp.toPx()
                        )
                    }
                }
            }

            val extraTouchDp = GRAPH_EXTRA_TOUCH_SIDE
            val totalTouchWidthDp = with(density) {
                val baseDp = if (graphWidthPx > 0) graphWidthPx.toDp() else 360.dp
                baseDp + (extraTouchDp * 2)
            }

            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxHeight()
                    .requiredWidth(totalTouchWidthDp)
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextHours = if (zoom != 1f && zoom.isFinite() && zoom > 0f) {
                                (currentWindowHours / zoom).coerceIn(MIN_WINDOW_HOURS, MAX_WINDOW_HOURS)
                            } else {
                                currentWindowHours
                            }
                            if (nextHours != currentWindowHours) {
                                windowHoursFloat = nextHours
                                AimiBrPrefsStore.setGraphHours(nextHours.roundToInt().coerceAtLeast(1))
                            }

                            val extraPx = extraTouchDp.toPx()
                            val graphW = (size.width.toFloat() - extraPx * 2f).coerceAtLeast(1f)
                            val nextSpanMs = (nextHours * 3_600_000L).toLong()
                            val deltaMs = -((pan.x / graphW) * nextSpanMs).toLong()

                            val baseTargetEndMs = currentNowMs + currentSeventyFiveOffset
                            val minAllowedEndMs = (currentNowMs - MAX_PAST_SCROLL_MS + nextSpanMs)
                                .coerceAtMost(currentNowMs + MAX_FUTURE_SCROLL_MS)
                            val maxAllowedEndMs = currentNowMs + MAX_FUTURE_SCROLL_MS

                            val candidateEndMs = (baseTargetEndMs + currentPanOffsetMs + deltaMs)
                                .coerceIn(minAllowedEndMs, maxAllowedEndMs)
                            panOffsetMs = candidateEndMs - baseTargetEndMs
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(
                            onTap = { offset ->
                                val extraPx = extraTouchDp.toPx()
                                val graphW = (size.width.toFloat() - extraPx * 2f).coerceAtLeast(1f)
                                val frac = ((offset.x - extraPx) / graphW).coerceIn(0f, 1f)
                                val sMs = currentStartMs
                                val eMs = currentEndMs
                                val tappedTs = sMs + ((eMs - sMs) * frac).toLong()
                                inspectTimestamp = if (inspectTimestamp != null && abs(tappedTs - inspectTimestamp!!) < 8 * 60_000L) {
                                    null
                                } else {
                                    tappedTs
                                }
                            }
                        )
                    }
            )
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
                flatBorderless = flatBorderless,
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
    flatBorderless: Boolean = false,
) {
    val textMeasurer = rememberTextMeasurer()
    val visIob = remember(iobPoints, startMs, endMs) {
        iobPoints.filter { it.timestamp in startMs..endMs }.sortedBy { it.timestamp }
    }
    val visCob = remember(cobPoints, startMs, endMs) {
        cobPoints.filter { it.timestamp in startMs..endMs }.sortedBy { it.timestamp }
    }

    val stripModifier = if (flatBorderless) {
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(12.dp))
    } else {
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = if (isDark) 0.22f else 0.04f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
    }

    Box(modifier = stripModifier) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val plotLeft = 32.dp.toPx()
            val plotRight = size.width - 8.dp.toPx()
            val plotTop = 6.dp.toPx()
            val plotBottom = size.height - 6.dp.toPx()
            val plotW = (plotRight - plotLeft).coerceAtLeast(1f)
            val plotH = (plotBottom - plotTop).coerceAtLeast(1f)
            val spanMs = (endMs - startMs).coerceAtLeast(1L).toDouble()

            val safeTop = minOf(plotTop, plotBottom)
            val safeBottom = maxOf(plotTop, plotBottom)

            fun xOf(ts: Long): Float = plotLeft + (((ts - startMs) / spanMs) * plotW).toFloat()

            val maxIob = (visIob.maxOfOrNull { abs(it.value) } ?: 2.0).coerceAtLeast(1.0)
            val minIob = (visIob.minOfOrNull { it.value } ?: 0.0).coerceAtMost(0.0)
            val iobSpan = (maxIob - minIob).coerceAtLeast(1.0)
            val zeroY = (plotBottom - (((0.0 - minIob) / iobSpan) * plotH).toFloat()).coerceIn(safeTop, safeBottom)

            drawLine(
                color = txtMuted.copy(alpha = if (flatBorderless) 0.30f else 0.20f),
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
                    y = safeTop
                )
            )

            if (visIob.size >= 2) {
                val linePath = Path()
                val fillPath = Path()
                visIob.forEachIndexed { idx, pt ->
                    val px = xOf(pt.timestamp).coerceIn(plotLeft, plotRight)
                    val py = (plotBottom - (((pt.value - minIob) / iobSpan) * plotH).toFloat()).coerceIn(safeTop, safeBottom)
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
                        colors = listOf(Color(0xFF38BDF8).copy(alpha = if (flatBorderless) 0.34f else 0.26f), Color.Transparent),
                        startY = safeTop,
                        endY = safeBottom
                    )
                )
                drawPath(
                    path = linePath,
                    color = Color(0xFF38BDF8),
                    style = Stroke(width = if (flatBorderless) 2.dp.toPx() else 1.5.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            val maxCob = (visCob.maxOfOrNull { it.value } ?: 20.0).coerceAtLeast(10.0)
            if (visCob.size >= 2) {
                val cobLine = Path()
                val cobFill = Path()
                visCob.forEachIndexed { idx, pt ->
                    val px = xOf(pt.timestamp).coerceIn(plotLeft, plotRight)
                    val py = (plotBottom - ((pt.value / maxCob).coerceIn(0.0, 1.0).toFloat() * plotH)).coerceIn(safeTop, safeBottom)
                    if (idx == 0) {
                        cobLine.moveTo(px, py)
                        cobFill.moveTo(px, safeBottom)
                        cobFill.lineTo(px, py)
                    } else {
                        cobLine.lineTo(px, py)
                        cobFill.lineTo(px, py)
                    }
                    if (idx == visCob.lastIndex) {
                        cobFill.lineTo(px, safeBottom)
                        cobFill.close()
                    }
                }
                drawPath(
                    path = cobFill,
                    brush = Brush.verticalGradient(
                        colors = listOf(Color(0xFFF59E0B).copy(alpha = if (flatBorderless) 0.30f else 0.22f), Color.Transparent),
                        startY = safeTop,
                        endY = safeBottom
                    )
                )
                drawPath(
                    path = cobLine,
                    color = Color(0xFFF59E0B),
                    style = Stroke(width = if (flatBorderless) 1.9.dp.toPx() else 1.4.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            val nowX = xOf(nowMs)
            if (nowX in plotLeft..plotRight) {
                drawLine(
                    color = txtMuted.copy(alpha = 0.45f),
                    start = Offset(nowX, safeTop),
                    end = Offset(nowX, safeBottom),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
                )
            }

            inspectTimestamp?.let { ts ->
                val ix = xOf(ts)
                if (ix in plotLeft..plotRight) {
                    drawLine(
                        color = zoneAccent,
                        start = Offset(ix, safeTop),
                        end = Offset(ix, safeBottom),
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
                else Color.White.copy(alpha = if (isDark) 0.08f else 0.40f)
            )
            .border(
                width = 1.dp,
                color = if (active) accent.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.12f),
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