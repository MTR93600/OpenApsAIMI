package app.aaps.ui.compose.dashboard.aimibrasil

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LocalDining
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.StarOutline
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.Vaccines
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TrendArrow
import app.aaps.ui.compose.dashboard.GlassCgmLinkStatus
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
internal enum class AimiBrMetricItem(val id: String, val label: String) {
    STEPS_HR("steps_hr", "Passos / FC"),
    IOB("iob", "IOB"),
    BASAL("basal", "Basal"),
    CARBO("carbo", "Carboidratos"),
    SENS("sens", "Sensibilidade"),
    TARGET("target", "Alvo"),
    LAST_BOLUS("last_bolus", "Último bolus");

    companion object {
        val defaultOrder: List<AimiBrMetricItem> = listOf(STEPS_HR, IOB, BASAL, CARBO, SENS, TARGET)
    }
}

internal enum class AimiBrSideActionItem(val id: String, val label: String) {
    MEAL_ADVISOR("meal_advisor", "Sugestão AIMI"),
    CONTEXT("context", "Contexto"),
    AIMI_TOOLS("aimi_tools", "AIMI"),
    BOLUS("bolus", "Bolus (Calculadora)"),
    INSULIN("insulin", "Insulina");

    companion object {
        val defaultOrder: List<AimiBrSideActionItem> = listOf(MEAL_ADVISOR, CONTEXT, AIMI_TOOLS, BOLUS)
    }
}

private fun TrendArrow?.toAngleDegrees(): Float? = when (this) {
    TrendArrow.TRIPLE_UP -> -90f
    TrendArrow.DOUBLE_UP -> -75f
    TrendArrow.SINGLE_UP -> -50f
    TrendArrow.FORTY_FIVE_UP -> -25f
    TrendArrow.FLAT -> 0f
    TrendArrow.FORTY_FIVE_DOWN -> 25f
    TrendArrow.SINGLE_DOWN -> 55f
    TrendArrow.DOUBLE_DOWN -> 75f
    TrendArrow.TRIPLE_DOWN -> 90f
    else -> null
}

private fun TrendArrow?.extraChevronLines(): Int = when (this) {
    TrendArrow.DOUBLE_UP, TrendArrow.DOUBLE_DOWN -> 1
    TrendArrow.TRIPLE_UP, TrendArrow.TRIPLE_DOWN -> 2
    else -> 0
}

