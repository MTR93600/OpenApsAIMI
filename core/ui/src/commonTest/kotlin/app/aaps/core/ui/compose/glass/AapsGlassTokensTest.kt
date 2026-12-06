package app.aaps.core.ui.compose.glass

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import app.aaps.core.keys.StringKey
import app.aaps.core.ui.UiStyle
import app.aaps.core.ui.compose.aapsColorScheme
import app.aaps.core.ui.compose.aapsGlassTokens
import app.aaps.core.ui.compose.classicColorScheme
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** How Android dims the screen behind a dialog, at its strongest: black at 60 %. */
private val PLATFORM_DIM = Color(0x99000000)

/**
 * The choice between the Classic and the Glass style, and the rules the Glass colors must keep:
 * Classic unchanged, Glass by default, readable text in both variants.
 */
class AapsGlassTokensTest {

    @Test
    fun `glass is the default style`() {
        assertEquals("glass", StringKey.GeneralUiStyle.defaultValue)
        assertEquals(UiStyle.GLASS, UiStyle.fromString(StringKey.GeneralUiStyle.defaultValue))
        assertEquals(setOf("glass", "classic"), StringKey.GeneralUiStyle.entries.keys)
    }

    @Test
    fun `a missing or unknown style value gives glass`() {
        assertEquals(UiStyle.GLASS, UiStyle.fromString(null))
        assertEquals(UiStyle.GLASS, UiStyle.fromString("something else"))
        assertEquals(UiStyle.CLASSIC, UiStyle.fromString("classic"))
    }

    @Test
    fun `the glass tokens follow the dark mode setting`() {
        assertSame(AapsGlass.Dark, aapsGlassTokens(UiStyle.GLASS, isDark = true))
        assertSame(AapsGlass.Light, aapsGlassTokens(UiStyle.GLASS, isDark = false))
        assertTrue(AapsGlass.Dark.isDark)
        assertTrue(!AapsGlass.Light.isDark)
    }

    @Test
    fun `classic has no glass tokens`() {
        assertNull(aapsGlassTokens(UiStyle.CLASSIC, isDark = true))
        assertNull(aapsGlassTokens(UiStyle.CLASSIC, isDark = false))
    }

    @Test
    fun `classic keeps exactly the colors the app always had`() {
        // The colors AapsTheme used before the style setting existed.
        val oldLight = lightColorScheme()
        val oldDark = darkColorScheme(secondaryContainer = Color(0xFF635F6A))
        for (overAmbient in listOf(true, false)) {
            assertEquals(colors(oldLight), colors(aapsColorScheme(UiStyle.CLASSIC, isDark = false, overAmbient = overAmbient)))
            assertEquals(colors(oldDark), colors(aapsColorScheme(UiStyle.CLASSIC, isDark = true, overAmbient = overAmbient)))
        }
        assertEquals(colors(oldLight), colors(classicColorScheme(isDark = false)))
        assertEquals(colors(oldDark), colors(classicColorScheme(isDark = true)))
    }

    @Test
    fun `glass keeps the classic accent colors`() {
        for (isDark in listOf(true, false)) {
            val classic = classicColorScheme(isDark)
            val glass = aapsColorScheme(UiStyle.GLASS, isDark, overAmbient = true)
            assertEquals(classic.primary, glass.primary)
            assertEquals(classic.secondary, glass.secondary)
            assertEquals(classic.error, glass.error)
            assertEquals(classic.inverseSurface, glass.inverseSurface)
        }
    }

    @Test
    fun `glass background is see through only over the colored background`() {
        for (isDark in listOf(true, false)) {
            val tokens = AapsGlass.tokens(isDark)
            val over = aapsColorScheme(UiStyle.GLASS, isDark, overAmbient = true)
            val alone = aapsColorScheme(UiStyle.GLASS, isDark, overAmbient = false)
            assertEquals(Color.Transparent, over.background)
            assertEquals(tokens.surfaceOverAmbient, over.surface)
            assertEquals(1f, alone.background.alpha, "background without the colored background must be opaque")
            assertEquals(1f, alone.surface.alpha, "surface without the colored background must be opaque")
        }
    }

    @Test
    fun `menus text fields dialogs and sheets stay opaque in glass`() {
        for (isDark in listOf(true, false)) {
            val scheme = aapsColorScheme(UiStyle.GLASS, isDark, overAmbient = true)
            val containers = listOf(
                scheme.surfaceContainerLowest,
                scheme.surfaceContainerLow,
                scheme.surfaceContainer,
                scheme.surfaceContainerHigh,
                scheme.surfaceContainerHighest,
                scheme.surfaceVariant,
                AapsGlass.tokens(isDark).sheet,
            )
            for (color in containers) assertEquals(1f, color.alpha, "$color in dark=$isDark")
            assertTrue(scheme.surface.alpha >= 0.9f, "surface must be nearly opaque")
        }
    }

