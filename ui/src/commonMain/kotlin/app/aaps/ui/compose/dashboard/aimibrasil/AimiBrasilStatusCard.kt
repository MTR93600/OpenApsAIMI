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
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class AimiBrMetricItem(val id: String, val labelRes: TextRef) {
    STEPS("steps", UiStrings.aimibr_metric_steps_hr),
    HEART_RATE("heart_rate", UiStrings.aimibr_metric_steps_hr),
    IOB("iob", UiStrings.aimibr_metric_iob),
    BASAL("basal", UiStrings.aimibr_metric_basal),
    CARBO("carbo", UiStrings.aimibr_metric_carbs),
    SENS("sens", UiStrings.aimibr_metric_sens),
    TARGET("target", UiStrings.aimibr_metric_target),
    LAST_BOLUS("last_bolus", UiStrings.aimibr_metric_last_bolus);

    companion object {
        val defaultOrder: List<AimiBrMetricItem> = listOf(STEPS, HEART_RATE, IOB, BASAL, CARBO, SENS, TARGET, LAST_BOLUS)

        fun fromId(id: String): AimiBrMetricItem? = when (id) {
            "steps_hr" -> STEPS
            else -> entries.firstOrNull { it.id == id }
        }
    }
}

internal enum class AimiBrSideActionItem(val id: String, val labelRes: TextRef) {
    MEAL_ADVISOR("meal_advisor", UiStrings.aimibr_action_meal_advisor),
    CONTEXT("context", UiStrings.aimibr_action_context),
    AIMI_TOOLS("aimi_tools", UiStrings.aimibr_action_aimi_tools),
    BOLUS("bolus", UiStrings.aimibr_action_bolus_full),
    INSULIN("insulin", UiStrings.aimibr_action_insulin);

    companion object {
        val defaultOrder: List<AimiBrSideActionItem> = listOf(MEAL_ADVISOR, CONTEXT, AIMI_TOOLS, BOLUS)
    }
}

private fun TrendArrow?.toAngleDegrees(): Float? = when (this) {
    TrendArrow.TRIPLE_UP,
    TrendArrow.DOUBLE_UP,
    TrendArrow.SINGLE_UP -> -90f
    TrendArrow.FORTY_FIVE_UP -> -45f
    TrendArrow.FLAT -> 0f
    TrendArrow.FORTY_FIVE_DOWN -> 45f
    TrendArrow.SINGLE_DOWN,
    TrendArrow.DOUBLE_DOWN,
    TrendArrow.TRIPLE_DOWN -> 90f
    else -> null
}

