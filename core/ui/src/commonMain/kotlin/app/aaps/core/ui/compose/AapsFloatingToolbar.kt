package app.aaps.core.ui.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.glass.AapsGlass
import app.aaps.core.ui.compose.glass.aapsGlass

/** Same as the default elevation of [AapsFab], so the toolbar and the FAB beside it cast the same shadow. */
private val toolbarElevation = 6.dp

/**
 * The bottom row of a screen with a [AapsFloatingToolbar]: the toolbar, and the screen's FAB beside it.
 *
 * M3 pairs a floating toolbar with one FAB. The FAB is the main action of the screen, every other
 * action goes into the toolbar, also a secondary one like Cancel.
 *
 * Put it in a Box over the content with `Modifier.align(Alignment.BottomCenter)`, and end the content
 * with [AapsSpacing.fabClearance] of space, so the row never covers the last field.
 *
 * @param modifier Modifier to be applied to the row
 * @param content The toolbar first, then the FAB
 */
@Composable
fun AapsFloatingToolbarRow(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = modifier.padding(AapsSpacing.extraLarge),
        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.large),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/**
 * M3 floating toolbar: a pill of icon buttons that floats over the content.
 *
 * @param modifier Modifier to be applied to the toolbar
 * @param content The buttons, usually `IconButton`s
 */
@Composable
fun AapsFloatingToolbar(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    // In the Glass style a glass pill, filled like the floating navigation bar: nearly opaque, because
    // the toolbar floats over a list and the list must not show through its buttons.
    val glass = AapsTheme.glass
    Surface(
        shape = RoundedCornerShape(percent = 50),
        color = if (glass != null) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = glass?.text1 ?: contentColorFor(MaterialTheme.colorScheme.surfaceContainerHigh),
        shadowElevation = if (glass != null) 0.dp else toolbarElevation,
        tonalElevation = if (glass != null) 0.dp else toolbarElevation,
        modifier = if (glass != null) modifier.aapsGlass(glass, AapsGlass.PillRadius, fill = SolidColor(glass.navBar)) else modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = AapsSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

/**
 * Delete button for a [AapsFloatingToolbar]: red while it can be used, grey while it cannot.
 *
 * @param onClick Called when the button is clicked. It should ask before it deletes anything.
 * @param enabled Whether the selected item can be deleted
 * @param contentDescription What is deleted, for screen readers
 */
@Composable
fun AapsFloatingToolbarDeleteButton(
    onClick: () -> Unit,
    enabled: Boolean,
    contentDescription: String
) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            imageVector = Icons.Filled.Delete,
            contentDescription = contentDescription,
            // A tint replaces the button's own disabled colour, so the grey has to be set here as well
            tint = if (enabled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        )
    }
}
