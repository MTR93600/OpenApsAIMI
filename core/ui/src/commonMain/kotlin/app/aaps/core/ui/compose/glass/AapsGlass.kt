package app.aaps.core.ui.compose.glass

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * One soft round light of the ambient background.
 *
 * @param color the light at its center, with its alpha
 * @param x center as a share of the width (may be outside 0..1, then the center is off screen)
 * @param y center as a share of the height
 * @param radius as a share of the width
 */
@Immutable
data class GlassLight(val color: Color, val x: Float, val y: Float, val radius: Float)

/**
 * Every color of the Glass style, for one variant (light or dark). Taken from the approved mockup
 * (`.g-light` and `.g-dark`), see [AapsGlass.Light] and [AapsGlass.Dark].
 *
 * There is no blur in this app (no extra library): a glass surface is a see-through gradient over the
 * ambient background, with a thin light edge, a lighter line at the top and a soft shadow.
 */
@Immutable
data class AapsGlassTokens(
    val isDark: Boolean,
    /** Main text and icons. */
    val text1: Color,
    /** Secondary text: summaries, values, labels. */
    val text2: Color,
    /** Least important text: category titles, chevrons. Still 4.5:1 or more, see [AapsGlass]. */
    val text3: Color,
    /** Card fill: [cardFillStart] at the corners, [cardFillEnd] in the middle. */
    val cardFillStart: Color,
    val cardFillEnd: Color,
    /** The thin line around a glass surface. */
    val edge: Color,
    /** The lighter line at the top of a glass surface. */
    val highlight: Color,
    /** The soft shadow around a card, with its full alpha. */
    val shadow: Color,
    val divider: Color,
    /** Empty part of a switch, a slider or a gauge. */
    val track: Color,
    /**
     * The track of a switch that is on: green, as in the mockup. Darker in the light variant, so it
     * keeps 3:1 against a card (the rule for a control that is not text).
     */
    val switchOn: Color,
    /** The small rounded square behind the icon of a settings row. */
    val iconTile: Color,
    /** The bottom navigation bar. Nearly opaque, so text under it never shows through its labels. */
    val navBar: Color,
    /** Dialogs and dose confirmations: fully opaque, so nothing behind can show through a dose. */
    val dialogFillStart: Color,
    val dialogFillEnd: Color,
    /** A bottom sheet. Opaque: a sheet carries its own content. */
    val sheet: Color,
    /** Material `surface` over the ambient background: nearly opaque, tinted. */
    val surfaceOverAmbient: Color,
    /** Material surface containers (menus, text fields, dialogs, sheets): opaque, so they stay readable. */
    val surfaceContainerLowest: Color,
    val surfaceContainerLow: Color,
    val surfaceContainer: Color,
    val surfaceContainerHigh: Color,
    val surfaceContainerHighest: Color,
    /** The ambient background, from top to bottom, under the [ambientLights]. */
    val ambientTop: Color,
    val ambientMiddle: Color,
    val ambientBottom: Color,
    val ambientLights: List<GlassLight>,
) {

    /** The card fill, corner to corner: start, end at 60 %, start again. */
    val cardFill: Brush
        get() = Brush.linearGradient(0f to cardFillStart, 0.6f to cardFillEnd, 1f to cardFillStart)

    /** The fill of a small element (button, pill, search field): start to end. */
    val tileFill: Brush
        get() = Brush.linearGradient(listOf(cardFillStart, cardFillEnd))

    val dialogFill: Brush
        get() = Brush.linearGradient(listOf(dialogFillStart, dialogFillEnd))
}

/**
 * The Glass style: both variants, the shared accent colors and the sizes.
 *
 * Values are from the approved mockup, with one change: [AapsGlassTokens.text3] is darker in light mode
 * (alpha 0.64 instead of 0.48) and brighter in dark mode (0.66 instead of 0.55). With the mockup values
 * it was near 3:1 and the owner asked for 4.5:1 or more. The check is in `AapsGlassTokensTest`: every
 * text color against a card and against the bare background, where the lights are at half strength
 * (the centers of the lights are at the edges of the screen).
 */
object AapsGlass {

