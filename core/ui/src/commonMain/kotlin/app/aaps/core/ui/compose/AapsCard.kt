package app.aaps.core.ui.compose

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CardElevation
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.glass.AapsGlass
import app.aaps.core.ui.compose.glass.AapsGlassTokens
import app.aaps.core.ui.compose.glass.aapsGlass

/**
 * AAPS card component that stands out from the background in light and dark mode.
 *
 * Uses [ElevatedCard], but its shadow is not enough: on a dark background it is dark on dark and
 * almost invisible, and with the default `surfaceContainerLow` two cards next to each other looked
 * like one surface. In dark mode Material separates a card by a lighter tone, so the container is
 * `surfaceContainerHigh`. In light mode it is a light grey, and the shadow still helps.
 *
 * In the Glass style ([AapsTheme.glass]) the same card is drawn as glass: [aapsGlass] with the
 * [AapsGlass.CardRadius] corners, no Material shadow (the glass draws its own) and the glass text
 * color. The card keeps its click, its ripple and its semantics. A selected card stays filled with
 * `secondaryContainer`, so the selection is as easy to see as in Classic.
 *
 * @param modifier Modifier to be applied to the card
 * @param selected Whether the card is in selected state (uses secondaryContainer color)
 * @param onClick Makes the whole card one button; null for a card that is not clickable
 * @param content The content of the card
 *
 * @see AapsCardPreview
 * @see AapsCardSelectedPreview
 */
@Composable
fun AapsCard(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    // Selected was only the container colour. Said only when on: "not selected" on every card
    // of every list, outside remove mode, would bury the content.
    val cardModifier = if (selected) modifier.semantics { this.selected = true } else modifier
    val glass = AapsTheme.glass
    if (glass != null) {
        AapsCardGlass(glass, cardModifier, selected, onClick, content)
        return
    }
    val colors = CardDefaults.elevatedCardColors(
        containerColor = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        }
    )
    if (onClick != null) ElevatedCard(onClick = onClick, modifier = cardModifier, colors = colors, content = content)
    else ElevatedCard(modifier = cardModifier, colors = colors, content = content)
}

/** The Glass look of [AapsCard]: same Material card, so click, ripple and semantics do not change. */
@Composable
private fun AapsCardGlass(
    tokens: AapsGlassTokens,
    modifier: Modifier,
    selected: Boolean,
    onClick: (() -> Unit)?,
    content: @Composable ColumnScope.() -> Unit
) {
    val containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    val contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else tokens.text1
    val colors = CardDefaults.elevatedCardColors(containerColor = containerColor, contentColor = contentColor)
    val elevation = glassCardElevation()
    val shape = RoundedCornerShape(AapsGlass.CardRadius)
    val glassModifier = modifier.aapsGlass(tokens, AapsGlass.CardRadius)
    if (onClick != null) {
        ElevatedCard(onClick = onClick, modifier = glassModifier, shape = shape, colors = colors, elevation = elevation, content = content)
    } else {
        ElevatedCard(modifier = glassModifier, shape = shape, colors = colors, elevation = elevation, content = content)
    }
}

/** No Material shadow in any state: a glass card draws its own soft shadow with [aapsGlass]. */
@Composable
internal fun glassCardElevation(): CardElevation = CardDefaults.elevatedCardElevation(
    defaultElevation = 0.dp,
    pressedElevation = 0.dp,
    focusedElevation = 0.dp,
    hoveredElevation = 0.dp,
    draggedElevation = 0.dp,
    disabledElevation = 0.dp,
)
