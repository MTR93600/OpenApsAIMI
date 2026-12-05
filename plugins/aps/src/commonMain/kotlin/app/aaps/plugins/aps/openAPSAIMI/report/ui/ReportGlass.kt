package app.aaps.plugins.aps.openAPSAIMI.report.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.utils.glucosestats.GlucoseBand

/**
 * The "glass" look of the AIMI report screen: a dark background with soft colored lights, and translucent cards over
 * it. Every color and size of the look is here, once.
 *
 * The owner chose this fixed palette for this screen on 2026-12-05: it does not follow the light or dark theme of the
 * app, and it is used on the report screen only. There is no blur (no extra library): a card is a white gradient with
 * a thin white border, a light line at the top and a soft shadow around it.
 */
internal object ReportGlass {

    /** The background, from top to bottom, under the colored lights. */
    val backgroundTop = Color(0xFF1D1A2E)
    val backgroundMiddle = Color(0xFF12121E)
    val backgroundBottom = Color(0xFF0E1420)

    /** Zone colors, bright enough to read on the dark background. */
    val inRange = Color(0xFF34D399)
    val high = Color(0xFFF59E0B)
    val veryHigh = Color(0xFFC2410C)
    val low = Color(0xFFEF4444)
    val veryLow = Color(0xFF991B1B)

    /** The AIMI violet and the blue of the background lights. */
    val violet = Color(0xFF7C6CD6)
    val blue = Color(0xFF3882F6)

    /** Insulin parts. */
    val basal = Color(0xFF67E8F9)
    val smb = Color(0xFF60A5FA)
    val userBolus = Color(0xFFC4B5FD)
    val extendedBolus = Color(0xFFF9A8D4)

    /** Text is white, with less alpha for less important text. */
    val text = Color.White
    val textBody = Color.White.copy(alpha = 0.94f)
    val textNote = Color.White.copy(alpha = 0.78f)
    val textSub = Color.White.copy(alpha = 0.72f)
    val textLabel = Color.White.copy(alpha = 0.66f)
    val textFaint = Color.White.copy(alpha = 0.55f)

    /** Cards and tiles: a white gradient, a white border and a lighter line at the top. */
    val cardFill: Brush = Brush.linearGradient(
        0f to Color.White.copy(alpha = 0.21f),
        0.55f to Color.White.copy(alpha = 0.09f),
        1f to Color.White.copy(alpha = 0.13f),
    )
    val tileFill: Brush = Brush.linearGradient(
        0f to Color.White.copy(alpha = 0.19f),
        1f to Color.White.copy(alpha = 0.08f),
    )
    val cardBorder = Color.White.copy(alpha = 0.34f)
    val tileBorder = Color.White.copy(alpha = 0.30f)
    val highlight = Color.White.copy(alpha = 0.45f)
    val shadow = Color(0xFF05050F)

    /** Round buttons and pills on the glass. */
    val buttonFill = Color.White.copy(alpha = 0.16f)
    val buttonBorder = Color.White.copy(alpha = 0.32f)
    val pdfFill = Color(0xFF7A6AD8).copy(alpha = 0.55f)
    val pdfBorder = Color.White.copy(alpha = 0.40f)

    /** The period selector: a dark pill, the chosen period in white with dark text. */
    val selectorFill = Color(0xFF141222).copy(alpha = 0.42f)
    val selectorBorder = Color.White.copy(alpha = 0.28f)
    val selectedFill = Color.White.copy(alpha = 0.92f)
    val selectedText = Color(0xFF221D3D)

    /** Pills that carry a meaning: a target met (green), a target not met or a warning (amber), an alert (red). */
    val goodFill = inRange.copy(alpha = 0.22f)
    val goodBorder = inRange.copy(alpha = 0.45f)
    val goodText = Color(0xFFA7F3D0)
    val warnFill = high.copy(alpha = 0.16f)
    val warnBorder = high.copy(alpha = 0.40f)
    val warnText = Color(0xFFFDE68A)
    val alertFill = low.copy(alpha = 0.20f)
    val alertBorder = Color(0xFFF87171).copy(alpha = 0.50f)
    val alertText = Color(0xFFFECACA)

    /** The reference pill under an AI cause. */
    val refFill = Color(0xFF8B7CE6).copy(alpha = 0.28f)
    val refBorder = Color(0xFFA79AE0).copy(alpha = 0.55f)
    val refText = Color(0xFFD6CCFF)

    /** Charts on the dark background. */
    val chartGrid = Color.White.copy(alpha = 0.16f)
    val chartAxis = Color.White.copy(alpha = 0.65f)
    val chartNoData = Color.White.copy(alpha = 0.40f)
    val agpWideBand = Color(0xFFA79AE0).copy(alpha = 0.30f)
    val agpNarrowBand = Color(0xFFA79AE0).copy(alpha = 0.55f)
    val agpMedian = Color(0xFFDDD3FF)
    val hypoBar = Color(0xFFF87171).copy(alpha = 0.75f)
    val hypoBarVeryLow = low

    /** Sizes. */
    val cardRadius = 26.dp
    val tileRadius = 22.dp
    val boxRadius = 14.dp
    val refRadius = 8.dp
    val pillRadius = 999.dp
    val border = 1.dp
    val buttonSize = 38.dp
    val segmentHeight = 36.dp
    val numberSize = 21.dp
    val shadowSpread = 1.5.dp
    val shadowDrop = 6.dp
    const val SHADOW_LAYERS = 8
    const val SHADOW_LAYER_ALPHA = 0.035f

