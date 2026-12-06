package app.aaps.ui.compose.main

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.UiStyle
import app.aaps.core.ui.compose.aapsColorScheme
import app.aaps.core.ui.compose.glass.AapsGlass
import app.aaps.core.ui.compose.glass.LocalAapsGlass
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class AppLockGateTest {

    @get:Rule
    val compose = createComposeRule()

    private var refused = 0

    private fun setGate(state: AppLockState) {
        compose.setContent {
            MaterialTheme {
                AppLockGate(state = state, refusedMessage = REFUSED_TEXT, onRefused = { refused++ }) {
                    Text(CONTENT_TEXT)
                }
            }
        }
    }

    @Test
    fun openShowsTheContent() {
        setGate(AppLockState.OPEN)
        compose.onNodeWithText(CONTENT_TEXT).assertIsDisplayed()
    }

    /** No semantics node also means a screen reader cannot read the content behind the prompt. */
    @Test
    fun checkingHidesTheContent() {
        setGate(AppLockState.CHECKING)
        compose.onNodeWithText(CONTENT_TEXT).assertDoesNotExist()
        compose.onNodeWithText(REFUSED_TEXT).assertDoesNotExist()
    }

    @Test
    fun refusedHidesTheContentAndSaysSo() {
        setGate(AppLockState.REFUSED)
        compose.onNodeWithText(CONTENT_TEXT).assertDoesNotExist()
        compose.onNodeWithText(REFUSED_TEXT).assertIsDisplayed()
    }

    @Test
    fun refusedAnswersWhenTheDialogIsConfirmed() {
        setGate(AppLockState.REFUSED)
        assertThat(refused).isEqualTo(0)

        compose.onNodeWithText("OK", ignoreCase = true).performClick()

        assertThat(refused).isEqualTo(1)
    }

    /**
     * In the Glass style Material `surface` is a little see-through. The cover must still hide BG fully:
     * the screen under it looks the same whatever the content draws.
     */
    @Test
    fun glassCoverIsOpaque() {
        var contentColor by mutableStateOf(Color.Red)
        compose.setContent {
            CompositionLocalProvider(LocalAapsGlass provides AapsGlass.Dark) {
                MaterialTheme(colorScheme = aapsColorScheme(UiStyle.GLASS, isDark = true, overAmbient = true)) {
                    Box(Modifier.size(COVER_TEST_SIZE).testTag(ROOT_TAG)) {
                        AppLockGate(state = AppLockState.CHECKING, refusedMessage = REFUSED_TEXT, onRefused = {}) {
                            Box(Modifier.fillMaxSize().background(contentColor))
                        }
                    }
                }
            }
        }
        val underRed = compose.onNodeWithTag(ROOT_TAG).captureToImage().toPixelMap()
        val redPixels = samplePixels(underRed)
        contentColor = Color.Green
        compose.waitForIdle()
        val underGreen = compose.onNodeWithTag(ROOT_TAG).captureToImage().toPixelMap()
        assertThat(samplePixels(underGreen)).isEqualTo(redPixels)
    }

    private fun samplePixels(map: PixelMap): List<Color> =
        listOf(0.1f, 0.5f, 0.9f).flatMap { x -> listOf(0.1f, 0.5f, 0.9f).map { y -> map[(map.width * x).toInt(), (map.height * y).toInt()] } }

    private companion object {

        const val ROOT_TAG = "lock_root"
        val COVER_TEST_SIZE = 120.dp

        const val CONTENT_TEXT = "BG 7.1"
        const val REFUSED_TEXT = "Authorization failed"
    }
}