private fun TrendArrow?.arrowCount(): Int = when (this) {
    TrendArrow.DOUBLE_UP, TrendArrow.DOUBLE_DOWN -> 2
    TrendArrow.TRIPLE_UP, TrendArrow.TRIPLE_DOWN -> 3
    TrendArrow.SINGLE_UP, TrendArrow.FORTY_FIVE_UP, TrendArrow.FLAT,
    TrendArrow.FORTY_FIVE_DOWN, TrendArrow.SINGLE_DOWN -> 1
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
    arrowStyle: AimiBrArrowStyle = AimiBrArrowStyle.ARC_CONTOUR,
    onChangeArrowStyle: (AimiBrArrowStyle) -> Unit = {},
    activeMetrics: List<AimiBrMetricItem> = AimiBrMetricItem.defaultOrder,
    onChangeActiveMetrics: (List<AimiBrMetricItem>) -> Unit = {},
    activeSideButtons: List<AimiBrSideActionItem> = AimiBrSideActionItem.defaultOrder,
    onChangeActiveSideButtons: (List<AimiBrSideActionItem>) -> Unit = {},
    isImmersive: Boolean = false,
    onToggleImmersive: () -> Unit = {},
    flatBorderless: Boolean = false,
    onToggleBorderless: () -> Unit = {},
) {
    var topExpanded: Boolean by rememberSaveable { mutableStateOf(true) }
    var showIobDialog: Boolean by remember { mutableStateOf(false) }
    var showSensDialog: Boolean by remember { mutableStateOf(false) }
    var showUnifiedMenuDialog: Boolean by remember { mutableStateOf(false) }

    val stale: Boolean = isBgStale(state.isGlucoseActual, state.glucoseTimestampMs, nowMs)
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
    val pumpLabelStr = stringResource(UiStrings.aimibr_device_pump)
    val insulinLabelStr = stringResource(UiStrings.aimibr_device_insulin)
    val sensorLabelStr = stringResource(UiStrings.aimibr_device_sensor)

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

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (isImmersive) 6.dp else 8.dp)) {
        val topBarSidePadding = if (isImmersive) 44.dp else 12.dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .aimiBrSurface(
                    isDark = isDark,
                    style = visualStyle,
                    zoneAccent = coreAnim,
                    radius = 18.dp,
                    flatBorderless = flatBorderless
                )
                .padding(start = topBarSidePadding, end = topBarSidePadding, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (topExpanded) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DeviceBadgeCustom(
                        iconContent = { MedtrumPatchGraphic(compact = false) },
                        label = pumpLabelStr,
                        value = pumpAgeValue,
                        valueColor = pumpTint,
                        labelColor = txtMuted,
                        compact = false,
                        onClick = commands::openPump,
                        onLong = commands::openCannula
                    )
                    DeviceBadgeCustom(
                        iconContent = {
                            Icon(
                                imageVector = Icons.Default.WaterDrop,
                                contentDescription = null,
                                tint = Color(0xFF38BDF8),
                                modifier = Modifier.size(21.dp)
                            )
                        },
                        label = insulinLabelStr,
                        value = insulinUnitsValue,
                        valueColor = insulinTint,
                        labelColor = txtMuted,
                        compact = false,
                        onClick = commands::openLoopDashboard
                    )
                    DeviceBadgeCustom(
                        iconContent = { RoundWhiteSensorGraphic(compact = false) },
                        label = sensorLabelStr,
                        value = sensorAgeValue,
                        valueColor = sensorTint,
                        labelColor = txtMuted,
                        compact = false,
                        onClick = commands::openSensorInsert,
                        onLong = commands::openSensorQuality
                    )
                }
            } else {
                Text(
                    text = "$pumpLabelStr: $pumpAgeValue \u2022 $insulinLabelStr: $insulinUnitsValue \u2022 $sensorLabelStr: $sensorAgeValue",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = txtMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.width(2.dp))
            Icon(
                imageVector = if (topExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = txtMuted,
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .clickable { topExpanded = !topExpanded }
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .aimiBrSurface(
                    isDark = isDark,
                    style = visualStyle,
                    zoneAccent = coreAnim,
                    radius = 22.dp,
                    flatBorderless = flatBorderless
                )
                .padding(if (isImmersive) 8.dp else 10.dp),
            verticalArrangement = Arrangement.spacedBy(if (isImmersive) 7.dp else 10.dp)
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
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.StarOutline,
                        contentDescription = null,
                        tint = Color(0xFFF59E0B),
                        modifier = Modifier.size(if (isImmersive) 19.dp else 22.dp)
                    )
                    Text(
                        text = state.profileName,
                        fontSize = if (isImmersive) 14.5.sp else 16.sp,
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
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Sync,
                        contentDescription = null,
                        tint = if (state.loopIsRunning) Color(0xFF10B981) else Color(0xFFEF4444),
                        modifier = Modifier.size(if (isImmersive) 19.dp else 22.dp)
                    )
                    val loopLabel: String = when (state.loopMode) {
                        RM.Mode.SUPER_BOLUS -> stringResource(UiStrings.aimibr_loop_super_bolus)
                        RM.Mode.DISCONNECTED_PUMP -> stringResource(UiStrings.aimibr_loop_disconnected)
                        RM.Mode.SUSPENDED_BY_PUMP -> stringResource(UiStrings.aimibr_loop_pump_suspended)
                        RM.Mode.SUSPENDED_BY_USER,
                        RM.Mode.SUSPENDED_BY_DST -> stringResource(UiStrings.aimibr_loop_suspended)
                        RM.Mode.CLOSED_LOOP_LGS -> stringResource(UiStrings.aimibr_loop_lgs)
                        RM.Mode.OPEN_LOOP -> stringResource(UiStrings.aimibr_loop_open)
                        RM.Mode.DISABLED_LOOP -> stringResource(UiStrings.aimibr_loop_disabled)
                        else -> stringResource(UiStrings.aimibr_loop_closed)
                    }
                    Text(
                        text = loopLabel,
                        fontSize = if (isImmersive) 14.5.sp else 16.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = txtPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Box(
                modifier = Modifier.fillMaxWidth()
            ) {
                val tirInPct: Float = (state.tir?.inRangePct ?: 0f).coerceIn(0f, 100f)
                val tirLowPct: Float = (state.tir?.belowPct ?: 0f).coerceIn(0f, 100f)
                val tirHighPct: Float = (state.tir?.abovePct ?: 0f).coerceIn(0f, 100f)
                val tirTotal: Float = (tirInPct + tirLowPct + tirHighPct).takeIf { it > 0f } ?: 100f
                val tirPct: Int = tirInPct.roundToInt()

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 2.dp)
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
                        val tirBarMod = Modifier
                            .width(18.dp)
                            .height(if (isImmersive) 128.dp else 145.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (isDark) Color(0xFF1E242E) else Color(0xFFE2E8F0))
                            .border(1.dp, if (isDark) Color.White.copy(alpha = 0.22f) else Color(0xFF94A3B8).copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                        Box(modifier = tirBarMod) {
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
                                contentDescription = stringResource(UiStrings.aimibr_customize),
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
                val arrowCount: Int = state.trendArrow.arrowCount()
                val ringColor: Color = coreAnim
                val accentColor: Color = glowAnim
                val circleSize = if (isImmersive) 186.dp else 202.dp

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(circleSize)
                        .clickable { commands.openBgSourceSettings() }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val outerRadius = size.minDimension * 0.375f
                        val ringStroke = (if (isImmersive) 13.5.dp else 15.dp).toPx()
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
                        if (!stale && arrowAngle != null && arrowCount > 0) {
                            val clampedAngle = arrowAngle.coerceIn(-90f, 90f)
                            val rad = clampedAngle * (PI.toFloat() / 180f)
                            val arcStroke = (if (isImmersive) 14.5.dp else 16.dp).toPx()
                            val sweep = if (arrowStyle == AimiBrArrowStyle.MULTI_TIPS && arrowCount > 1) 74f else 62f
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
                            if (arrowStyle == AimiBrArrowStyle.ARC_CONTOUR) {
                                val ringOuterEdge = outerRadius + (arcStroke / 2f)
                                val baseDist = ringOuterEdge + 1.dp.toPx()
                                val tipDist = ringOuterEdge + 12.5.dp.toPx()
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
                                for (lineIdx in 1 until arrowCount) {
                                    val offsetPx = (lineIdx * 4.2f).dp.toPx()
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
                                            width = 2.1.dp.toPx(),
                                            cap = StrokeCap.Round,
                                            join = StrokeJoin.Round
                                        )
                                    )
                                }
                            } else {
                                val ringOuterEdge = outerRadius + (arcStroke / 2f)
                                val tipHeight = 13.5.dp.toPx()
                                val halfSpreadRad = 9.5f * (PI.toFloat() / 180f)
                                val stepRad = 18.5f * (PI.toFloat() / 180f)
                                val offsets = when (arrowCount) {
                                    1 -> listOf(0f)
                                    2 -> listOf(-stepRad * 0.55f, stepRad * 0.55f)
                                    else -> listOf(-stepRad, 0f, stepRad)
                                }
                                offsets.forEachIndexed { idx, deltaRad ->
                                    val angle = rad + deltaRad
                                    val isCenterTip = (arrowCount == 1) || (arrowCount == 3 && idx == 1)
                                    val currentTipDist = ringOuterEdge + if (isCenterTip) tipHeight else (tipHeight * 0.86f)
                                    val tip = Offset(
                                        x = center.x + currentTipDist * cos(angle),
                                        y = center.y + currentTipDist * sin(angle)
                                    )
                                    val baseLeft = Offset(
                                        x = center.x + ringOuterEdge * cos(angle - halfSpreadRad),
                                        y = center.y + ringOuterEdge * sin(angle - halfSpreadRad)
                                    )
                                    val baseRight = Offset(
                                        x = center.x + ringOuterEdge * cos(angle + halfSpreadRad),
                                        y = center.y + ringOuterEdge * sin(angle + halfSpreadRad)
                                    )
                                    val spikePath = Path().apply {
                                        moveTo(tip.x, tip.y)
                                        lineTo(baseRight.x, baseRight.y)
                                        lineTo(baseLeft.x, baseLeft.y)
                                        close()
                                    }
                                    drawPath(
                                        path = spikePath,
                                        color = accentColor.copy(alpha = 0.35f),
                                        style = Stroke(width = 3.5.dp.toPx(), join = StrokeJoin.Round)
                                    )
                                    drawPath(path = spikePath, color = accentColor)
                                }
                            }
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = numericTimeAgo,
                            fontSize = if (isImmersive) 12.sp else 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (stale) Color(0xFFFFCDD2) else txtPrimary.copy(alpha = 0.85f)
                        )
                        val bgFontSize = if (isImmersive) 42.sp else 46.sp
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = state.currentBg,
                                style = TextStyle(
                                    fontSize = bgFontSize,
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = (-1.5).sp,
                                    lineHeight = bgFontSize,
                                    drawStyle = Stroke(width = 3.2f, join = StrokeJoin.Round)
                                ),
                                color = Color.Black.copy(alpha = 0.88f)
                            )
                            Text(
                                text = state.currentBg,
                                fontSize = bgFontSize,
                                fontWeight = FontWeight.Black,
                                color = if (stale) txtMuted else accentColor,
                                textDecoration = if (stale) TextDecoration.LineThrough else null,
                                letterSpacing = (-1.5).sp,
                                lineHeight = bgFontSize
                            )
                        }
                        Text(
                            text = "\u0394 $cleanDelta ${state.unit}",
                            fontSize = if (isImmersive) 11.5.sp else 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = txtPrimary.copy(alpha = 0.92f)
                        )
                    }
                }

                if (activeSideButtons.isNotEmpty()) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(if (isImmersive) 4.dp else 6.dp),
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 2.dp)
                    ) {
                        activeSideButtons.take(4).forEach { sideItem ->
                            when (sideItem) {
                                AimiBrSideActionItem.MEAL_ADVISOR -> {
                                    GlassWideActionBtn(
                                        icon = Icons.Default.CameraAlt,
                                        label = stringResource(UiStrings.aimibr_action_meal_advisor),
                                        accent = Color(0xFF38BDF8),
                                        isDark = isDark,
                                        visualStyle = visualStyle,
                                        zoneAccent = coreAnim,
                                        compact = isImmersive,
                                        flatBorderless = flatBorderless,
                                        onClick = onOpenMealAdvisor
                                    )
                                }
                                AimiBrSideActionItem.CONTEXT -> {
                                    GlassWideActionBtn(
                                        icon = Icons.Default.LocationOn,
                                        label = stringResource(UiStrings.aimibr_action_context),
                                        accent = Color(0xFF94A3B8),
                                        isDark = isDark,
                                        visualStyle = visualStyle,
                                        zoneAccent = coreAnim,
                                        compact = isImmersive,
                                        flatBorderless = flatBorderless,
                                        onClick = onOpenAimiContext
                                    )
                                }
                                AimiBrSideActionItem.AIMI_TOOLS -> {
                                    GlassWideActionBtn(
                                        icon = Icons.Default.Settings,
                                        label = stringResource(UiStrings.aimibr_action_aimi_tools),
                                        accent = Color(0xFFF59E0B),
                                        isDark = isDark,
                                        visualStyle = visualStyle,
                                        zoneAccent = coreAnim,
                                        compact = isImmersive,
                                        flatBorderless = flatBorderless,
                                        onClick = onOpenTools
                                    )
                                }
                                AimiBrSideActionItem.BOLUS -> {
                                    GlassWideActionBtn(
                                        icon = Icons.Default.Calculate,
                                        label = stringResource(UiStrings.aimibr_action_bolus),
                                        accent = Color(0xFF22C55E),
                                        isDark = isDark,
                                        visualStyle = visualStyle,
                                        zoneAccent = coreAnim,
                                        compact = isImmersive,
                                        flatBorderless = flatBorderless,
                                        onClick = commands::openCalculator
                                    )
                                }
                                AimiBrSideActionItem.INSULIN -> {
                                    GlassWideActionBtn(
                                        icon = Icons.Default.Vaccines,
                                        label = stringResource(UiStrings.aimibr_action_insulin),
                                        accent = Color(0xFF38BDF8),
                                        isDark = isDark,
                                        visualStyle = visualStyle,
                                        zoneAccent = coreAnim,
                                        compact = isImmersive,
                                        flatBorderless = flatBorderless,
                                        onClick = commands::openInsulin
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val rows = activeMetrics.take(8).chunked(4)
            if (rows.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(if (isImmersive) 5.dp else 6.dp)
                ) {
                    rows.forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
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
                                    isFourColumn = rowItems.size >= 4,
                                    flatBorderless = flatBorderless,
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
                Text(stringResource(UiStrings.aimibr_menu_title), fontWeight = FontWeight.Bold, fontSize = 16.sp)
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        stringResource(UiStrings.aimibr_menu_visual_style),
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
                                Text(
                                    text = when (option) {
                                        AimiBrVisualStyle.NEUTRAL -> stringResource(UiStrings.aimibr_style_neutral_title)
                                        AimiBrVisualStyle.DYNAMIC_BG -> stringResource(UiStrings.aimibr_style_dynamic_title)
                                        AimiBrVisualStyle.LIQUID_GLASS -> stringResource(UiStrings.aimibr_style_glass_title)
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = when (option) {
                                        AimiBrVisualStyle.NEUTRAL -> stringResource(UiStrings.aimibr_style_neutral_sub)
                                        AimiBrVisualStyle.DYNAMIC_BG -> stringResource(UiStrings.aimibr_style_dynamic_sub)
                                        AimiBrVisualStyle.LIQUID_GLASS -> stringResource(UiStrings.aimibr_style_glass_sub)
                                    },
                                    fontSize = 11.sp,
                                    color = txtMuted
                                )
                            }
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                    Text(
                        stringResource(UiStrings.aimibr_menu_arrow_style),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = txtPrimary
                    )
                    AimiBrArrowStyle.entries.forEach { option ->
                        val selected: Boolean = option == arrowStyle
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onChangeArrowStyle(option) }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { onChangeArrowStyle(option) }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = when (option) {
                                        AimiBrArrowStyle.ARC_CONTOUR -> stringResource(UiStrings.aimibr_arrow_arc_title)
                                        AimiBrArrowStyle.MULTI_TIPS -> stringResource(UiStrings.aimibr_arrow_tips_title)
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = when (option) {
                                        AimiBrArrowStyle.ARC_CONTOUR -> stringResource(UiStrings.aimibr_arrow_arc_sub)
                                        AimiBrArrowStyle.MULTI_TIPS -> stringResource(UiStrings.aimibr_arrow_tips_sub)
                                    },
                                    fontSize = 11.sp,
                                    color = txtMuted
                                )
                            }
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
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
                                text = stringResource(UiStrings.aimibr_menu_immersive_title),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = stringResource(UiStrings.aimibr_menu_immersive_sub),
                                fontSize = 11.sp,
                                color = txtMuted
                            )
                        }
                        Switch(
                            checked = isImmersive,
                            onCheckedChange = { onToggleImmersive() }
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onToggleBorderless() }
                            .padding(vertical = 4.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Sem bordas (Flat)",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Tela fluida mantendo bordas no TIR e botões laterais",
                                fontSize = 11.sp,
                                color = txtMuted
                            )
                        }
                        Switch(
                            checked = flatBorderless,
                            onCheckedChange = { onToggleBorderless() }
                        )
                    }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                    Text(
                        stringResource(UiStrings.aimibr_menu_side_buttons),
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
                                Text(stringResource(sideItem.labelRes), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                        "${stringResource(UiStrings.aimibr_menu_bottom_cards)} (${activeMetrics.size}/8)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = txtPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    val allOrdered = activeMetrics + AimiBrMetricItem.entries.filter { it !in activeMetrics }
                    allOrdered.forEach { item ->
                        val isChecked: Boolean = item in activeMetrics
                        val idx: Int = activeMetrics.indexOf(item)
                        val itemDisplayName = when (item) {
                            AimiBrMetricItem.STEPS -> "Passos"
                            AimiBrMetricItem.HEART_RATE -> "Frequência Cardíaca (FC)"
                            else -> stringResource(item.labelRes)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    if (isChecked) {
                                        onChangeActiveMetrics(activeMetrics - item)
                                    } else if (activeMetrics.size < 8) {
                                        onChangeActiveMetrics(activeMetrics + item)
                                    }
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Checkbox(
                                    checked = isChecked,
                                    enabled = isChecked || activeMetrics.size < 8,
                                    onCheckedChange = { checked ->
                                        if (checked && activeMetrics.size < 8) {
                                            onChangeActiveMetrics(activeMetrics + item)
                                        } else if (!checked) {
                                            onChangeActiveMetrics(activeMetrics - item)
                                        }
                                    }
                                )
                                Text(itemDisplayName, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                    Text(stringResource(UiStrings.aimibr_done), fontWeight = FontWeight.Bold)
                }
            }
        )
    }
    if (showIobDialog) {
        AlertDialog(
            onDismissRequest = { showIobDialog = false },
            title = {
                Text(stringResource(UiStrings.aimibr_dialog_iob_title), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Bolus IOB: ${state.bolusIobText}", fontSize = 15.sp)
                    Text("Basal IOB: ${state.basalIobText}", fontSize = 15.sp)
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Total IOB: ${state.iobText}", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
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
                Text(stringResource(UiStrings.aimibr_dialog_sens_title), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Autosens: ${state.autosensRatioText}", fontSize = 14.sp)
                    Text("${stringResource(UiStrings.aimibr_profile_isf)}: ${state.profileIsfText}", fontSize = 14.sp)
                    Text("${stringResource(UiStrings.aimibr_variable_isf)}: ${state.variableIsfText}", fontSize = 14.sp)
                    Text("${stringResource(UiStrings.aimibr_algo_autosens)}: ${state.algorithmAutosensText}", fontSize = 14.sp)
                    Text("${stringResource(UiStrings.aimibr_average_isf)}: ${state.averageIsfText}", fontSize = 14.sp, textAlign = TextAlign.Center)
                }
            },
            confirmButton = {
                TextButton(onClick = { showSensDialog = false }) { Text("OK", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showSensDialog = false }) { Text(stringResource(UiStrings.aimibr_cancel)) }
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
    isFourColumn: Boolean = false,
    flatBorderless: Boolean = false,
    modifier: Modifier = Modifier,
    onOpenStats: () -> Unit,
    onOpenIob: () -> Unit,
    onOpenBasal: () -> Unit,
    onOpenCarbs: () -> Unit,
    onOpenSens: () -> Unit,
    onOpenTarget: () -> Unit,
    onLongEdit: () -> Unit,
) {
    val fontSize = when {
        isFourColumn -> 10.sp
        compact -> 11.sp
        else -> 12.sp
    }
    val iconSize = if (isFourColumn) 12.5.dp else 15.dp
    val hPad = if (isFourColumn) 5.dp else 8.dp

    when (item) {
        AimiBrMetricItem.STEPS -> {
            GlassGridMetricCard(
                modifier = modifier,
                isDark = isDark,
                visualStyle = visualStyle,
                zoneAccent = zoneAccent,
                headerLabel = "PASSOS",
                txtMuted = txtMuted,
                icon = Icons.AutoMirrored.Filled.DirectionsWalk,
                iconTint = Color(0xFF38BDF8),
                value = state.stepsText,
                txtColor = txtPrimary,
                compact = compact,
                isFourColumn = isFourColumn,
                flatBorderless = flatBorderless,
                onClick = onOpenStats,
                onLongClick = onLongEdit
            )
        }
        AimiBrMetricItem.HEART_RATE -> {
            GlassGridMetricCard(
                modifier = modifier,
                isDark = isDark,
                visualStyle = visualStyle,
                zoneAccent = zoneAccent,
                headerLabel = "FC",
                txtMuted = txtMuted,
                icon = Icons.Default.Favorite,
                iconTint = Color(0xFFF43F5E),
                value = if (state.hrText == "--") "--" else "${state.hrText} bpm",
                txtColor = txtPrimary,
                compact = compact,
                isFourColumn = isFourColumn,
                flatBorderless = flatBorderless,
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
                headerLabel = "IOB",
                txtMuted = txtMuted,
                icon = Icons.Default.WaterDrop,
                iconTint = Color(0xFF38BDF8),
                value = state.iobText,
                txtColor = txtPrimary,
                compact = compact,
                isFourColumn = isFourColumn,
                flatBorderless = flatBorderless,
                onClick = onOpenIob,
                onLongClick = onLongEdit
            )
        }
        AimiBrMetricItem.BASAL -> {
            Box(
                modifier = modifier
                    .height(48.dp)
                    .aimiBrSurface(
                        isDark = isDark,
                        style = visualStyle,
                        zoneAccent = zoneAccent,
                        radius = 12.dp,
                        flatBorderless = flatBorderless
                    )
                    .combinedClickable(onClick = onOpenBasal, onLongClick = onLongEdit)
                    .padding(horizontal = hPad, vertical = 3.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(1.5.dp)) {
                    Text(
                        text = "BASAL",
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        color = txtMuted,
                        letterSpacing = 0.4.sp,
                        maxLines = 1,
                        lineHeight = 8.5.sp
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(Icons.Default.Medication, null, tint = Color(0xFF818CF8), modifier = Modifier.size(iconSize))
                        Column(verticalArrangement = Arrangement.Center) {
                            Text(
                                text = state.basalPercentText,
                                fontSize = fontSize,
                                fontWeight = FontWeight.ExtraBold,
                                color = txtPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 11.sp
                            )
                            Text(
                                text = "(${state.basalRateText})",
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = txtMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 9.5.sp
                            )
                        }
                    }
                }
            }
        }
        AimiBrMetricItem.CARBO -> {
            val hasCarbsReq: Boolean = state.lastCarbsText.contains("Req", ignoreCase = true) && !state.lastCarbsText.contains("0")
            val effectiveCarbZone = if (flatBorderless && !hasCarbsReq) zoneAccent else Color(0xFFF59E0B)
            val carbBlinkColor: Color = if (hasCarbsReq) Color(0xFFF59E0B).copy(alpha = carbPulseAlpha) else Color(0xFFF59E0B).copy(alpha = 0.35f)
            val carbBgAlpha: Float = if (hasCarbsReq) carbPulseAlpha * 0.25f else if (flatBorderless) 0f else 0.08f
            val carbBaseMod = modifier
                .height(48.dp)
                .aimiBrSurface(
                    isDark = isDark,
                    style = visualStyle,
                    zoneAccent = effectiveCarbZone,
                    radius = 12.dp,
                    flatBorderless = flatBorderless
                )
                .let { mod ->
                    if (carbBgAlpha > 0f) mod.background(Color(0xFFF59E0B).copy(alpha = carbBgAlpha)) else mod
                }
            val carbMod = if (flatBorderless && !hasCarbsReq) {
                carbBaseMod
            } else {
                carbBaseMod.border(
                    width = if (hasCarbsReq) 1.5.dp else 1.dp,
                    color = carbBlinkColor,
                    shape = RoundedCornerShape(12.dp)
                )
            }
            Box(
                modifier = carbMod
                    .combinedClickable(onClick = onOpenCarbs, onLongClick = onLongEdit)
                    .padding(horizontal = hPad, vertical = 3.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(1.5.dp)) {
                    Text(
                        text = "COB",
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        color = txtMuted,
                        letterSpacing = 0.4.sp,
                        maxLines = 1,
                        lineHeight = 8.5.sp
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(Icons.Default.LocalDining, null, tint = Color(0xFFF59E0B), modifier = Modifier.size(iconSize))
                        Column(verticalArrangement = Arrangement.Center) {
                            Text(
                                text = state.activeCobText,
                                fontSize = fontSize,
                                fontWeight = FontWeight.ExtraBold,
                                color = txtPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 11.sp
                            )
                            Text(
                                text = "(${state.lastCarbsText})",
                                fontSize = 8.5.sp,
                                fontWeight = if (hasCarbsReq) FontWeight.Bold else FontWeight.Medium,
                                color = if (hasCarbsReq) Color(0xFFFBBF24) else txtMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 9.5.sp
                            )
                        }
                    }
                }
            }
        }
        AimiBrMetricItem.SENS -> {
            val isfMainText = state.isfInlineText.substringBefore("(").trim()
            Box(
                modifier = modifier
                    .height(48.dp)
                    .aimiBrSurface(
                        isDark = isDark,
                        style = visualStyle,
                        zoneAccent = zoneAccent,
                        radius = 12.dp,
                        flatBorderless = flatBorderless
                    )
                    .combinedClickable(onClick = onOpenSens, onLongClick = onLongEdit)
                    .padding(horizontal = hPad, vertical = 3.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(1.5.dp)) {
                    Text(
                        text = "ISF",
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        color = txtMuted,
                        letterSpacing = 0.4.sp,
                        maxLines = 1,
                        lineHeight = 8.5.sp
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(Icons.Default.Speed, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(iconSize))
                        Column(verticalArrangement = Arrangement.Center) {
                            Text(
                                text = isfMainText,
                                fontSize = fontSize,
                                fontWeight = FontWeight.ExtraBold,
                                color = txtPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 11.sp
                            )
                            Text(
                                text = "(${state.autosensRatioText})",
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = txtMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                lineHeight = 9.5.sp
                            )
                        }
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
                headerLabel = stringResource(UiStrings.aimibr_metric_target).uppercase(),
                txtMuted = txtMuted,
                icon = Icons.Default.TrackChanges,
                iconTint = if (state.isTempTargetActive) Color(0xFFF59E0B) else Color(0xFF94A3B8),
                value = targetDisplay,
                txtColor = if (state.isTempTargetActive) Color(0xFFFBBF24) else txtPrimary,
                compact = compact,
                isFourColumn = isFourColumn,
                flatBorderless = flatBorderless,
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
                headerLabel = "BOLUS",
                txtMuted = txtMuted,
                icon = Icons.Default.Vaccines,
                iconTint = Color(0xFF38BDF8),
                value = state.lastBolusText,
                txtColor = txtPrimary,
                compact = compact,
                isFourColumn = isFourColumn,
                flatBorderless = flatBorderless,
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
    headerLabel: String = "",
    txtMuted: Color = Color(0xFF94A3B8),
    icon: ImageVector? = null,
    iconTint: Color = zoneAccent,
    value: String = "",
    txtColor: Color = Color.White,
    compact: Boolean = false,
    isFourColumn: Boolean = false,
    flatBorderless: Boolean = false,
    leadingContent: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val hPad = when {
        isFourColumn -> 5.dp
        compact -> 7.dp
        else -> 9.dp
    }
    val fontSize = when {
        isFourColumn -> 10.sp
        compact -> 11.5.sp
        else -> 12.sp
    }
    val iconSize = if (isFourColumn) 12.5.dp else 15.dp

    Box(
        modifier = modifier
            .height(48.dp)
            .aimiBrSurface(
                isDark = isDark,
                style = visualStyle,
                zoneAccent = zoneAccent,
                radius = 12.dp,
                flatBorderless = flatBorderless
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = hPad, vertical = 3.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (headerLabel.isNotEmpty()) {
                Text(
                    text = headerLabel,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    color = txtMuted,
                    letterSpacing = 0.4.sp,
                    maxLines = 1,
                    lineHeight = 8.5.sp
                )
            }
            if (leadingContent != null) {
                leadingContent()
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    if (icon != null) {
                        Icon(icon, null, tint = iconTint, modifier = Modifier.size(iconSize))
                    }
                    Text(
                        text = value,
                        fontSize = fontSize,
                        fontWeight = FontWeight.ExtraBold,
                        color = txtColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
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
    compact: Boolean = false,
    onClick: () -> Unit,
    onLong: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLong)
            .padding(horizontal = if (compact) 3.dp else 4.dp, vertical = if (compact) 1.dp else 2.dp)
    ) {
        iconContent()
        Column {
            Text(
                text = label,
                fontSize = if (compact) 8.5.sp else 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = labelColor,
                lineHeight = if (compact) 9.sp else 10.sp
            )
            Text(
                text = value,
                fontSize = if (compact) 11.5.sp else 13.sp,
                fontWeight = FontWeight.ExtraBold,
                color = valueColor,
                maxLines = 1,
                lineHeight = if (compact) 13.sp else 15.sp
            )
        }
    }
}

@Composable
private fun MedtrumPatchGraphic(compact: Boolean = false) {
    Canvas(modifier = Modifier.size(if (compact) 21.dp else 26.dp)) {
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
private fun RoundWhiteSensorGraphic(compact: Boolean = false) {
    Canvas(modifier = Modifier.size(if (compact) 19.dp else 24.dp)) {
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
    compact: Boolean = false,
    flatBorderless: Boolean = false,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .width(if (compact) 68.dp else 74.dp)
            .height(if (compact) 39.dp else 44.dp)
            .aimiBrSurface(
                isDark = isDark,
                style = visualStyle,
                zoneAccent = zoneAccent,
                radius = 12.dp,
                flatBorderless = flatBorderless,
                keepBorderWhenFlat = true
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp)
    ) {
        Icon(icon, label, tint = accent, modifier = Modifier.size(if (compact) 15.dp else 17.dp))
        Spacer(Modifier.height(1.dp))
        Text(
            text = label,
            fontSize = if (compact) 8.5.sp else 9.sp,
            fontWeight = FontWeight.Bold,
            color = if (isDark) Color(0xFFE2E8F0) else Color(0xFF1E293B),
            lineHeight = if (compact) 9.sp else 9.5.sp,
            textAlign = TextAlign.Center,
            maxLines = 2
        )
    }
}