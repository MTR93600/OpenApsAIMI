package app.aaps.core.ui.compose.glass

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.R
import app.aaps.core.ui.UiStyle
import app.aaps.core.ui.compose.AapsFab
import app.aaps.core.ui.compose.ActionButtons
import app.aaps.core.ui.compose.ScreenAction
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.aapsColorScheme
import app.aaps.core.ui.compose.dialogs.ErrorDialog
import app.aaps.core.ui.compose.dialogs.OkCancelDialog
import app.aaps.core.ui.compose.dialogs.ThreeButtonDialog
import app.aaps.core.ui.compose.dialogs.YesNoCancelDialog
import app.aaps.core.ui.compose.pump.PumpOverviewScreen
import app.aaps.core.ui.compose.pump.PumpOverviewUiState
import app.aaps.core.ui.compose.pump.StatusBanner
import app.aaps.core.ui.compose.pump.StepProgressIndicator
import app.aaps.core.ui.compose.pump.WizardButton
import app.aaps.core.ui.compose.pump.WizardStepLayout
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The dialogs, buttons, floating button and pump screens in the Glass style (wave 1, components B):
 * only the look changes. Every button must still answer with the same callback, a disabled button must
 * stay disabled, and the spoken texts must stay the same as in Classic.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class GlassDialogsAndButtonsTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
    }

    private fun label(id: Int): String = context.getString(id)

    private fun renderGlass(isDark: Boolean = false, content: @Composable () -> Unit) = compose.setContent {
        MaterialTheme(colorScheme = aapsColorScheme(UiStyle.GLASS, isDark, overAmbient = true)) {
            CompositionLocalProvider(LocalAapsGlass provides AapsGlass.tokens(isDark)) {
                content()
            }
        }
    }

    @Test
    fun okCancelDialogKeepsBothAnswers() {
        var confirms = 0
        var dismisses = 0
        renderGlass {
            OkCancelDialog(title = "Bolus", message = "2.5 U", onConfirm = { confirms++ }, onDismiss = { dismisses++ })
        }
        compose.onNodeWithText("2.5 U").assertIsDisplayed()
        compose.onNodeWithText(label(R.string.ok)).performClick()
        compose.onNodeWithText(label(R.string.cancel)).performClick()
        assertThat(confirms).isEqualTo(1)
        assertThat(dismisses).isEqualTo(1)
    }

    @Test
    fun yesNoCancelDialogKeepsAllThreeAnswers() {
        val answers = mutableListOf<String>()
        renderGlass(isDark = true) {
            YesNoCancelDialog(
                title = "Question",
                message = "Keep it?",
                onYes = { answers += "yes" },
                onNo = { answers += "no" },
                onCancel = { answers += "cancel" }
            )
        }
        compose.onNodeWithText(label(R.string.yes)).performClick()
        compose.onNodeWithText(label(R.string.no)).performClick()
        compose.onNodeWithText(label(R.string.cancel)).performClick()
        assertThat(answers).containsExactly("yes", "no", "cancel").inOrder()
    }

    @Test
    fun threeButtonDialogKeepsItsThreeActions() {
        val answers = mutableListOf<String>()
        renderGlass {
            ThreeButtonDialog(
                message = "End the activity?",
                primaryLabel = "Skip to cooldown",
                onPrimary = { answers += "primary" },
                secondaryLabel = "End",
                onSecondary = { answers += "secondary" },
                onDismiss = { answers += "cancel" }
            )
        }
        compose.onNodeWithText("Skip to cooldown").performClick()
        compose.onNodeWithText("End").performClick()
        compose.onNodeWithText(label(R.string.cancel)).performClick()
        assertThat(answers).containsExactly("primary", "secondary", "cancel").inOrder()
    }

    @Test
    fun errorDialogKeepsThePositiveAndTheDismissButton() {
        var positive = 0
        var dismiss = 0
        renderGlass(isDark = true) {
            ErrorDialog(title = "Error", message = "Pump not reachable", positiveButton = "Retry", onPositive = { positive++ }, onDismiss = { dismiss++ })
        }
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText(label(R.string.dismiss)).performClick()
        assertThat(positive).isEqualTo(1)
        assertThat(dismiss).isEqualTo(1)
    }

    @Test
    fun glassButtonTileIsAsHighAsTheTouchTarget() {
        renderGlass {
            GlassButton(onClick = {}, tokens = AapsGlass.Light, kind = GlassButtonKind.PRIMARY) { Text("Next") }
        }
        compose.onNodeWithText("Next").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun actionButtonsKeepClicksAndTheDisabledState() {
        val clicks = mutableListOf<String>()
        renderGlass {
            ActionButtons(
                listOf(
                    ScreenAction(label = "Refresh", onClick = { clicks += "refresh" }),
                    ScreenAction(label = "Deactivate pod", destructive = true, onClick = { clicks += "deactivate" }),
                    ScreenAction(label = "Play test beep", enabled = false, onClick = { clicks += "beep" }),
                    ScreenAction(label = "Hidden", visible = false, onClick = { clicks += "hidden" })
                )
            )
        }
        compose.onNodeWithText("Refresh").performClick()
        compose.onNodeWithText("Deactivate pod").performClick()
        compose.onNodeWithText("Play test beep").assertIsNotEnabled()
        compose.onNodeWithText("Hidden").assertDoesNotExist()
        assertThat(clicks).containsExactly("refresh", "deactivate").inOrder()
    }

    @Test
    fun wizardButtonsKeepTheirClickAndTheBusyName() {
        var back = 0
        renderGlass(isDark = true) {
            WizardStepLayout(
                primaryButton = WizardButton(text = "Next", onClick = {}, loading = true),
                secondaryButton = WizardButton(text = "Cancel", onClick = { back++ })
            ) { Text("Fill the pod") }
        }
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithContentDescription("Next")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.please_wait)))
            .assertIsNotEnabled()
        assertThat(back).isEqualTo(1)
    }

    @Test
    fun glassStepBarSaysTheSameAsTheDots() {
        renderGlass { StepProgressIndicator(totalSteps = 7, currentStep = 2) }
        compose.onNodeWithContentDescription("Step 3 of 7").assertIsDisplayed()
    }

    @Test
    fun pumpStatusCardKeepsItsSpokenLevelAndTheActions() {
        var refreshes = 0
        renderGlass {
            PumpOverviewScreen(
                state = PumpOverviewUiState(
                    statusBanner = StatusBanner(text = "Pod faulted", level = StatusLevel.CRITICAL),
                    primaryActions = listOf(ScreenAction(label = "Refresh", onClick = { refreshes++ }))
                )
            )
        }
        compose.onNodeWithText("Pod faulted")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, label(R.string.critical)))
        compose.onNodeWithText("Refresh").performClick()
        assertThat(refreshes).isEqualTo(1)
    }

    @Test
    fun glassFabKeepsItsClick() {
        var clicks = 0
        renderGlass {
            AapsFab(onClick = { clicks++ }) { Icon(Icons.Filled.Add, contentDescription = "Add") }
        }
        compose.onNodeWithContentDescription("Add").performClick()
        assertThat(clicks).isEqualTo(1)
    }
}
