package app.aaps.core.ui.compose.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CardDefaults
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
import app.aaps.core.ui.compose.AapsFilledCard
import app.aaps.core.ui.compose.aapsColorScheme
import app.aaps.core.ui.compose.preference.LocalPreferenceTheme
import app.aaps.core.ui.compose.preference.PreferenceGroupCard
import app.aaps.core.ui.compose.preference.preferenceTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The plain AIMI cards and settings groups (wave 2): [AapsFilledCard] keeps its old fill in Classic and is
 * see-through glass in Glass; [PreferenceGroupCard] draws nothing of its own in Classic.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class GlassFilledCardAndGroupTest {

    @get:Rule
    val compose = createComposeRule()

    private fun renderGlass(content: @Composable () -> Unit) = compose.setContent {
        MaterialTheme(colorScheme = aapsColorScheme(UiStyle.GLASS, isDark = true, overAmbient = true)) {
            CompositionLocalProvider(LocalAapsGlass provides AapsGlass.Dark) {
                content()
            }
        }
    }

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
    fun filledCardKeepsItsClassicFill() {
        compose.setContent {
            MaterialTheme {
                OnBackground(Color.Red) {
                    AapsFilledCard(
                        modifier = Modifier.fillMaxSize(),
                        classicColors = CardDefaults.cardColors(containerColor = Color.Green),
                    ) {}
                }
            }
        }
        assertThat(middle()).isEqualTo(Color.Green)
    }

    @Test
    fun filledCardIsSeeThroughGlassInGlass() {
        var under by mutableStateOf(Color.Red)
        renderGlass {
            OnBackground(under) {
                AapsFilledCard(
                    modifier = Modifier.fillMaxSize(),
                    classicColors = CardDefaults.cardColors(containerColor = Color.Green),
                ) { Text(CARD_TEXT) }
            }
        }
        val onRed = middle()
        assertThat(onRed).isNotEqualTo(Color.Green)
        under = Color.Blue
        compose.waitForIdle()
        assertThat(middle()).isNotEqualTo(onRed)
        compose.onNodeWithText(CARD_TEXT).assertIsDisplayed()
    }

    @Test
    fun groupDrawsNothingInClassic() {
        compose.setContent {
            MaterialTheme {
                OnBackground(Color.Red) {
                    CompositionLocalProvider(LocalPreferenceTheme provides preferenceTheme()) {
                        PreferenceGroupCard { Box(Modifier.fillMaxSize()) }
                    }
                }
            }
        }
        assertThat(middle()).isEqualTo(Color.Red)
    }

    @Test
    fun groupIsAGlassCardInGlass() {
        renderGlass {
            OnBackground(Color.Red) {
                CompositionLocalProvider(LocalPreferenceTheme provides preferenceTheme()) {
                    PreferenceGroupCard { Box(Modifier.height(TEST_SIZE)) { Text(CARD_TEXT) } }
                }
            }
        }
        assertThat(middle()).isNotEqualTo(Color.Red)
        compose.onNodeWithText(CARD_TEXT).assertIsDisplayed()
    }

    private companion object {

        const val ROOT_TAG = "card_root"
        const val CARD_TEXT = "AIMI"
        val TEST_SIZE = 120.dp
        val CARD_MARGIN = 16.dp
    }
}