    /**
     * The material colors inside the screen, so buttons, check boxes and progress bars are readable on the dark
     * background without a color on each of them.
     */
    val colorScheme: ColorScheme = darkColorScheme(
        primary = Color(0xFFC4B5FD),
        onPrimary = selectedText,
        secondaryContainer = buttonFill,
        onSecondaryContainer = text,
        surface = Color.Transparent,
        onSurface = text,
        surfaceVariant = buttonFill,
        onSurfaceVariant = textSub,
        background = backgroundMiddle,
        onBackground = text,
        error = alertText,
        outline = chartNoData,
        outlineVariant = chartGrid,
    )

    /** The color of a consensus band. */
    fun band(band: GlucoseBand): Color = when (band) {
        GlucoseBand.VERY_HIGH -> veryHigh
        GlucoseBand.HIGH      -> high
        GlucoseBand.IN_RANGE  -> inRange
        GlucoseBand.LOW       -> low
        GlucoseBand.VERY_LOW  -> veryLow
    }
}

/**
 * Draws a glass surface behind the content: a soft shadow around it (never under it, so the translucent fill stays
 * clear), the [fill], a thin [borderColor] line and a lighter line at the top. A [radius] larger than half the height
 * makes a pill.
 */
internal fun Modifier.glass(
    radius: Dp,
    fill: Brush = ReportGlass.cardFill,
    borderColor: Color = ReportGlass.cardBorder,
    shadow: Boolean = true,
): Modifier = drawBehind {
    val r = minOf(radius.toPx(), size.minDimension / 2f)
    val outline = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(r))) }
    if (shadow) drawShadow(outline, r)
    drawRoundRect(brush = fill, cornerRadius = CornerRadius(r))
    val line = ReportGlass.border.toPx()
    drawRoundRect(
        color = borderColor,
        topLeft = Offset(line / 2f, line / 2f),
        size = Size(size.width - line, size.height - line),
        cornerRadius = CornerRadius(r - line / 2f),
        style = Stroke(width = line),
    )
    if (size.width > 2f * r) {
        drawLine(ReportGlass.highlight, Offset(r, line * 1.5f), Offset(size.width - r, line * 1.5f), strokeWidth = line)
    }
}

/** A soft shadow made of rounded layers, a little lower than the card, drawn only outside the card. */
private fun DrawScope.drawShadow(outline: Path, radius: Float) {
    val spread = ReportGlass.shadowSpread.toPx()
    val drop = ReportGlass.shadowDrop.toPx()
    clipPath(outline, clipOp = ClipOp.Difference) {
        for (layer in 1..ReportGlass.SHADOW_LAYERS) {
            val grow = layer * spread
            drawRoundRect(
                color = ReportGlass.shadow.copy(alpha = ReportGlass.SHADOW_LAYER_ALPHA),
                topLeft = Offset(-grow, drop - grow),
                size = Size(size.width + 2f * grow, size.height + 2f * grow),
                cornerRadius = CornerRadius(radius + grow),
            )
        }
    }
}

/** The fixed dark background of the report, with soft colored lights in the zone colors and the AIMI violet. */
@Composable
internal fun GlassBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(
                    Brush.linearGradient(
                        0f to ReportGlass.backgroundTop,
                        0.55f to ReportGlass.backgroundMiddle,
                        1f to ReportGlass.backgroundBottom,
                        start = Offset(size.width * 0.4f, 0f),
                        end = Offset(size.width * 0.6f, size.height),
                    )
                )
                light(ReportGlass.inRange, 0.50f, 0.88f, -0.04f, 0.75f)
                light(ReportGlass.violet, 0.62f, -0.12f, 0.26f, 0.85f)
                light(ReportGlass.high, 0.34f, 1.04f, 0.58f, 0.70f)
                light(ReportGlass.low, 0.20f, -0.06f, 0.70f, 0.55f)
                light(ReportGlass.blue, 0.40f, 0.12f, 0.96f, 0.75f)
            },
        content = content,
    )
}

/** One soft round light: [x] and [y] are shares of the width and the height, [radius] a share of the width. */
private fun DrawScope.light(color: Color, alpha: Float, x: Float, y: Float, radius: Float) {
    val center = Offset(size.width * x, size.height * y)
    val r = size.width * radius
    drawRect(Brush.radialGradient(listOf(color.copy(alpha = alpha), Color.Transparent), center = center, radius = r))
}

/** A glass card with its content in a column. */
@Composable
internal fun GlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .glass(ReportGlass.cardRadius)
            .padding(AapsSpacing.extraLarge),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
        content = content,
    )
}

/** A small glass tile, for one number. */
@Composable
internal fun GlassTile(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .glass(ReportGlass.tileRadius, fill = ReportGlass.tileFill, borderColor = ReportGlass.tileBorder)
            .padding(horizontal = AapsSpacing.extraLarge, vertical = AapsSpacing.large),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.extraSmall),
        content = content,
    )
}

/** A pill with a short text, and an optional icon in front. */
@Composable
internal fun GlassPill(
    text: String,
    fill: Color,
    borderColor: Color,
    textColor: Color,
    icon: ImageVector? = null,
    radius: Dp = ReportGlass.pillRadius,
) {
    Row(
        modifier = Modifier
            .glass(radius, fill = SolidColor(fill), borderColor = borderColor, shadow = false)
            .padding(horizontal = AapsSpacing.medium + AapsSpacing.small, vertical = AapsSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
    ) {
        icon?.let { Icon(imageVector = it, contentDescription = null, tint = textColor, modifier = Modifier.size(AapsSpacing.large + AapsSpacing.extraSmall)) }
        Text(text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = textColor)
    }
}
