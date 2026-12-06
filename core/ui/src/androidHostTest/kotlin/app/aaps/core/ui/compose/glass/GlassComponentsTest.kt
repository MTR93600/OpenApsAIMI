package app.aaps.core.ui.compose.glass

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.UiStyle
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.AapsTopAppBar
import app.aaps.core.ui.compose.LocalConfig
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.SliderWithButtons
import app.aaps.core.ui.compose.aapsColorScheme
import app.aaps.core.ui.compose.preference.CollapsibleCardSectionContent
import app.aaps.core.ui.compose.preference.Preference
import app.aaps.core.ui.compose.preference.PreferenceCategory
import app.aaps.core.ui.compose.preference.ProvidePreferenceTheme
import app.aaps.core.ui.compose.preference.SwitchPreference
import app.aaps.core.ui.compose.preference.glassSwitchColors
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import app.aaps.core.interfaces.configuration.Config as AppConfig

/**
 * The shared components in the Glass style (wave 1): only the look changes. Clicks, toggles, selection,
 * the top bar buttons and the spoken slider value must work exactly as in Classic.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class GlassComponentsTest {

    @get:Rule
    val compose = createComposeRule()

    private val prefs: Preferences = mock()
    private val config: AppConfig = mock()

    private fun renderGlass(isDark: Boolean = false, content: @Composable () -> Unit) = compose.setContent {
        MaterialTheme(colorScheme = aapsColorScheme(UiStyle.GLASS, isDark, overAmbient = true)) {
            CompositionLocalProvider(
                LocalAapsGlass provides AapsGlass.tokens(isDark),
                LocalPreferences provides prefs,
                LocalConfig provides config
            ) {
                ProvidePreferenceTheme { content() }
            }
        }
    }

    @Test
    fun glassCardKeepsItsClickAndSelection() {
        var clicks = 0
        renderGlass {
            AapsCard(selected = true, onClick = { clicks++ }) { Text("Card body") }
        }
        compose.onNodeWithText("Card body").assertIsDisplayed()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).assertIsSelected()
        compose.onNodeWithText("Card body").performClick()
        assertThat(clicks).isEqualTo(1)
    }

    @Test
    fun glassTopBarKeepsTheBackButtonAndTheActions() {
        var back = 0
        var more = 0
        renderGlass(isDark = true) {
            AapsTopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = { back++ }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    IconButton(onClick = { more++ }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                }
            )
        }
        compose.onNodeWithText("Settings").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("More").performClick()
        assertThat(back).isEqualTo(1)
        assertThat(more).isEqualTo(1)
    }

    @Test
    fun glassTopBarWithoutButtonsShowsTheTitle() {
        renderGlass { AapsTopAppBar(title = { Text("Only a title") }) }
        compose.onNodeWithText("Only a title").assertIsDisplayed()
    }

    @Test
    fun glassSectionCardRowsStillToggle() {
        var expanded by mutableStateOf(true)
        renderGlass {
            var on by remember { mutableStateOf(false) }
            CollapsibleCardSectionContent(
                title = TextRef.Literal("Loop"),
                expanded = expanded,
                onToggle = { expanded = !expanded },
                icon = Icons.Filled.Settings
            ) {
                SwitchPreference(value = on, onValueChange = { on = it }, title = { Text("Closed loop") })
                Preference(title = { Text("Max IOB") }, icon = { Icon(Icons.Filled.Settings, contentDescription = null) }, onClick = {})
            }
        }
        compose.onNodeWithText("Closed loop").assertIsOff()
        compose.onNodeWithText("Closed loop").performClick()
        compose.onNodeWithText("Closed loop").assertIsOn()
        compose.onNodeWithText("Max IOB").assertIsDisplayed()
        compose.onNodeWithText("Loop").performClick()
        compose.waitForIdle()
        assertThat(expanded).isFalse()
    }

    @Test
    fun glassCategoryLabelShowsItsText() {
        renderGlass { PreferenceCategory(title = { Text("General") }) }
        compose.onNodeWithText("General").assertIsDisplayed()
    }

    @Test
    fun glassSliderKeepsItsSpokenValueAndProgressAction() {
        var value by mutableStateOf(2.0)
        renderGlass(isDark = true) {
            SliderWithButtons(
                value = value,
                onValueChange = { value = it },
                valueRange = 0.0..10.0,
                step = 1.0,
                formatAsInt = true,
                dialogLabel = "Max bolus"
            )
        }
        compose.onNodeWithContentDescription("Max bolus")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "2.0"))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        compose.waitForIdle()
        assertThat(value).isEqualTo(10.0)
    }

    @Test
    fun glassSwitchIsGreenWhenOnInBothVariants() {
        val seen = mutableListOf<SwitchColors>()
        compose.setContent {
            seen += glassSwitchColors(AapsGlass.Light)
            seen += glassSwitchColors(AapsGlass.Dark)
        }
        compose.waitForIdle()
        for ((colors, tokens) in seen.take(2).zip(listOf(AapsGlass.Light, AapsGlass.Dark))) {
            assertThat(colors.checkedTrackColor).isEqualTo(tokens.switchOn)
            assertThat(colors.checkedThumbColor).isEqualTo(AapsGlass.thumb)
            assertThat(colors.uncheckedTrackColor).isEqualTo(tokens.track)
            assertThat(colors.uncheckedThumbColor).isEqualTo(tokens.text2)
        }
    }

    @Test
    fun classicHasNoGlassTokens() {
        var seen: AapsGlassTokens? = AapsGlass.Light
        compose.setContent {
            MaterialTheme { seen = AapsTheme.glass }
        }
        compose.waitForIdle()
        assertThat(seen).isNull()
    }
}
