package app.aaps.ui.compose.dashboard.aimibrasil

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal enum class AimiBrVisualStyle {
    NEUTRAL,
    DYNAMIC_BG,
    LIQUID_GLASS;

    fun next(): AimiBrVisualStyle = when (this) {
        NEUTRAL -> DYNAMIC_BG
        DYNAMIC_BG -> LIQUID_GLASS
        LIQUID_GLASS -> NEUTRAL
    }
}

internal enum class AimiBrArrowStyle {
    ARC_CONTOUR,
    MULTI_TIPS;
}

internal object AimiBrPrefsStore {
    private var styleCache: AimiBrVisualStyle = AimiBrVisualStyle.NEUTRAL
    private var arrowStyleCache: AimiBrArrowStyle = AimiBrArrowStyle.ARC_CONTOUR
    private var metricsCache: List<String>? = null
    private var sideBtnsCache: List<String>? = null
    private var immersiveCache: Boolean = false
    private var flatBorderlessCache: Boolean = false
    private var graphHoursCache: Int = 6
    private var graphPredictionsCache: Boolean = true
    private var graphSecondaryCache: Boolean = true

    fun getVisualStyle(): AimiBrVisualStyle = styleCache
    fun setVisualStyle(style: AimiBrVisualStyle) { styleCache = style }

    fun getArrowStyle(): AimiBrArrowStyle = arrowStyleCache
    fun setArrowStyle(style: AimiBrArrowStyle) { arrowStyleCache = style }

    fun getActiveMetricIds(): List<String>? = metricsCache
    fun setActiveMetricIds(ids: List<String>) { metricsCache = ids }

    fun getActiveSideButtonIds(): List<String>? = sideBtnsCache
    fun setActiveSideButtonIds(ids: List<String>) { sideBtnsCache = ids }

    fun isImmersive(): Boolean = immersiveCache
    fun setImmersive(enabled: Boolean) { immersiveCache = enabled }

    fun getFlatBorderless(): Boolean = flatBorderlessCache
    fun setFlatBorderless(enabled: Boolean) { flatBorderlessCache = enabled }

    fun getGraphHours(): Int = graphHoursCache
    fun setGraphHours(hours: Int) { graphHoursCache = hours }

    fun getGraphShowPredictions(): Boolean = graphPredictionsCache
    fun setGraphShowPredictions(show: Boolean) { graphPredictionsCache = show }

    fun getGraphShowSecondary(): Boolean = graphSecondaryCache
    fun setGraphShowSecondary(show: Boolean) { graphSecondaryCache = show }
}

