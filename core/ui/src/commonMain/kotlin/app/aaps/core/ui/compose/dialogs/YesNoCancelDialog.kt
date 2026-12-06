package app.aaps.core.ui.compose.dialogs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.DialogProperties
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.glass.AapsGlass
import app.aaps.core.ui.compose.glass.GlassButtonKind
import app.aaps.core.ui.compose.htmlToAnnotatedString
import app.aaps.core.ui.compose.stringResource

/**
 * A dialog with Yes, No, and Cancel buttons.
 *
 * @param title The dialog title
 * @param message The message to display (supports HTML)
 * @param onYes Called when Yes is clicked
 * @param onNo Called when No is clicked
 * @param onCancel Called when Cancel is clicked or dialog is dismissed
 *
 * @see YesNoCancelDialogPreview
 */
@Composable
fun YesNoCancelDialog(
    title: String,
    message: String,
    onYes: () -> Unit,
    onNo: () -> Unit,
    onCancel: () -> Unit
) {
    AapsAlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                text = title,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        },
        text = {
            Text(text = message.htmlToAnnotatedString())
        },
        confirmButton = {
            AapsDialogButton(text = stringResource(CoreUiStrings.yes), onClick = onYes, kind = GlassButtonKind.PRIMARY)
        },
        dismissButton = {
            // Glass buttons are filled tiles, so they need a gap; Classic text buttons stay as they were.
            Row(horizontalArrangement = if (AapsTheme.glass != null) Arrangement.spacedBy(AapsGlass.ButtonGap) else Arrangement.Start) {
                AapsDialogButton(text = stringResource(CoreUiStrings.cancel), onClick = onCancel)
                AapsDialogButton(text = stringResource(CoreUiStrings.no), onClick = onNo)
            }
        },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    )
}

/**
 * Overload accepting native [AnnotatedString] — bypasses HTML entirely.
 */
@Composable
fun YesNoCancelDialog(
    title: String,
    message: AnnotatedString,
    onYes: () -> Unit,
    onNo: () -> Unit,
    onCancel: () -> Unit
) {
    AapsAlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                text = title,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        },
        text = {
            Text(text = message)
        },
        confirmButton = {
            AapsDialogButton(text = stringResource(CoreUiStrings.yes), onClick = onYes, kind = GlassButtonKind.PRIMARY)
        },
        dismissButton = {
            // Glass buttons are filled tiles, so they need a gap; Classic text buttons stay as they were.
            Row(horizontalArrangement = if (AapsTheme.glass != null) Arrangement.spacedBy(AapsGlass.ButtonGap) else Arrangement.Start) {
                AapsDialogButton(text = stringResource(CoreUiStrings.cancel), onClick = onCancel)
                AapsDialogButton(text = stringResource(CoreUiStrings.no), onClick = onNo)
            }
        },
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
    )
}
