package app.aaps.core.ui.compose.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import app.aaps.core.ui.UiStyle
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.aapsColorScheme

/**
 * Draws a glass surface behind the content: a soft shadow around it (never under it, so the
 * see-through fill stays clear), the [fill], a thin [edge] line and a lighter line at the top.
 *
 * A [cornerRadius] larger than half the height makes a pill. This only draws: clip the content with
 * the same corners where a click ripple must stay inside.
 */
fun Modifier.aapsGlass(
    tokens: AapsGlassTokens,
    cornerRadius: Dp = AapsGlass.CardRadius,
    fill: Brush = tokens.cardFill,
    edge: Color = tokens.edge,
    shadow: Boolean = true,
): Modifier = drawBehind {
    drawAapsGlass(tokens, Offset.Zero, size, cornerRadius.toPx(), fill, edge, shadow)
}

/**
 * Draws a glass card behind the content, [horizontal] in from each side. The content keeps its whole
 * width, so a screen whose layout depends on its width (the top of the overview) is laid out exactly as
 * in the Classic style. The content must leave at least [horizontal] free at each side itself.
 */
fun Modifier.aapsGlassInset(
    tokens: AapsGlassTokens,
    horizontal: Dp,
    cornerRadius: Dp = AapsGlass.CardRadius,
): Modifier = drawBehind {
    val inset = horizontal.toPx()
    val area = Size(size.width - 2f * inset, size.height)
    if (area.width > 0f && area.height > 0f) {
        drawAapsGlass(tokens, Offset(inset, 0f), area, cornerRadius.toPx(), tokens.cardFill, tokens.edge, shadow = true)
    }
}

/**
 * Draws a small glass pill behind a slot of buttons (the back button or the actions of a top bar),
 * [AapsGlass.ButtonSlotInset] inside the slot on each side. One button gives a circle, several give one
 * pill around all of them. An empty slot has no size, so nothing is drawn for it.
 */
fun Modifier.aapsGlassButtonSlot(tokens: AapsGlassTokens): Modifier = drawBehind {
    val inset = AapsGlass.ButtonSlotInset.toPx()
    val slot = Size(size.width - 2f * inset, size.height - 2f * inset)
    if (slot.width > 0f && slot.height > 0f) {
        drawAapsGlass(tokens, Offset(inset, inset), slot, slot.minDimension / 2f, tokens.tileFill, tokens.edge, shadow = false)
    }
}

/**
 * A thin [AapsGlassTokens.divider] line at the top, between two rows of a glass card, [inset] from each
 * side. A row that is hidden has no height, so it gets no line and two lines never meet.
 */
fun Modifier.aapsGlassRowDivider(tokens: AapsGlassTokens, inset: Dp): Modifier = drawBehind {
    if (size.height > 0f) {
        val line = AapsGlass.EdgeWidth.toPx()
        val side = inset.toPx()
        drawLine(tokens.divider, Offset(side, line / 2f), Offset(size.width - side, line / 2f), strokeWidth = line)
    }
}

/**
 * The tinted rounded square behind the icon of a settings row, as in the mockup. The icon itself
 * comes from the caller: only rows that already have an icon get a tile.
 */
@Composable
fun GlassIconTile(
    tokens: AapsGlassTokens,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .size(AapsGlass.IconTileSize)
            .clip(RoundedCornerShape(AapsGlass.IconTileRadius))
            .background(tokens.iconTile),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides tokens.text1) {
            content()
        }
    }
}

/** The glass look of [aapsGlass], for a rectangle at [topLeft] of [area]. */
internal fun DrawScope.drawAapsGlass(
    tokens: AapsGlassTokens,
    topLeft: Offset,
    area: Size,
    cornerRadiusPx: Float,
    fill: Brush,
    edge: Color,
    shadow: Boolean,
) {
    val r = minOf(cornerRadiusPx, area.minDimension / 2f)
    val left = topLeft.x
    val top = topLeft.y
    if (shadow) {
        val outline = Path().apply { addRoundRect(RoundRect(left, top, left + area.width, top + area.height, CornerRadius(r))) }
        drawGlassShadow(outline, topLeft, area, r, tokens.shadow)
    }
    drawRoundRect(brush = fill, topLeft = topLeft, size = area, cornerRadius = CornerRadius(r))
    val line = AapsGlass.EdgeWidth.toPx()
    drawRoundRect(
        color = edge,
        topLeft = Offset(left + line / 2f, top + line / 2f),
        size = Size(area.width - line, area.height - line),
        cornerRadius = CornerRadius(r - line / 2f),
        style = Stroke(width = line),
    )
    // The light line at the top follows the rounded corners and fades out going down them, like the
    // inset highlight of the mockup. A straight line stopped short of the corners and looked like a
    // separate bar on small cards and buttons.
    val inset = line * 1.5f
    if (area.width > 2f * inset && area.height > 2f * inset && r > 0f) {
        drawRoundRect(
            brush = Brush.verticalGradient(
                0f to tokens.highlight,
                1f to tokens.highlight.copy(alpha = 0f),
                startY = top,
                endY = top + r,
            ),
            topLeft = Offset(left + inset, top + inset),
            size = Size(area.width - 2f * inset, area.height - 2f * inset),
            cornerRadius = CornerRadius(maxOf(r - inset, 0f)),
            style = Stroke(width = line),
        )
    }
}

