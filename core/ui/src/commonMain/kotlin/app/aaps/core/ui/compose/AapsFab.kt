package app.aaps.core.ui.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.glass.AapsGlass

/**
 * AAPS FAB component with proper elevation visibility in dark mode.
 *
 * In the Glass style it is a rounded square with the AIMI violet gradient, as in the mockup.
 *
 * Uses explicit shadow elevation that is visible in both light and dark themes.
 *
 * @param onClick Called when the FAB is clicked
 * @param modifier Modifier to be applied to the FAB
 * @param content The content of the FAB (typically an Icon)
 *
 * @see AapsFabPreview
 */
@Composable
fun AapsFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    if (AapsTheme.glass != null) {
        FloatingActionButton(
            onClick = onClick,
            modifier = modifier.glassFabFill(),
            shape = RoundedCornerShape(AapsGlass.FabRadius),
            containerColor = Color.Transparent,
            contentColor = AapsGlass.onAccent,
            elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 0.dp, pressedElevation = 0.dp, focusedElevation = 0.dp, hoveredElevation = 0.dp),
            content = content
        )
        return
    }
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        elevation = FloatingActionButtonDefaults.elevation(
            defaultElevation = 6.dp,
            pressedElevation = 12.dp,
            focusedElevation = 8.dp,
            hoveredElevation = 8.dp
        ),
        content = content
    )
}

/**
 * AAPS small FAB component with proper elevation visibility in dark mode.
 *
 * Uses explicit shadow elevation that is visible in both light and dark themes.
 *
 * @param onClick Called when the FAB is clicked
 * @param modifier Modifier to be applied to the FAB
 * @param content The content of the FAB (typically an Icon)
 *
 * @see AapsSmallFabPreview
 */
@Composable
fun AapsSmallFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    if (AapsTheme.glass != null) {
        SmallFloatingActionButton(
            onClick = onClick,
            modifier = modifier.glassFabFill(),
            shape = RoundedCornerShape(AapsGlass.FabRadius),
            containerColor = Color.Transparent,
            contentColor = AapsGlass.onAccent,
            elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 0.dp, pressedElevation = 0.dp, focusedElevation = 0.dp, hoveredElevation = 0.dp),
            content = content
        )
        return
    }
    SmallFloatingActionButton(
        onClick = onClick,
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        elevation = FloatingActionButtonDefaults.elevation(
            defaultElevation = 6.dp,
            pressedElevation = 12.dp,
            focusedElevation = 8.dp,
            hoveredElevation = 8.dp
        ),
        content = content
    )
}

/**
 * The Glass fill of a floating button: a soft violet shadow and the violet gradient. The shadow is drawn
 * by this layer, which is opaque, so no shadow shows through the button. The button itself is then
 * transparent and keeps its own click, ripple and shape.
 */
private fun Modifier.glassFabFill(): Modifier {
    val shape = RoundedCornerShape(AapsGlass.FabRadius)
    return this
        .shadow(elevation = AapsGlass.ShadowDrop, shape = shape, ambientColor = AapsGlass.accentEnd, spotColor = AapsGlass.accentEnd)
        .background(Brush.linearGradient(listOf(AapsGlass.accentStart, AapsGlass.accentEnd)), shape)
}