    val Dark = AapsGlassTokens(
        isDark = true,
        text1 = Color(0xFFFFFFFF),
        text2 = Color(0xB8FFFFFF),
        text3 = Color(0xA8FFFFFF),
        cardFillStart = Color(0x33FFFFFF),
        cardFillEnd = Color(0x14FFFFFF),
        edge = Color(0x52FFFFFF),
        highlight = Color(0x6BFFFFFF),
        shadow = Color(0x4D050514),
        divider = Color(0x1FFFFFFF),
        track = Color(0x38FFFFFF),
        switchOn = Color(0xFF34C38F),
        iconTile = Color(0x4D8B7CF0),
        navBar = Color(0xEB1A182A),
        dialogFillStart = Color(0xFF3C3660),
        dialogFillEnd = Color(0xFF221F38),
        sheet = Color(0xFF1C1A2B),
        surfaceOverAmbient = Color(0xEB221F38),
        surfaceContainerLowest = Color(0xFF121120),
        surfaceContainerLow = Color(0xFF1C1A2B),
        surfaceContainer = Color(0xFF221F34),
        surfaceContainerHigh = Color(0xFF2B2842),
        surfaceContainerHighest = Color(0xFF343050),
        ambientTop = Color(0xFF1D1A2E),
        ambientMiddle = Color(0xFF12121E),
        ambientBottom = Color(0xFF0E1420),
        ambientLights = listOf(
            GlassLight(Color(0x7334D399), x = 0.90f, y = -0.04f, radius = 0.78f),
            GlassLight(Color(0x997C6CD6), x = -0.12f, y = 0.28f, radius = 0.85f),
            GlassLight(Color(0x4DF59E0B), x = 1.06f, y = 0.60f, radius = 0.68f),
            GlassLight(Color(0x613882F6), x = 0.10f, y = 0.98f, radius = 0.78f),
        ),
    )

