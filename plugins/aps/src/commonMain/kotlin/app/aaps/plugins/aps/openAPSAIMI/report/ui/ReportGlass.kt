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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.glass.AapsGlass
import app.aaps.core.ui.compose.glass.AapsGlassTokens
import app.aaps.core.ui.compose.glass.aapsGlass
import app.aaps.core.ui.compose.glass.aapsGlassAmbient
import app.aaps.core.utils.glucosestats.GlucoseBand

/**
 * The "glass" look of the AIMI report screen: a dark background with soft colored lights, and translucent cards over
 * it.
 *
 * The owner chose this fixed dark look for this screen on 2026-12-05: it does not follow the light or dark theme of
 * the app, nor the Glass or Classic style, and it was like this before the app got its Glass style. Since then the
 * background, the cards, the edges, the shadow, the main text colors and the corners come from the dark variant of
 * the app Glass style ([tokens], see [AapsGlass]), drawn with [aapsGlass], so there is one glass system. Only the
 * colors that carry a meaning on this screen (zones, insulin parts, pills, charts) are kept here.
 */
internal object ReportGlass {

    /** The Glass tokens of the report: always the dark variant. */
    val tokens: AapsGlassTokens = AapsGlass.Dark

    /** Zone colors, bright enough to read on the dark background. */
    val inRange = Color(0xFF34D399)
    val high = Color(0xFFF59E0B)
    val veryHigh = Color(0xFFC2410C)
    val low = Color(0xFFEF4444)
    val veryLow = Color(0xFF991B1B)

    /** Insulin parts. */
    val basal = Color(0xFF67E8F9)
    val smb = Color(0xFF60A5FA)
    val userBolus = Color(0xFFC4B5FD)
    val extendedBolus = Color(0xFFF9A8D4)

    /**
     * Text, from the Glass tokens. Titles and body text use [AapsGlassTokens.text1], notes and sub lines
     * [AapsGlassTokens.text2], labels and the least important text [AapsGlassTokens.text3], which keeps 4.5:1 or more.
     */
    val text = tokens.text1
    val textBody = tokens.text1
    val textNote = tokens.text2
    val textSub = tokens.text2
    val textLabel = tokens.text3
    val textFaint = tokens.text3

    /** Tiles: the glass fill and edge of the tokens. A card uses the defaults of [aapsGlass]. */
    val tileFill: Brush = tokens.tileFill
    val tileBorder = tokens.edge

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

    /** Sizes. The corners of cards, tiles and pills are the ones of the Glass style. */
    val cardRadius = AapsGlass.CardRadius
    val tileRadius = AapsGlass.TileRadius
    val boxRadius = 14.dp
    val refRadius = 8.dp
    val pillRadius = AapsGlass.PillRadius
    val buttonSize = 38.dp
    val segmentHeight = 36.dp
    val numberSize = 21.dp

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
        background = tokens.ambientMiddle,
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
 * The fixed dark background of the report: the ambient background of the dark Glass tokens, with its soft lights in
 * the zone colors and the AIMI violet. Drawn in the Glass and in the Classic style.
 */
@Composable
internal fun GlassBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .aapsGlassAmbient(ReportGlass.tokens),
        content = content,
    )
}

/** A glass card with its content in a column. */
@Composable
internal fun GlassCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .aapsGlass(ReportGlass.tokens, ReportGlass.cardRadius)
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
            .aapsGlass(ReportGlass.tokens, ReportGlass.tileRadius, fill = ReportGlass.tileFill, edge = ReportGlass.tileBorder)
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
            .aapsGlass(ReportGlass.tokens, radius, fill = SolidColor(fill), edge = borderColor, shadow = false)
            .padding(horizontal = AapsSpacing.medium + AapsSpacing.small, vertical = AapsSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
    ) {
        icon?.let { Icon(imageVector = it, contentDescription = null, tint = textColor, modifier = Modifier.size(AapsSpacing.large + AapsSpacing.extraSmall)) }
        Text(text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = textColor)
    }
}
