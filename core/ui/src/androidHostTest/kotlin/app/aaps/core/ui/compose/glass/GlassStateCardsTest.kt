package app.aaps.core.ui.compose.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.UiStyle
import app.aaps.core.ui.compose.AapsElevatedCard
import app.aaps.core.ui.compose.AapsSolidCard
import app.aaps.core.ui.compose.AapsStateCard
import app.aaps.core.ui.compose.aapsColorScheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The cards of the dose screens and of the carousels (wave 2): [AapsSolidCard] must be opaque in Glass,
 * so nothing behind can show through a dose; a card in a state keeps its state color; the Classic branch
 * keeps the old fill.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class GlassStateCardsTest {

    @get:Rule
    val compose = createComposeRule()

    private fun renderGlass(isDark: Boolean, content: @Composable () -> Unit) = compose.setContent {
        MaterialTheme(colorScheme = aapsColorScheme(UiStyle.GLASS, isDark, overAmbient = true)) {
            CompositionLocalProvider(LocalAapsGlass provides AapsGlass.tokens(isDark)) {
                content()
            }
        }
    }

    /** The card sits on [under]; the test reads the middle of the card. */
    @Composable
    private fun OnBackground(under: Color, card: @Composable () -> Unit) {
        Box(Modifier.size(TEST_SIZE).background(under).testTag(ROOT_TAG)) {
            Box(Modifier.fillMaxSize().padding(CARD_MARGIN)) { card() }
        }
    }

    private fun middle(): Color {
        val map: PixelMap = compose.onNodeWithTag(ROOT_TAG).captureToImage().toPixelMap()
        return map[map.width / 2, map.height / 2]
    }

    @Test
    fun solidCardIsOpaqueInGlassLight() {
        var under by mutableStateOf(Color.Red)
        renderGlass(isDark = false) {
            OnBackground(under) {
                AapsSolidCard(classicContainerColor = Color.Green, modifier = Modifier.fillMaxSize()) {}
            }
        }
        val onRed = middle()
        under = Color.Blue
        compose.waitForIdle()
        assertThat(middle()).isEqualTo(onRed)
    }

    @Test
    fun solidCardIsOpaqueInGlassDark() {
        var under by mutableStateOf(Color.Red)
        renderGlass(isDark = true) {
            OnBackground(under) {
                AapsSolidCard(classicContainerColor = Color.Green, modifier = Modifier.fillMaxSize()) {
                    Text(DOSE_TEXT)
                }
            }
        }
        val onRed = middle()
        under = Color.Blue
        compose.waitForIdle()
        assertThat(middle()).isEqualTo(onRed)
        compose.onNodeWithText(DOSE_TEXT).assertIsDisplayed()
    }

    @Test
    fun solidCardKeepsItsClassicFill() {
        compose.setContent {
            MaterialTheme {
                OnBackground(Color.Red) {
                    AapsSolidCard(classicContainerColor = Color.Green, modifier = Modifier.fillMaxSize()) {}
                }
            }
        }
        assertThat(middle()).isEqualTo(Color.Green)
    }

    @Test
    fun stateCardKeepsItsStateColorInGlass() {
        renderGlass(isDark = false) {
            OnBackground(Color.Red) {
                AapsStateCard(containerColor = Color.Green, neutral = false, modifier = Modifier.fillMaxSize()) {}
            }
        }
        assertThat(middle()).isEqualTo(Color.Green)
    }

    @Test
    fun neutralStateCardIsGlassInGlass() {
        var under by mutableStateOf(Color.Red)
        renderGlass(isDark = false) {
            OnBackground(under) {
                AapsStateCard(containerColor = Color.Green, neutral = true, modifier = Modifier.fillMaxSize()) {}
            }
        }
        val onRed = middle()
        assertThat(onRed).isNotEqualTo(Color.Green)
        under = Color.Blue
        compose.waitForIdle()
        // See-through glass: the background shows through.
        assertThat(middle()).isNotEqualTo(onRed)
    }

    @Test
    fun elevatedCardShowsItsContentInGlass() {
        renderGlass(isDark = true) {
            AapsElevatedCard { Text(DOSE_TEXT) }
        }
        compose.onNodeWithText(DOSE_TEXT).assertIsDisplayed()
    }

    private companion object {

        const val ROOT_TAG = "card_root"
        const val DOSE_TEXT = "2.40 U"
        val TEST_SIZE = 120.dp
        val CARD_MARGIN = 16.dp
    }
}