    @Test
    fun `dialogs are opaque and the navigation bar is nearly opaque`() {
        for (tokens in listOf(AapsGlass.Light, AapsGlass.Dark)) {
            assertTrue(tokens.navBar.alpha >= 0.9f, "nav bar in dark=${tokens.isDark}")
            assertTrue(tokens.dialogFillStart.alpha == 1f, "dialog in dark=${tokens.isDark}")
            assertTrue(tokens.dialogFillEnd.alpha == 1f, "dialog in dark=${tokens.isDark}")
        }
    }

    @Test
    fun `glass text has a contrast of 4_5 or more on cards and on the background`() {
        for (tokens in listOf(AapsGlass.Light, AapsGlass.Dark)) {
            for (background in backgrounds(tokens)) {
                val card = tokens.cardFillEnd.compositeOver(background)
                for ((name, text) in texts(tokens)) {
                    val onCard = contrast(text.compositeOver(card), card)
                    val onBackground = contrast(text.compositeOver(background), background)
                    assertTrue(onCard >= 4.5, "$name on a card, dark=${tokens.isDark}: $onCard")
                    assertTrue(onBackground >= 4.5, "$name on the background, dark=${tokens.isDark}: $onBackground")
                }
            }
        }
    }

    @Test
    fun `dialog text has a contrast of 4_5 or more`() {
        for (tokens in listOf(AapsGlass.Light, AapsGlass.Dark)) {
            // Behind a dialog: the screen as it is, or dimmed by the platform (Android dims it with black).
            val behindDialog = backgrounds(tokens).flatMap { listOf(it, PLATFORM_DIM.compositeOver(it)) }
            for (behind in behindDialog) {
                for (fill in listOf(tokens.dialogFillStart, tokens.dialogFillEnd)) {
                    val dialog = fill.compositeOver(behind)
                    for ((name, text) in texts(tokens)) {
                        val value = contrast(text.compositeOver(dialog), dialog)
                        assertTrue(value >= 4.5, "$name on a dialog, dark=${tokens.isDark}: $value")
                    }
                }
            }
        }
    }

    @Test
    fun `a switch that is on keeps 3 to 1 against a card`() {
        // 3:1 is the rule for a control that is not text.
        for (tokens in listOf(AapsGlass.Light, AapsGlass.Dark)) {
            for (background in backgrounds(tokens)) {
                val card = tokens.cardFillEnd.compositeOver(background)
                val value = contrast(tokens.switchOn, card)
                assertTrue(value >= 3.0, "switch on, dark=${tokens.isDark}: $value")
            }
        }
    }

    @Test
    fun `white text on the violet and the red buttons keeps 4_5 to 1`() {
        val stops = listOf(
            "violet start" to AapsGlass.buttonAccentStart,
            "violet end" to AapsGlass.accentEnd,
            "red start" to AapsGlass.warningStart,
            "red end" to AapsGlass.warningEnd,
        )
        for ((name, fill) in stops) {
            val value = contrast(AapsGlass.onAccent, fill)
            assertTrue(value >= 4.5, "white on $name: $value")
        }
    }

    private fun texts(tokens: AapsGlassTokens) = listOf("text1" to tokens.text1, "text2" to tokens.text2, "text3" to tokens.text3)

    /**
     * Every stop of the base gradient, alone and under each light at half strength. The centers of
     * the lights are at the edges of the screen, so text never sits under a light at full strength.
     */
    private fun backgrounds(tokens: AapsGlassTokens): List<Color> =
        listOf(tokens.ambientTop, tokens.ambientMiddle, tokens.ambientBottom).flatMap { base ->
            listOf(base) + tokens.ambientLights.map { light -> light.color.copy(alpha = light.color.alpha / 2f).compositeOver(base) }
        }

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble()
        val lb = b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    private fun colors(scheme: ColorScheme): List<Color> = listOf(
        scheme.primary, scheme.onPrimary, scheme.primaryContainer, scheme.onPrimaryContainer, scheme.inversePrimary,
        scheme.secondary, scheme.onSecondary, scheme.secondaryContainer, scheme.onSecondaryContainer,
        scheme.tertiary, scheme.onTertiary, scheme.tertiaryContainer, scheme.onTertiaryContainer,
        scheme.background, scheme.onBackground, scheme.surface, scheme.onSurface,
        scheme.surfaceVariant, scheme.onSurfaceVariant, scheme.surfaceTint,
        scheme.inverseSurface, scheme.inverseOnSurface,
        scheme.error, scheme.onError, scheme.errorContainer, scheme.onErrorContainer,
        scheme.outline, scheme.outlineVariant, scheme.scrim,
        scheme.surfaceBright, scheme.surfaceDim,
        scheme.surfaceContainer, scheme.surfaceContainerHigh, scheme.surfaceContainerHighest,
        scheme.surfaceContainerLow, scheme.surfaceContainerLowest,
    )
}