internal fun Modifier.aimiBrSurface(
    isDark: Boolean,
    style: AimiBrVisualStyle,
    zoneAccent: Color,
    radius: Dp = 18.dp,
    flatBorderless: Boolean = false,
    keepBorderWhenFlat: Boolean = false,
): Modifier {
    val shape = RoundedCornerShape(radius)
    val neutralTint = if (isDark) Color(0xFF334155) else Color(0xFF94A3B8)

    if (flatBorderless && !keepBorderWhenFlat) {
        return this
            .clip(shape)
            .background(Color.Transparent)
    }

    if (style != AimiBrVisualStyle.LIQUID_GLASS) {
        val isDynamic = style == AimiBrVisualStyle.DYNAMIC_BG
        val tint = if (isDynamic) zoneAccent else neutralTint
        val bg = when {
            flatBorderless && keepBorderWhenFlat -> {
                listOf(Color.Transparent, Color.Transparent)
            }
            !isDynamic -> {
                if (isDark) {
                    listOf(Color(0xFF16191F).copy(alpha = 0.82f), Color(0xFF0E1116).copy(alpha = 0.88f))
                } else {
                    listOf(Color.White.copy(alpha = 0.82f), Color(0xFFF1F5F9).copy(alpha = 0.88f))
                }
            }
            isDark -> {
                listOf(tint.copy(alpha = 0.12f), tint.copy(alpha = 0.08f))
            }
            else -> {
                listOf(tint.copy(alpha = 0.08f), tint.copy(alpha = 0.05f))
            }
        }
        val border = if (isDark) {
            listOf(tint.copy(alpha = if (isDynamic) 0.34f else 0.32f), tint.copy(alpha = if (isDynamic) 0.16f else 0.10f))
        } else {
            listOf(tint.copy(alpha = if (isDynamic) 0.22f else 0.36f), Color.White.copy(alpha = 0.78f))
        }
        return this
            .clip(shape)
            .background(Brush.verticalGradient(bg))
            .border(BorderStroke(1.dp, Brush.verticalGradient(border)), shape)
    }

    val glassFill = if (flatBorderless && keepBorderWhenFlat) {
        Brush.linearGradient(
            colors = listOf(Color.Transparent, Color.Transparent),
            start = Offset(0f, 0f),
            end = Offset(400f, 500f)
        )
    } else if (isDark) {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.12f),
                Color(0xFF0F172A).copy(alpha = 0.36f),
                Color(0xFF090D16).copy(alpha = 0.44f),
            ),
            start = Offset(0f, 0f),
            end = Offset(400f, 500f)
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.68f),
                Color.White.copy(alpha = 0.42f),
                Color(0xFFE2E8F0).copy(alpha = 0.45f),
            ),
            start = Offset(0f, 0f),
            end = Offset(400f, 500f)
        )
    }

    val specularBorder = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = if (isDark) 0.45f else 0.92f),
            Color.White.copy(alpha = 0.08f),
            Color.White.copy(alpha = if (isDark) 0.22f else 0.50f),
        ),
        start = Offset(0f, 0f),
        end = Offset(500f, 500f)
    )

    return this
        .clip(shape)
        .background(glassFill)
        .drawWithContent {
            drawContent()
            if (!flatBorderless) {
                val rPx = radius.toPx()
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (isDark) 0.12f else 0.36f),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = size.height * 0.36f
                    ),
                    size = Size(size.width, size.height * 0.36f),
                    cornerRadius = CornerRadius(rPx, rPx)
                )
                drawRoundRect(
                    color = Color.White.copy(alpha = if (isDark) 0.08f else 0.30f),
                    topLeft = Offset(1.5.dp.toPx(), 1.5.dp.toPx()),
                    size = Size(size.width - 3.dp.toPx(), size.height - 3.dp.toPx()),
                    cornerRadius = CornerRadius((rPx - 1.5.dp.toPx()).coerceAtLeast(0f)),
                    style = Stroke(width = 1.dp.toPx())
                )
            }
        }
        .border(BorderStroke(1.1.dp, specularBorder), shape)
}

@Composable
internal fun AimiBrLiquidBackdrop(
    isDark: Boolean,
    zoneGlow: Color,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "liquidOrbs")
    val drift by infiniteTransition.animateFloat(
        initialValue = -25f,
        targetValue = 25f,
        animationSpec = infiniteRepeatable(
            animation = tween(7000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbDrift"
    )

    Canvas(modifier = modifier.fillMaxSize()) {
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFF0EA5E9).copy(alpha = if (isDark) 0.24f else 0.18f),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.18f + drift, size.height * 0.16f),
                radius = size.minDimension * 0.65f
            ),
            radius = size.minDimension * 0.65f,
            center = Offset(size.width * 0.18f + drift, size.height * 0.16f)
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    zoneGlow.copy(alpha = if (isDark) 0.20f else 0.15f),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.85f - drift, size.height * 0.36f),
                radius = size.minDimension * 0.60f
            ),
            radius = size.minDimension * 0.60f,
            center = Offset(size.width * 0.85f - drift, size.height * 0.36f)
        )

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFF6366F1).copy(alpha = if (isDark) 0.18f else 0.14f),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.35f, size.height * 0.72f + drift),
                radius = size.minDimension * 0.70f
            ),
            radius = size.minDimension * 0.70f,
            center = Offset(size.width * 0.35f, size.height * 0.72f + drift)
        )
    }
}