/** A soft shadow made of rounded layers, a little lower than the surface, drawn only outside it. */
private fun DrawScope.drawGlassShadow(outline: Path, topLeft: Offset, area: Size, radius: Float, shadow: Color) {
    val spread = AapsGlass.ShadowSpread.toPx()
    val drop = AapsGlass.ShadowDrop.toPx()
    val layerColor = shadow.copy(alpha = shadow.alpha / AapsGlass.SHADOW_LAYERS)
    clipPath(outline, clipOp = ClipOp.Difference) {
        for (layer in 1..AapsGlass.SHADOW_LAYERS) {
            val grow = layer * spread
            drawRoundRect(
                color = layerColor,
                topLeft = Offset(topLeft.x - grow, topLeft.y + drop - grow),
                size = Size(area.width + 2f * grow, area.height + 2f * grow),
                cornerRadius = CornerRadius(radius + grow),
            )
        }
    }
}

/**
 * A glass card: [aapsGlass] behind [content], with the main glass text color for the content.
 *
 * Takes the [tokens] of the Glass style ([AapsTheme.glass]): it is meant for the Glass branch of a
 * component, never for the Classic style.
 */
@Composable
fun GlassSurface(
    tokens: AapsGlassTokens,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = AapsGlass.CardRadius,
    content: @Composable BoxScope.() -> Unit
) {
    Box(modifier = modifier.aapsGlass(tokens, cornerRadius)) {
        CompositionLocalProvider(LocalContentColor provides tokens.text1) {
            content()
        }
    }
}

/**
 * The colored background of the Glass style: a soft gradient with four round lights in the zone
 * colors and the AIMI violet. Drawn once, under the whole app.
 *
 * Below it Material `background` and `surface` become see-through, so screens show the lights.
 */
@Composable
private fun GlassAmbientBackground(
    tokens: AapsGlassTokens,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    // MaterialTheme sets its own text style; keep the one AapsTheme chose (no font padding).
    val textStyle = LocalTextStyle.current
    Box(modifier = modifier.drawBehind { drawGlassAmbient(tokens) }) {
        MaterialTheme(
            colorScheme = aapsColorScheme(UiStyle.GLASS, tokens.isDark, overAmbient = true),
            typography = MaterialTheme.typography,
            shapes = MaterialTheme.shapes,
        ) {
            CompositionLocalProvider(LocalGlassAmbientDrawn provides true, LocalTextStyle provides textStyle) {
                content()
            }
        }
    }
}

/**
 * The Glass ambient background when the Glass style is on, and only [content] in the Classic style, so
 * Classic stays exactly as it was.
 */
@Composable
fun AapsAmbientBackground(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val tokens = AapsTheme.glass
    if (tokens == null) {
        content()
    } else {
        GlassAmbientBackground(tokens = tokens, modifier = modifier) { content() }
    }
}

/**
 * Draws the colored Glass background of [tokens] behind the content, in any style.
 *
 * Only for a screen that has a fixed glass look of its own and keeps it in the Classic style too (the AIMI
 * report). Everything else uses [AapsAmbientBackground], which draws nothing in the Classic style.
 */
fun Modifier.aapsGlassAmbient(tokens: AapsGlassTokens): Modifier = drawBehind { drawGlassAmbient(tokens) }

/** The base gradient, nearly vertical, and the soft lights over it. */
internal fun DrawScope.drawGlassAmbient(tokens: AapsGlassTokens) {
    drawRect(
        Brush.linearGradient(
            0f to tokens.ambientTop,
            0.55f to tokens.ambientMiddle,
            1f to tokens.ambientBottom,
            start = Offset(size.width * 0.4f, 0f),
            end = Offset(size.width * 0.6f, size.height),
        )
    )
    for (light in tokens.ambientLights) {
        val center = Offset(size.width * light.x, size.height * light.y)
        val r = size.width * light.radius
        drawRect(Brush.radialGradient(listOf(light.color, light.color.copy(alpha = 0f)), center = center, radius = r))
    }
}

/**
 * The colored background again, but only in the band of the system status bar, over the content.
 *
 * Content that scrolls under the status bar would make the clock and the icons hard to read. Classic
 * covers that band with a solid strip; in Glass a solid strip would cut the colored background. This
 * draws the same background in that band, so the band looks like the background and the content
 * scrolls away under it. It has no click handling, so touches go through to the content.
 */
@Composable
fun GlassAmbientStatusBarBand(tokens: AapsGlassTokens, modifier: Modifier = Modifier) {
    val bandHeight = WindowInsets.statusBars.getTop(LocalDensity.current).toFloat()
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                if (bandHeight > 0f) clipRect(bottom = bandHeight) { drawGlassAmbient(tokens) }
            }
    )
}