@Composable
internal fun AimiBrasilStatusCard(
    state: AimiBrUiState,
    pumpStatus: AimiBrPumpStatusLine? = null,
    isDark: Boolean,
    nowMs: Long,
    commands: AimiBrHeroCommands,
    onOpenTools: () -> Unit,
    currentBgValue: Float = state.currentBg.replace(",", ".").toFloatOrNull() ?: 0f,
    lowLine: Float = 70f,
    highLine: Float = 180f,
    isMmol: Boolean = false,
    onOpenMealAdvisor: () -> Unit = commands::openMealAdvisor,
    onOpenAimiContext: () -> Unit = commands::openAimiContext,
    visualStyle: AimiBrVisualStyle = AimiBrVisualStyle.NEUTRAL,
    onChangeVisualStyle: (AimiBrVisualStyle) -> Unit = {},
    activeMetrics: List<AimiBrMetricItem> = AimiBrMetricItem.defaultOrder,
    onChangeActiveMetrics: (List<AimiBrMetricItem>) -> Unit = {},
    activeSideButtons: List<AimiBrSideActionItem> = AimiBrSideActionItem.defaultOrder,
    onChangeActiveSideButtons: (List<AimiBrSideActionItem>) -> Unit = {},
    isImmersive: Boolean = false,
    onToggleImmersive: () -> Unit = {},
) {
    var topExpanded: Boolean by rememberSaveable { mutableStateOf(true) }
    var showIobDialog: Boolean by remember { mutableStateOf(false) }
    var showSensDialog: Boolean by remember { mutableStateOf(false) }
    var showUnifiedMenuDialog: Boolean by remember { mutableStateOf(false) }

    val stale: Boolean = GlassCgmLinkStatus.isStale(state.isGlucoseActual, state.glucoseTimestampMs, nowMs)
    val zone: AimiBrGlucoseZone = classifyAimiBrZone(currentBgValue, stale, lowLine, highLine, isMmol)
    val pal: AimiBrZoneColors = zone.zoneColors()

    val coreAnimState: State<Color> = animateColorAsState(pal.core, tween(500), label = "core")
    val glowAnimState: State<Color> = animateColorAsState(pal.glow, tween(500), label = "glow")

    val coreAnim: Color = coreAnimState.value
    val glowAnim: Color = glowAnimState.value

    val infiniteTransition = rememberInfiniteTransition(label = "carbBlink")
    val carbPulseState: State<Float> = infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "carbPulseAlpha"
    )
    val carbPulseAlpha: Float = carbPulseState.value

    val txtPrimary: Color = if (isDark) Color(0xFFF1F5F9) else Color(0xFF0F172A)
    val txtMuted: Color = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)
    val pumpLabelStr = "Bomba"
    val insulinLabelStr = "Insulina"
    val sensorLabelStr = "Sensor"

    val pumpAgeValue: String = pumpStatus?.siteAgeText?.takeIf { it.isNotBlank() } ?: state.cannulaAge.ifBlank { "--" }
    val insulinUnitsValue: String = pumpStatus?.reservoirText?.takeIf { it.isNotBlank() } ?: state.insulinAge.ifBlank { "--" }
    val sensorAgeValue: String = pumpStatus?.sensorAgeText?.takeIf { it.isNotBlank() } ?: state.sensorAge.ifBlank { "--" }

    val numericTimeAgo: String = remember(state.glucoseTimestampMs, nowMs, state.timeAgo) {
        val ts = state.glucoseTimestampMs
        if (ts != null && ts > 0L) {
            val elapsedMin = ((nowMs - ts) / 60_000L).coerceAtLeast(0L)
            when {
                elapsedMin >= 60L -> "${elapsedMin / 60L}h${(elapsedMin % 60L).toString().padStart(2, '0')}m"
                else -> "${elapsedMin}m"
            }
        } else {
            val digits = state.timeAgo.filter { it.isDigit() }
            when {
                state.timeAgo.contains("-") || state.timeAgo.isBlank() -> "--"
                digits.isNotEmpty() -> "${digits}m"
                else -> "0m"
            }
        }
    }

    val cleanDelta: String = remember(state.deltaText) {
        state.deltaText.replace("\u0394", "").trim()
    }

    val pumpTint: Color = when {
        pumpStatus?.unreachableText != null -> Color(0xFFEF4444)
        pumpStatus?.siteAgeWarning == true -> Color(0xFFF59E0B)
        else -> Color(0xFF38BDF8)
    }
    val insulinTint: Color = when {
        pumpStatus?.unreachableText != null -> Color(0xFFEF4444)
        else -> Color(0xFF38BDF8)
    }
    val sensorTint: Color = when {
        pumpStatus?.sensorAgeWarning == true -> Color(0xFFF97316)
        else -> Color(0xFF22C55E)
    }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val topBarSidePadding = if (isImmersive) 44.dp else 12.dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .aimiBrSurface(isDark = isDark, style = visualStyle, zoneAccent = coreAnim, radius = 18.dp)
                .padding(start = topBarSidePadding, end = topBarSidePadding, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (topExpanded) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DeviceBadgeCustom(
                        iconContent = { MedtrumPatchGraphic() },
                        label = pumpLabelStr,
                        value = pumpAgeValue,
                        valueColor = pumpTint,
                        labelColor = txtMuted,
                        onClick = commands::openPump,
                        onLong = commands::openCannula
                    )
                    DeviceBadgeCustom(
                        iconContent = {
                            Icon(
                                imageVector = Icons.Default.WaterDrop,
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(22.dp)
                            )
                        },
                        label = insulinLabelStr,
                        value = insulinUnitsValue,
                        valueColor = insulinTint,
                        labelColor = txtMuted,
                        onClick = commands::openLoopDashboard
                    )
                    DeviceBadgeCustom(
                        iconContent = { RoundWhiteSensorGraphic() },
                        label = sensorLabelStr,
                        value = sensorAgeValue,
                        valueColor = sensorTint,
                        labelColor = txtMuted,
                        onClick = commands::openSensorInsert,
                        onLong = commands::openSensorQuality
                    )
                }
            } else {
                Text(
                    text = "$pumpLabelStr: $pumpAgeValue \u2022 $insulinLabelStr: $insulinUnitsValue \u2022 $sensorLabelStr: $sensorAgeValue",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = txtMuted,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (topExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = txtMuted,
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .clickable { topExpanded = !topExpanded }
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .aimiBrSurface(isDark = isDark, style = visualStyle, zoneAccent = coreAnim, radius = 22.dp)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { commands.openProfile() }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.StarOutline,
                        contentDescription = null,
                        tint = Color(0xFFF59E0B),
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = state.profileName,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = txtPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { commands.openLoop() }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Sync,
                        contentDescription = null,
                        tint = if (state.loopIsRunning) Color(0xFF10B981) else Color(0xFFEF4444),
                        modifier = Modifier.size(22.dp)
                    )
                    val loopLabel: String = when (state.loopMode) {
                        RM.Mode.SUPER_BOLUS -> "Super Bolus"
                        RM.Mode.DISCONNECTED_PUMP -> "Bomba desconectada"
                        RM.Mode.SUSPENDED_BY_PUMP -> "Suspenso pela bomba"
                        RM.Mode.SUSPENDED_BY_USER,
                        RM.Mode.SUSPENDED_BY_DST -> "Loop suspenso"
                        RM.Mode.CLOSED_LOOP_LGS -> "Closed Loop (LGS)"
                        RM.Mode.OPEN_LOOP -> "Open Loop"
                        RM.Mode.DISABLED_LOOP -> "Loop desativado"
                        else -> "Closed Loop"
                    }
                    Text(
                        text = loopLabel,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = txtPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val tirInPct: Float = (state.tir?.inRangePct ?: 0f).coerceIn(0f, 100f)
                val tirLowPct: Float = (state.tir?.belowPct ?: 0f).coerceIn(0f, 100f)
                val tirHighPct: Float = (state.tir?.abovePct ?: 0f).coerceIn(0f, 100f)
                val tirTotal: Float = (tirInPct + tirLowPct + tirHighPct).takeIf { it > 0f } ?: 100f
                val tirPct: Int = tirInPct.roundToInt()
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(start = 2.dp)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { commands.openStatsScreen() }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    ) {
                        Text("TIR", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = txtMuted)
                        Spacer(Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .width(18.dp)
                                .height(145.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (isDark) Color(0xFF1E242E) else Color(0xFFE2E8F0))
                                .border(1.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                        ) {
                            if (state.tir != null && (tirInPct + tirLowPct + tirHighPct) > 0f) {
                                Column(modifier = Modifier.fillMaxSize()) {
                                    val highWeight = (tirHighPct / tirTotal).coerceAtLeast(0f)
                                    if (highWeight > 0.005f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .weight(highWeight)
                                                .background(
                                                    Brush.verticalGradient(
                                                        listOf(Color(0xFFFBBF24), Color(0xFFD97706))
                                                    )
                                                )
                                        )
                                    }
                                    val inWeight = (tirInPct / tirTotal).coerceAtLeast(0f)
                                    if (inWeight > 0.005f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .weight(inWeight)
                                                .background(
                                                    Brush.verticalGradient(
                                                        listOf(Color(0xFF10B981), Color(0xFF0E7A4D))
                                                    )
                                                )
                                        )
                                    }
                                    val lowWeight = (tirLowPct / tirTotal).coerceAtLeast(0f)
                                    if (lowWeight > 0.005f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .weight(lowWeight)
                                                .background(
                                                    Brush.verticalGradient(
                                                        listOf(Color(0xFFEF4444), Color(0xFFB91C1C))
                                                    )
                                                )
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = if (state.tir != null) "$tirPct%" else "--",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = txtPrimary,
                            modifier = Modifier.clickable { commands.openStatsScreen() }
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(
                                    when (visualStyle) {
                                        AimiBrVisualStyle.NEUTRAL -> Color.White.copy(alpha = 0.12f)
                                        AimiBrVisualStyle.DYNAMIC_BG -> coreAnim.copy(alpha = 0.35f)
                                        AimiBrVisualStyle.LIQUID_GLASS -> Color(0xFF38BDF8).copy(alpha = 0.35f)
                                    }
                                )
                                .clickable { showUnifiedMenuDialog = true }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Personalizar",
                                tint = when (visualStyle) {
                                    AimiBrVisualStyle.NEUTRAL -> txtMuted
                                    AimiBrVisualStyle.DYNAMIC_BG -> glowAnim
                                    AimiBrVisualStyle.LIQUID_GLASS -> Color(0xFF38BDF8)
                                },
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
                val arrowAngle: Float? = state.trendArrow.toAngleDegrees()
                val extraLines: Int = state.trendArrow.extraChevronLines()
                val ringColor: Color = coreAnim
                val accentColor: Color = glowAnim
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(200.dp)
                        .clickable { commands.openBgSourceSettings() }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val outerRadius = size.minDimension * 0.405f
                        val ringStroke = 15.dp.toPx()
                        drawCircle(
                            color = Color.Black.copy(alpha = if (isDark) 0.32f else 0.08f),
                            radius = outerRadius,
                            center = center,
                            style = Stroke(width = ringStroke + 2.dp.toPx())
                        )
                        drawCircle(
                            brush = Brush.sweepGradient(
                                colors = listOf(
                                    ringColor.copy(alpha = if (isDark) 0.18f else 0.14f),
                                    accentColor.copy(alpha = if (isDark) 0.24f else 0.18f),
                                    ringColor.copy(alpha = if (isDark) 0.16f else 0.12f),
                                    accentColor.copy(alpha = if (isDark) 0.24f else 0.18f),
                                    ringColor.copy(alpha = if (isDark) 0.18f else 0.14f)
                                ),
                                center = center
                            ),
                            radius = outerRadius,
                            center = center,
                            style = Stroke(width = ringStroke)
                        )
                        drawCircle(
                            color = accentColor.copy(alpha = 0.16f),
                            radius = outerRadius + ringStroke / 2f,
                            center = center,
                            style = Stroke(width = 0.75.dp.toPx())
                        )
                        drawCircle(
                            color = Color.Black.copy(alpha = 0.20f),
                            radius = outerRadius - ringStroke / 2f,
                            center = center,
                            style = Stroke(width = 0.75.dp.toPx())
                        )
                        if (!stale && arrowAngle != null) {
                            val clampedAngle = arrowAngle.coerceIn(-90f, 90f)
                            val arcStroke = 17.dp.toPx()
                            val sweep = 64f
                            val startAngle = clampedAngle - (sweep / 2f)
                            drawArc(
                                color = accentColor.copy(alpha = 0.45f),
                                startAngle = startAngle,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = Offset(center.x - outerRadius, center.y - outerRadius),
                                size = Size(outerRadius * 2f, outerRadius * 2f),
                                style = Stroke(width = arcStroke + 6.dp.toPx(), cap = StrokeCap.Round)
                            )
                            drawArc(
                                color = accentColor,
                                startAngle = startAngle,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = Offset(center.x - outerRadius, center.y - outerRadius),
                                size = Size(outerRadius * 2f, outerRadius * 2f),
                                style = Stroke(width = arcStroke, cap = StrokeCap.Round)
                            )
                            drawArc(
                                color = Color.White.copy(alpha = 0.40f),
                                startAngle = startAngle + 6f,
                                sweepAngle = sweep - 12f,
                                useCenter = false,
                                topLeft = Offset(center.x - outerRadius, center.y - outerRadius),
                                size = Size(outerRadius * 2f, outerRadius * 2f),
                                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                            )
                            val rad = clampedAngle * (PI.toFloat() / 180f)
                            val ringOuterEdge = outerRadius + (arcStroke / 2f)
                            val baseDist = ringOuterEdge + 1.dp.toPx()
                            val tipDist = ringOuterEdge + 14.5.dp.toPx()
                            val headSpread = 8.8f * (PI.toFloat() / 180f)
                            val tip = Offset(
                                x = center.x + tipDist * cos(rad),
                                y = center.y + tipDist * sin(rad)
                            )
                            val baseLeft = Offset(
                                x = center.x + baseDist * cos(rad - headSpread),
                                y = center.y + baseDist * sin(rad - headSpread)
                            )
                            val baseRight = Offset(
                                x = center.x + baseDist * cos(rad + headSpread),
                                y = center.y + baseDist * sin(rad + headSpread)
                            )
                            val arrowPath = Path().apply {
                                moveTo(tip.x, tip.y)
                                lineTo(baseRight.x, baseRight.y)
                                lineTo(baseLeft.x, baseLeft.y)
                                close()
                            }
                            drawPath(path = arrowPath, color = accentColor)

                            val wingAngle = 15f * (PI.toFloat() / 180f)
                            for (lineIdx in 1..extraLines) {
                                val offsetPx = (lineIdx * 4.5f).dp.toPx()
                                val lineAlpha = if (lineIdx == 1) 0.88f else 0.58f
                                val extTip = Offset(
                                    x = center.x + (tipDist + offsetPx) * cos(rad),
                                    y = center.y + (tipDist + offsetPx) * sin(rad)
                                )
                                val extBaseLeft = Offset(
                                    x = center.x + (baseDist + offsetPx) * cos(rad - headSpread),
                                    y = center.y + (baseDist + offsetPx) * sin(rad - headSpread)
                                )
                                val extBaseRight = Offset(
                                    x = center.x + (baseDist + offsetPx) * cos(rad + headSpread),
                                    y = center.y + (baseDist + offsetPx) * sin(rad + headSpread)
                                )
                                val extWingLeft = Offset(
                                    x = center.x + (ringOuterEdge + offsetPx) * cos(rad - wingAngle),
                                    y = center.y + (ringOuterEdge + offsetPx) * sin(rad - wingAngle)
                                )
                                val extWingRight = Offset(
                                    x = center.x + (ringOuterEdge + offsetPx) * cos(rad + wingAngle),
                                    y = center.y + (ringOuterEdge + offsetPx) * sin(rad + wingAngle)
                                )
                                val contourPath = Path().apply {
                                    moveTo(extWingLeft.x, extWingLeft.y)
                                    lineTo(extBaseLeft.x, extBaseLeft.y)
                                    lineTo(extTip.x, extTip.y)
                                    lineTo(extBaseRight.x, extBaseRight.y)
                                    lineTo(extWingRight.x, extWingRight.y)
                                }
                                drawPath(
                                    path = contourPath,
                                    color = accentColor.copy(alpha = lineAlpha),
                                    style = Stroke(
                                        width = 2.2.dp.toPx(),
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round
                                    )
                                )
                            }
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = numericTimeAgo,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (stale) Color(0xFFFFCDD2) else txtPrimary.copy(alpha = 0.85f)
                        )
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = state.currentBg,
                                style = TextStyle(
                                    fontSize = 48.sp,
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = (-1.5).sp,
                                    lineHeight = 48.sp,
                                    drawStyle = Stroke(width = 3.2f, join = StrokeJoin.Round)
                                ),
                                color = Color.Black.copy(alpha = 0.88f)
                            )
                            Text(
                                text = state.currentBg,
                                fontSize = 48.sp,
                                fontWeight = FontWeight.Black,
                                color = if (stale) txtMuted else accentColor,
                                textDecoration = if (stale) TextDecoration.LineThrough else null,
                                letterSpacing = (-1.5).sp,
                                lineHeight = 48.sp
                            )
                        }
                        Text(
                            text = "\u0394 $cleanDelta ${state.unit}",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = txtPrimary.copy(alpha = 0.92f)
                        )
                    }
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(end = 2.dp)
                ) {
                    activeSideButtons.take(4).forEach { sideItem ->
                        when (sideItem) {
                            AimiBrSideActionItem.MEAL_ADVISOR -> {
                                GlassWideActionBtn(
                                    icon = Icons.Default.CameraAlt,
                                    label = "Sugestão AIMI",
                                    accent = Color(0xFF38BDF8),
                                    isDark = isDark,
                                    visualStyle = visualStyle,
                                    zoneAccent = coreAnim,
                                    onClick = onOpenMealAdvisor
                                )
                            }
                            AimiBrSideActionItem.CONTEXT -> {
                                GlassWideActionBtn(
                                    icon = Icons.Default.LocationOn,
                                    label = "Contexto",
                                    accent = Color(0xFF94A3B8),
                                    isDark = isDark,
                                    visualStyle = visualStyle,
                                    zoneAccent = coreAnim,
                                    onClick = onOpenAimiContext
                                )
                            }
                            AimiBrSideActionItem.AIMI_TOOLS -> {
                                GlassWideActionBtn(
                                    icon = Icons.Default.Settings,
                                    label = "AIMI",
                                    accent = Color(0xFFF59E0B),
                                    isDark = isDark,
                                    visualStyle = visualStyle,
                                    zoneAccent = coreAnim,
                                    onClick = onOpenTools
                                )
                            }
                            AimiBrSideActionItem.BOLUS -> {
                                GlassWideActionBtn(
                                    icon = Icons.Default.Calculate,
                                    label = "Bolus",
                                    accent = Color(0xFF22C55E),
                                    isDark = isDark,
                                    visualStyle = visualStyle,
                                    zoneAccent = coreAnim,
                                    onClick = commands::openCalculator
                                )
                            }
                            AimiBrSideActionItem.INSULIN -> {
                                GlassWideActionBtn(
                                    icon = Icons.Default.Vaccines,
                                    label = "Insulina",
                                    accent = Color(0xFF38BDF8),
                                    isDark = isDark,
                                    visualStyle = visualStyle,
                                    zoneAccent = coreAnim,
                                    onClick = commands::openInsulin
                                )
                            }
                        }
                    }
                }
            }
            val rows = activeMetrics.chunked(3)
            if (rows.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rows.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            rowItems.forEach { metric ->
                                AimiBrMetricCardItem(
                                    item = metric,
                                    state = state,
                                    isDark = isDark,
                                    visualStyle = visualStyle,
                                    zoneAccent = coreAnim,
                                    txtPrimary = txtPrimary,
                                    txtMuted = txtMuted,
                                    carbPulseAlpha = carbPulseAlpha,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                    onOpenStats = commands::openStatsScreen,
                                    onOpenIob = { showIobDialog = true },
                                    onOpenBasal = commands::openBasal,
                                    onOpenCarbs = commands::openInsulin,
                                    onOpenSens = { showSensDialog = true },
                                    onOpenTarget = commands::openFullTempTarget,
                                    onLongEdit = { showUnifiedMenuDialog = true }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showUnifiedMenuDialog) {
        AlertDialog(
            onDismissRequest = { showUnifiedMenuDialog = false },
            title = {
                Text("Personalizar painel", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        "Estilo visual",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = txtPrimary
                    )
                    AimiBrVisualStyle.entries.forEach { option ->
                        val selected: Boolean = option == visualStyle
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onChangeVisualStyle(option) }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { onChangeVisualStyle(option) }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(option.name, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    text = when (option) {
                                        AimiBrVisualStyle.NEUTRAL -> "Fundo neutro com anel na cor da glicemia"
                                        AimiBrVisualStyle.DYNAMIC_BG -> "Cores dinâmicas pela glicemia"
                                        AimiBrVisualStyle.LIQUID_GLASS -> "Efeito vidro líquido"
                                    },
                                    fontSize = 11.sp,
                                    color = txtMuted
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onToggleImmersive() }
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Modo imersivo (Full Screen)",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Remove barras pretas mantendo o alinhamento",
                                fontSize = 11.sp,
                                color = txtMuted
                            )
                        }
                        Switch(
                            checked = isImmersive,
                            onCheckedChange = { onToggleImmersive() }
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                    Text(
                        "Botões laterais (até 4 • escolha e ordene)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = txtPrimary
                    )
                    val allSideOrdered = activeSideButtons + AimiBrSideActionItem.entries.filter { it !in activeSideButtons }
                    allSideOrdered.forEach { sideItem ->
                        val isChecked: Boolean = sideItem in activeSideButtons
                        val idx: Int = activeSideButtons.indexOf(sideItem)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    if (isChecked) {
                                        onChangeActiveSideButtons(activeSideButtons - sideItem)
                                    } else if (activeSideButtons.size < 4) {
                                        onChangeActiveSideButtons(activeSideButtons + sideItem)
                                    }
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Checkbox(
                                    checked = isChecked,
                                    enabled = isChecked || activeSideButtons.size < 4,
                                    onCheckedChange = { checked ->
                                        if (checked && activeSideButtons.size < 4) {
                                            onChangeActiveSideButtons(activeSideButtons + sideItem)
                                        } else if (!checked) {
                                            onChangeActiveSideButtons(activeSideButtons - sideItem)
                                        }
                                    }
                                )
                                Text(sideItem.label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (isChecked) {
                                Row {
                                    IconButton(
                                        onClick = {
                                            if (idx > 0) {
                                                val list = activeSideButtons.toMutableList()
                                                val moved = list.removeAt(idx)
                                                list.add(idx - 1, moved)
                                                onChangeActiveSideButtons(list)
                                            }
                                        },
                                        enabled = idx > 0,
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Default.KeyboardArrowUp, null, modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            if (idx < activeSideButtons.lastIndex) {
                                                val list = activeSideButtons.toMutableList()
                                                val moved = list.removeAt(idx)
                                                list.add(idx + 1, moved)
                                                onChangeActiveSideButtons(list)
                                            }
                                        },
                                        enabled = idx < activeSideButtons.lastIndex,
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Default.KeyboardArrowDown, null, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                    Text(
                        "Cartões inferiores (3 por linha • escolha e ordene)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = txtPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    val allOrdered = activeMetrics + AimiBrMetricItem.entries.filter { it !in activeMetrics }
                    allOrdered.forEach { item ->
                        val isChecked: Boolean = item in activeMetrics
                        val idx: Int = activeMetrics.indexOf(item)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    onChangeActiveMetrics(if (isChecked) activeMetrics - item else activeMetrics + item)
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        onChangeActiveMetrics(if (checked) activeMetrics + item else activeMetrics - item)
                                    }
                                )
                                Text(item.label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (isChecked) {
                                Row {
                                    IconButton(
                                        onClick = {
                                            if (idx > 0) {
                                                val list = activeMetrics.toMutableList()
                                                val moved = list.removeAt(idx)
                                                list.add(idx - 1, moved)
                                                onChangeActiveMetrics(list)
                                            }
                                        },
                                        enabled = idx > 0,
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Default.KeyboardArrowUp, null, modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(
                                        onClick = {
                                            if (idx < activeMetrics.lastIndex) {
                                                val list = activeMetrics.toMutableList()
                                                val moved = list.removeAt(idx)
                                                list.add(idx + 1, moved)
                                                onChangeActiveMetrics(list)
                                            }
                                        },
                                        enabled = idx < activeMetrics.lastIndex,
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(Icons.Default.KeyboardArrowDown, null, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showUnifiedMenuDialog = false }) {
                    Text("Concluir", fontWeight = FontWeight.Bold)
                }
            }
        )
    }
    if (showIobDialog) {
        AlertDialog(
            onDismissRequest = { showIobDialog = false },
            title = {
                Text("Detalhes do IOB", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Bolus IOB: ${state.bolusIobText}", fontSize = 15.sp)
                    Text("Basal IOB: ${state.basalIobText}", fontSize = 15.sp)
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("IOB Total: ${state.iobText}", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                }
            },
            confirmButton = {
                TextButton(onClick = { showIobDialog = false }) { Text("OK", fontWeight = FontWeight.Bold) }
            }
        )
    }
    if (showSensDialog) {
        AlertDialog(
            onDismissRequest = { showSensDialog = false },
            title = {
                Text("Sensibilidade (ISF)", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Autosens: ${state.autosensRatioText}", fontSize = 14.sp)
                    Text("ISF Perfil: ${state.profileIsfText}", fontSize = 14.sp)
                    Text("ISF Variável: ${state.variableIsfText}", fontSize = 14.sp)
                    Text("Autosens Algoritmo: ${state.algorithmAutosensText}", fontSize = 14.sp)
                    Text("ISF Médio: ${state.averageIsfText}", fontSize = 14.sp, textAlign = TextAlign.Center)
                }
            },
            confirmButton = {
                TextButton(onClick = { showSensDialog = false }) { Text("OK", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showSensDialog = false }) { Text("Cancelar") }
            }
        )
    }
}
@Composable
private fun AimiBrMetricCardItem(
    item: AimiBrMetricItem,
    state: AimiBrUiState,
    isDark: Boolean,
    visualStyle: AimiBrVisualStyle,
    zoneAccent: Color,
    txtPrimary: Color,
    txtMuted: Color,
    carbPulseAlpha: Float,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onOpenStats: () -> Unit,
    onOpenIob: () -> Unit,
    onOpenBasal: () -> Unit,
    onOpenCarbs: () -> Unit,
    onOpenSens: () -> Unit,
    onOpenTarget: () -> Unit,
    onLongEdit: () -> Unit,
) {
    val fontSize = if (compact) 10.5.sp else 12.sp
    when (item) {
        AimiBrMetricItem.STEPS_HR -> {
            GlassGridMetricCard(
                modifier = modifier,
                isDark = isDark,
                visualStyle = visualStyle,
                zoneAccent = zoneAccent,
                leadingContent = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.DirectionsWalk, null, tint = Color(0xFF38BDF8), modifier = Modifier.size(14.dp))
                        Text(state.stepsText, fontSize = fontSize, fontWeight = FontWeight.Bold, color = txtPrimary, maxLines = 1)
                        Icon(Icons.Default.Favorite, null, tint = Color(0xFFF43F5E), modifier = Modifier.size(12.dp))
                        Text("| ${state.hrText}", fontSize = fontSize, fontWeight = FontWeight.Bold, color = txtPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                onClick = onOpenStats,
                onLongClick = onLongEdit
            )
        }
        AimiBrMetricItem.IOB -> {
            GlassGridMetricCard(
                modifier = modifier,
                isDark = isDark,
                visualStyle = visualStyle,
                zoneAccent = zoneAccent,
                icon = Icons.Default.WaterDrop,
                iconTint = Color(0xFF38BDF8),
                label = if (compact) "" else "IOB:",
                value = state.iobText,
                txtColor = txtPrimary,
                compact = compact,
                onClick = onOpenIob,
                onLongClick = onLongEdit
            )
        }
        AimiBrMetricItem.BASAL -> {
            val topBasalText = if (compact) state.basalPercentText else "Basal: ${state.basalPercentText}"
            Box(
                modifier = modifier
                    .height(46.dp)
                    .aimiBrSurface(isDark = isDark, style = visualStyle, zoneAccent = zoneAccent, radius = 12.dp)
                    .combinedClickable(onClick = onOpenBasal, onLongClick = onLongEdit)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Default.Medication, null, tint = Color(0xFF818CF8), modifier = Modifier.size(15.dp))
                    Column(verticalArrangement = Arrangement.Center) {
                        Text(
                            text = topBasalText,
                            fontSize = fontSize,
                            fontWeight = FontWeight.ExtraBold,
                            color = txtPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 12.sp
                        )
                        Text(
                            text = "(${state.basalRateText})",
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = txtMuted,
                            maxLines = 1,
                            lineHeight = 10.5.sp
                        )
                    }
                }
            }
        }
        AimiBrMetricItem.CARBO -> {
            val hasCarbsReq: Boolean = state.lastCarbsText.contains("Req", ignoreCase = true) && !state.lastCarbsText.contains("0")
            val carbBlinkColor: Color = if (hasCarbsReq) Color(0xFFF59E0B).copy(alpha = carbPulseAlpha) else Color(0xFFF59E0B).copy(alpha = 0.35f)
            val carbBgAlpha: Float = if (hasCarbsReq) carbPulseAlpha * 0.25f else 0.08f
            val carbsPrefix = "Carbos:"
            Box(
                modifier = modifier
                    .height(46.dp)
                    .aimiBrSurface(isDark = isDark, style = visualStyle, zoneAccent = Color(0xFFF59E0B), radius = 12.dp)
                    .background(Color(0xFFF59E0B).copy(alpha = carbBgAlpha))
                    .border(
                        width = if (hasCarbsReq) 1.5.dp else 1.dp,
                        color = carbBlinkColor,
                        shape = RoundedCornerShape(12.dp)
                    )
                    .combinedClickable(onClick = onOpenCarbs, onLongClick = onLongEdit)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Default.LocalDining, null, tint = Color(0xFFF59E0B), modifier = Modifier.size(15.dp))
                    Column(verticalArrangement = Arrangement.Center) {
                        Text(
                            text = if (compact) state.activeCobText else "$carbsPrefix ${state.activeCobText}",
                            fontSize = fontSize,
                            fontWeight = FontWeight.ExtraBold,
                            color = txtPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 12.sp
                        )
                        Text(
                            text = "(${state.lastCarbsText})",
                            fontSize = 9.5.sp,
                            fontWeight = if (hasCarbsReq) FontWeight.Bold else FontWeight.Medium,
                            color = if (hasCarbsReq) Color(0xFFFBBF24) else txtMuted,
                            maxLines = 1,
                            lineHeight = 10.5.sp
                        )
                    }
                }
            }
        }
        AimiBrMetricItem.SENS -> {
            val isfMainText = state.isfInlineText.substringBefore("(").trim()
            Box(
                modifier = modifier
                    .height(46.dp)
                    .aimiBrSurface(isDark = isDark, style = visualStyle, zoneAccent = zoneAccent, radius = 12.dp)
                    .combinedClickable(onClick = onOpenSens, onLongClick = onLongEdit)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Default.Speed, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(15.dp))
                    Column(verticalArrangement = Arrangement.Center) {
                        Text(
                            text = if (compact) isfMainText else "ISF: $isfMainText",
                            fontSize = fontSize,
                            fontWeight = FontWeight.ExtraBold,
                            color = txtPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 12.sp
                        )
                        Text(
                            text = "(${state.autosensRatioText})",
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = txtMuted,
                            maxLines = 1,
                            lineHeight = 10.5.sp
                        )
                    }
                }
            }
        }
        AimiBrMetricItem.TARGET -> {
            val targetDisplay: String = if (state.isTempTargetActive && state.tempTargetRemainingText.isNotBlank()) {
                "${state.tempTargetText} (${state.tempTargetRemainingText})"
            } else {
                state.tempTargetText
            }
            GlassGridMetricCard(
                modifier = modifier,
                isDark = isDark,
                visualStyle = visualStyle,
                zoneAccent = if (state.isTempTargetActive) Color(0xFFF59E0B) else zoneAccent,
                icon = Icons.Default.TrackChanges,
                iconTint = if (state.isTempTargetActive) Color(0xFFF59E0B) else Color(0xFF94A3B8),
                label = if (compact) "" else "Alvo:",
                value = targetDisplay,
                txtColor = if (state.isTempTargetActive) Color(0xFFFBBF24) else txtPrimary,
                compact = compact,
                onClick = onOpenTarget,
                onLongClick = onLongEdit
            )
        }
        AimiBrMetricItem.LAST_BOLUS -> {
            GlassGridMetricCard(
                modifier = modifier,
                isDark = isDark,
                visualStyle = visualStyle,
                zoneAccent = zoneAccent,
                icon = Icons.Default.Vaccines,
                iconTint = Color(0xFF38BDF8),
                label = if (compact) "" else "Bolus:",
                value = state.lastBolusText,
                txtColor = txtPrimary,
                compact = compact,
                onClick = onOpenCarbs,
                onLongClick = onLongEdit
            )
        }
    }
}
@Composable
private fun GlassGridMetricCard(
    modifier: Modifier = Modifier,
    isDark: Boolean,
    visualStyle: AimiBrVisualStyle,
    zoneAccent: Color,
    icon: ImageVector? = null,
    iconTint: Color = zoneAccent,
    label: String = "",
    value: String = "",
    txtColor: Color = Color.White,
    compact: Boolean = false,
    leadingContent: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    Box(
        modifier = modifier
            .height(46.dp)
            .aimiBrSurface(isDark = isDark, style = visualStyle, zoneAccent = zoneAccent, radius = 12.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = if (compact) 7.dp else 9.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (leadingContent != null) {
            leadingContent()
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (icon != null) {
                    Icon(icon, null, tint = iconTint, modifier = Modifier.size(15.dp))
                }
                if (label.isNotEmpty()) {
                    Text(label, fontSize = 11.sp, color = txtColor.copy(alpha = 0.75f), maxLines = 1, softWrap = false)
                }
                Text(value, fontSize = if (compact) 11.sp else 12.sp, fontWeight = FontWeight.ExtraBold, color = txtColor, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
@Composable
private fun DeviceBadgeCustom(
    iconContent: @Composable () -> Unit,
    label: String,
    value: String,
    valueColor: Color,
    labelColor: Color,
    onClick: () -> Unit,
    onLong: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(horizontal = 4.dp, vertical = 2.dp)
    ) {
        iconContent()
        Column {
            Text(label, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, color = labelColor, lineHeight = 10.sp)
            Text(value, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, color = valueColor, maxLines = 1, lineHeight = 15.sp)
        }
    }
}
@Composable
private fun MedtrumPatchGraphic() {
    Canvas(modifier = Modifier.size(26.dp)) {
        val w = size.width
        val h = size.height
        drawRoundRect(
            color = Color(0xFFF1F5F9),
            topLeft = Offset(w * 0.05f, h * 0.18f),
            size = Size(w * 0.90f, h * 0.64f),
            cornerRadius = CornerRadius(w * 0.28f, h * 0.28f)
        )
        drawRoundRect(
            color = Color(0xFF94A3B8),
            topLeft = Offset(w * 0.05f, h * 0.18f),
            size = Size(w * 0.90f, h * 0.64f),
            cornerRadius = CornerRadius(w * 0.28f, h * 0.28f),
            style = Stroke(width = 1.5f)
        )
        drawRoundRect(
            color = Color(0xFF64748B),
            topLeft = Offset(w * 0.42f, h * 0.24f),
            size = Size(w * 0.46f, h * 0.52f),
            cornerRadius = CornerRadius(w * 0.20f, h * 0.20f)
        )
        drawCircle(
            color = Color(0xFF38BDF8),
            radius = w * 0.09f,
            center = Offset(w * 0.25f, h * 0.50f)
        )
    }
}
@Composable
private fun RoundWhiteSensorGraphic() {
    Canvas(modifier = Modifier.size(24.dp)) {
        val c = Offset(size.width / 2f, size.height / 2f)
        drawCircle(color = Color.White.copy(alpha = 0.25f), radius = size.minDimension * 0.48f, center = c)
        drawCircle(color = Color(0xFFF8FAFC), radius = size.minDimension * 0.38f, center = c)
        drawCircle(color = Color(0xFFCBD5E1), radius = size.minDimension * 0.38f, center = c, style = Stroke(1.5f))
        drawCircle(color = Color(0xFF94A3B8), radius = size.minDimension * 0.10f, center = c)
    }
}
@Composable
private fun GlassWideActionBtn(
    icon: ImageVector,
    label: String,
    accent: Color,
    isDark: Boolean,
    visualStyle: AimiBrVisualStyle,
    zoneAccent: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .width(74.dp)
            .height(44.dp)
            .aimiBrSurface(isDark = isDark, style = visualStyle, zoneAccent = zoneAccent, radius = 12.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp)
    ) {
        Icon(icon, label, tint = accent, modifier = Modifier.size(17.dp))
        Spacer(Modifier.height(1.dp))
        Text(
            text = label,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            color = if (isDark) Color(0xFFE2E8F0) else Color(0xFF1E293B),
            lineHeight = 9.5.sp,
            textAlign = TextAlign.Center,
            maxLines = 2
        )
    }
}