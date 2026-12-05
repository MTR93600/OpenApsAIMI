package app.aaps.core.ui.compose

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.glass.AapsAmbientBackground
import app.aaps.core.ui.compose.glass.AapsGlass
import app.aaps.core.ui.compose.glass.AapsGlassTokens
import app.aaps.core.ui.compose.glass.GlassColors
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [AapsTheme] reads the style setting with the dark mode setting: Glass tokens in the Glass style,
 * none and the old colors in the Classic style, and a see-through background only under the ambient
 * background of the app root.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AapsThemeStyleTest {

    @get:Rule
    val compose = createComposeRule()

    private class Seen(var glass: AapsGlassTokens? = null, var scheme: ColorScheme? = null, var rootScheme: ColorScheme? = null)

    private fun render(style: String, darkMode: String): Seen {
        val preferences = mock<Preferences> {
            on { observe(StringKey.GeneralDarkMode) } doReturn MutableStateFlow(darkMode)
            on { observe(StringKey.GeneralUiStyle) } doReturn MutableStateFlow(style)
        }
        val seen = Seen()
        compose.setContent {
            CompositionLocalProvider(LocalPreferences provides preferences) {
                AapsTheme {
                    seen.rootScheme = MaterialTheme.colorScheme
                    AapsAmbientBackground {
                        seen.glass = AapsTheme.glass
                        seen.scheme = MaterialTheme.colorScheme
                    }
                }
            }
        }
        compose.waitForIdle()
        return seen
    }

    @Test
    fun glassDarkGivesTheDarkTokens() {
        val seen = render(style = "glass", darkMode = "dark")
        assertThat(seen.glass).isSameInstanceAs(AapsGlass.Dark)
        assertThat(seen.scheme?.background).isEqualTo(Color.Transparent)
        assertThat(seen.rootScheme?.background).isEqualTo(AapsGlass.Dark.ambientMiddle)
    }

    @Test
    fun glassLightGivesTheLightTokens() {
        val seen = render(style = "glass", darkMode = "light")
        assertThat(seen.glass).isSameInstanceAs(AapsGlass.Light)
        assertThat(seen.scheme?.surface).isEqualTo(AapsGlass.Light.surfaceOverAmbient)
    }

    @Test
    fun anUnknownStyleGivesGlass() {
        assertThat(render(style = "", darkMode = "light").glass).isSameInstanceAs(AapsGlass.Light)
    }

    @Test
    fun classicDarkHasNoGlassAndTheOldColors() = assertClassic(dark = true)

    @Test
    fun classicLightHasNoGlassAndTheOldColors() = assertClassic(dark = false)

    private fun assertClassic(dark: Boolean) {
        val seen = render(style = "classic", darkMode = if (dark) "dark" else "light")
        val old = classicColorScheme(dark)
        assertThat(seen.glass).isNull()
        for (scheme in listOf(seen.scheme, seen.rootScheme)) {
            assertThat(scheme?.background).isEqualTo(old.background)
            assertThat(scheme?.surface).isEqualTo(old.surface)
            assertThat(scheme?.primary).isEqualTo(old.primary)
            assertThat(scheme?.secondaryContainer).isEqualTo(old.secondaryContainer)
            assertThat(scheme?.surfaceContainer).isEqualTo(old.surfaceContainer)
        }
    }

    /**
     * Stats, Treatments and the Glass homes were Glass screens before the style setting existed. In
     * Classic their neutral colors must stay the old ones; in Glass they are the Glass tokens.
     */
    @Test
    fun glassScreenColorsStayTheOldOnesInClassic() {
        val seen = glassScreenColors()
        assertThat(seen.getValue("classic" to true)).isEqualTo(listOf(Color(0xFFF8FAFC), Color(0xFF070E1B), Color(0xFF0E1828)))
        assertThat(seen.getValue("classic" to false)).isEqualTo(listOf(Color(0xFF0F172A), Color(0xFFF1F5F9), Color(0xFFF1F5F9)))
        for (dark in listOf(true, false)) {
            val tokens = AapsGlass.tokens(dark)
            assertThat(seen.getValue("glass" to dark)).isEqualTo(listOf(tokens.text1, tokens.ambientTop, tokens.sheet))
        }
    }

    /**
     * The text, top background and sheet colors that [GlassColors] gives inside [AapsTheme], for each
     * style and dark mode. All in one composition: a test can set its content only once.
     */
    private fun glassScreenColors(): Map<Pair<String, Boolean>, List<Color>> {
        val seen = mutableMapOf<Pair<String, Boolean>, List<Color>>()
        compose.setContent {
            for (style in listOf("classic", "glass")) {
                for (dark in listOf(true, false)) {
                    val preferences = mock<Preferences> {
                        on { observe(StringKey.GeneralDarkMode) } doReturn MutableStateFlow(if (dark) "dark" else "light")
                        on { observe(StringKey.GeneralUiStyle) } doReturn MutableStateFlow(style)
                    }
                    CompositionLocalProvider(LocalPreferences provides preferences) {
                        AapsTheme {
                            seen[style to dark] = listOf(GlassColors.textBright(dark), GlassColors.screenBgTop(dark), GlassColors.sheetBg(dark))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        return seen
    }
}
