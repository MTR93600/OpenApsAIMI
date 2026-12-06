package app.aaps.core.ui.compose.dialogs

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.glass.AapsGlass
import app.aaps.core.ui.compose.glass.GlassButton
import app.aaps.core.ui.compose.glass.GlassButtonKind
import app.aaps.core.ui.compose.glass.aapsGlass

/**
 * The Material [AlertDialog] of the shared dialogs, with the look of the current style.
 *
 * Classic: exactly the Material dialog the app always had (the same call with the same defaults).
 *
 * Glass: an opaque glass sheet with [AapsGlass.DialogRadius] corners. The fill is
 * [app.aaps.core.ui.compose.glass.AapsGlassTokens.dialogFill], which is fully opaque, so a dose to
 * confirm is always easy to read. The message uses the main text color, not the secondary one, for
 * the same reason. No shadow: a dialog window can be as small as the dialog, and it would cut it.
 */
@Composable
internal fun AapsAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties()
) {
    val glass = AapsTheme.glass
    if (glass == null) {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            confirmButton = confirmButton,
            dismissButton = dismissButton,
            icon = icon,
            title = title,
            text = text,
            properties = properties
        )
    } else {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            confirmButton = confirmButton,
            modifier = Modifier.aapsGlass(glass, AapsGlass.DialogRadius, fill = glass.dialogFill, shadow = false),
            dismissButton = dismissButton,
            icon = icon,
            title = title,
            text = text,
            shape = RoundedCornerShape(AapsGlass.DialogRadius),
            containerColor = Color.Transparent,
            titleContentColor = glass.text1,
            textContentColor = glass.text1,
            tonalElevation = 0.dp,
            properties = properties
        )
    }
}

/**
 * A button of a shared dialog. Classic: the Material [TextButton] the dialogs always had. Glass: a
 * [GlassButton] of [kind] (the main action is violet, the others are glass tiles).
 */
@Composable
internal fun AapsDialogButton(
    text: String,
    onClick: () -> Unit,
    kind: GlassButtonKind = GlassButtonKind.SECONDARY
) {
    val glass = AapsTheme.glass
    if (glass == null) {
        TextButton(onClick = onClick) {
            Text(text)
        }
    } else {
        GlassButton(onClick = onClick, tokens = glass, kind = kind) {
            Text(text)
        }
    }
}