    val Light = AapsGlassTokens(
        isDark = false,
        text1 = Color(0xFF1A1830),
        text2 = Color(0xA81A1830),
        text3 = Color(0xA31A1830),
        cardFillStart = Color(0xC7FFFFFF),
        cardFillEnd = Color(0x85FFFFFF),
        edge = Color(0xF2FFFFFF),
        highlight = Color(0xFFFFFFFF),
        shadow = Color(0x243C3278),
        divider = Color(0x1A281E5A),
        track = Color(0x24281E5A),
        switchOn = Color(0xFF1B9469),
        iconTile = Color(0x388B7CF0),
        navBar = Color(0xEDFAF9FF),
        dialogFillStart = Color(0xFFFFFFFF),
        dialogFillEnd = Color(0xFFF7F6FC),
        sheet = Color(0xFFF7F6FC),
        surfaceOverAmbient = Color(0xEBFFFFFF),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF7F6FC),
        surfaceContainer = Color(0xFFF1EFF9),
        surfaceContainerHigh = Color(0xFFECEAF6),
        surfaceContainerHighest = Color(0xFFE5E2F1),
        ambientTop = Color(0xFFF4F2FB),
        ambientMiddle = Color(0xFFEEF1F8),
        ambientBottom = Color(0xFFEAF2F6),
        ambientLights = listOf(
            GlassLight(Color(0x4D34D399), x = 0.92f, y = -0.06f, radius = 0.78f),
            GlassLight(Color(0x619684F0), x = -0.14f, y = 0.26f, radius = 0.85f),
            GlassLight(Color(0x42FBBF24), x = 1.08f, y = 0.62f, radius = 0.68f),
            GlassLight(Color(0x4D60A5FA), x = 0.08f, y = 1.00f, radius = 0.78f),
        ),
    )

    /** The variant for the app's dark mode setting. */
    fun tokens(isDark: Boolean): AapsGlassTokens = if (isDark) Dark else Light

    /** The AIMI violet: floating button and slider, in both variants. */
    val accentStart = Color(0xFF8B7CF0)
    val accentEnd = Color(0xFF6A5FB5)

    /**
     * The main button runs from this violet to [accentEnd]. The mockup starts at [accentStart], but
     * white text on it is only about 3.4:1. This darker violet gives 4.5:1 or more on the whole button.
     */
    val buttonAccentStart = Color(0xFF7060D0)

    /**
     * A button for an action that stops or removes something (for example "Deactivate pod"). Darker
     * than the mockup (#F87171 to #DC2626) for the same reason: white text keeps 4.5:1 or more.
     */
    val warningStart = Color(0xFFDC2626)
    val warningEnd = Color(0xFFB91C1C)

    /** Text and icons on the violet or the red buttons, and on the floating button. */
    val onAccent = Color(0xFFFFFFFF)

    /** The thin light line around a violet or a red button. */
    val accentEdge = Color(0x73FFFFFF)

    /** A disabled glass button is drawn at this opacity, as Material does for disabled content. */
    const val DISABLED_ALPHA = 0.38f

    /** The status dot of a pump: a small round light with a soft ring around it. */
    val StatusDotSize = 10.dp
    val StatusDotRing = 4.dp
    const val STATUS_DOT_RING_ALPHA = 0.22f

    /** The floating button is a rounded square, as in the mockup. */
    val FabRadius = 18.dp

    /** The step bar of a wizard: one short bar per step, with a gap between them. */
    val StepBarHeight = 6.dp
    val StepBarGap = 6.dp

    /** The floating navigation bar keeps this space to the screen sides and to the content below. */
    val NavBarSideMargin = 12.dp
    val NavBarBottomMargin = 8.dp

    /** The filled part of a slider runs from [accentStart] to this lighter violet. */
    val sliderActiveEnd = Color(0xFFA79AE0)

    /** The round thumb of a slider and of a switch: white in both variants, with a soft shadow. */
    val thumb = Color(0xFFFFFFFF)

    val CardRadius = 24.dp

    /**
     * A glass card drawn behind content that keeps its own layout (see `aapsGlassInset`): the space
     * from the side of that content to the card. The graphs of the overview have 16 dp of their own
     * padding, so their card leaves 8 dp on each side of the screen and 8 dp inside.
     */
    val ScreenCardInset = 8.dp

    /**
     * The same for the top of the overview (BG, IOB, COB and the chips). Its rows can come as close
     * as 4 dp to the side, so the card stays 4 dp from the side and does not run under them.
     */
    val HeroCardInset = 4.dp

    /**
     * The least space from the side of the screen to the BG circle on the top of the overview. The
     * running mode arrow and its time label ("25 min") are drawn at the left of the circle, and without
     * this space they crossed the edge of the [HeroCardInset] card.
     */
    val HeroContentStart = 8.dp

    /** Space above and below the content of a glass card that is drawn behind content. */
    val CardContentPadding = 12.dp

    val TileRadius = 20.dp
    val ButtonRadius = 16.dp

    /** Space between two glass buttons side by side or above each other. */
    val ButtonGap = 8.dp

    /** A glass button is at least as high as the touch target, so the drawn tile is the target. */
    val ButtonMinHeight = 48.dp
    val DialogRadius = 30.dp

    /** Larger than half of any height, so the shape is a pill. */
    val PillRadius = 999.dp
    val EdgeWidth = 1.dp

    /** The icon of a settings row sits on a rounded square of this size. */
    val IconTileSize = 30.dp
    val IconTileRadius = 10.dp
    val IconTileIconSize = 18.dp

    /** Space between an icon tile and the text of its row. */
    val IconTileGap = 12.dp

    /** A glass circle behind a top bar button: this much smaller than the 48 dp touch target, on each side. */
    val ButtonSlotInset = 4.dp

    val SliderTrackHeight = 6.dp
    val SliderThumbSize = 22.dp
    val ThumbShadow = 2.dp

    /** The card shadow: [SHADOW_LAYERS] rounded layers, each [ShadowSpread] larger, all [ShadowDrop] lower. */
    val ShadowSpread = 1.5.dp
    val ShadowDrop = 6.dp
    const val SHADOW_LAYERS = 8
}

/**
 * The Glass tokens of the current style, or null in the Classic style. Provided by
 * [app.aaps.core.ui.compose.AapsTheme], read through [app.aaps.core.ui.compose.AapsTheme.glass].
 */
val LocalAapsGlass = staticCompositionLocalOf<AapsGlassTokens?> { null }

/**
 * True below [AapsAmbientBackground] in the Glass style: the colored background is already drawn, so Material
 * `background` can be transparent and a Glass screen does not draw a background of its own.
 */
internal val LocalGlassAmbientDrawn = staticCompositionLocalOf { false }
