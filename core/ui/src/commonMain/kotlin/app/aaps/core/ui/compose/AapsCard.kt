package app.aaps.core.ui.compose

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardColors
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CardElevation
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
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

/**
 * A card for content that sets, shows or confirms a dose, carbs or a BG value: the input and result
 * cards of the bolus wizard and of the insulin, carbs, fill, temp basal and other action screens.
 *
 * In the Classic style it is the Material [Card] with [classicContainerColor], exactly as these screens
 * drew it before. In the Glass style ([AapsTheme.glass]) it gets the glass corners, edge and shadow, but
 * a fully opaque fill ([AapsGlassTokens.dialogFill], alpha 1), so nothing behind can show through a
 * dose. The content color is [AapsGlassTokens.text1].
 *
 * @param classicContainerColor the fill in the Classic style
 * @param modifier Modifier to be applied to the card
 * @param content The content of the card
 */
@Composable
fun AapsSolidCard(
    classicContainerColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val glass = AapsTheme.glass
    if (glass != null) {
        Card(
            modifier = modifier.aapsGlass(glass, AapsGlass.CardRadius, fill = glass.dialogFill),
            shape = RoundedCornerShape(AapsGlass.CardRadius),
            colors = CardDefaults.cardColors(containerColor = Color.Transparent, contentColor = glass.text1),
            elevation = glassCardElevation(),
            content = content
        )
    } else {
        Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = classicContainerColor), content = content)
    }
}

/**
 * The fill of an input row inside an [AapsSolidCard] (the rows of the dose and action screens).
 *
 * In the Classic style it is `surfaceContainer`, as the rows were drawn before. In the Glass style it is
 * transparent: the rows lie on the opaque fill of the card, so no second, lighter background makes a
 * seam between the rows or across the round corners of the card.
 */
@Composable
fun aapsSolidCardRowColor(): Color =
    if (AapsTheme.glass != null) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer

/**
 * A card whose fill shows a state, as the cards of the profile, insulin, temp target and quick wizard
 * carousels: active, selected, error, or [neutral] (none of these).
 *
 * In the Classic style it is the Material [Card] with these parameters, exactly as the carousels drew
 * it before. In the Glass style ([AapsTheme.glass]) every card gets the glass corners, edge and shadow:
 * a neutral card has the see-through glass fill and [AapsGlassTokens.text1] content, a card in a state
 * keeps its [containerColor] as an opaque fill, so the state is as easy to see as in Classic.
 *
 * @param containerColor the fill for the state of the card
 * @param neutral true when the card is in no special state
 * @param modifier Modifier to be applied to the card
 * @param contentColor content color of a card in a state (and of every card in Classic)
 * @param classicShape the corners in the Classic style
 * @param classicElevation the Material shadow in the Classic style
 * @param content The content of the card
 */
@Composable
fun AapsStateCard(
    containerColor: Color,
    neutral: Boolean,
    modifier: Modifier = Modifier,
    contentColor: Color = contentColorFor(containerColor),
    classicShape: Shape = CardDefaults.shape,
    classicElevation: CardElevation = CardDefaults.cardElevation(),
    content: @Composable ColumnScope.() -> Unit
) {
    val glass = AapsTheme.glass
    if (glass != null) {
        val fill = if (neutral) glass.cardFill else SolidColor(containerColor)
        Card(
            modifier = modifier.aapsGlass(glass, AapsGlass.CardRadius, fill = fill),
            shape = RoundedCornerShape(AapsGlass.CardRadius),
            colors = CardDefaults.cardColors(
                containerColor = Color.Transparent,
                contentColor = if (neutral) glass.text1 else contentColor
            ),
            elevation = glassCardElevation(),
            content = content
        )
    } else {
        Card(
            modifier = modifier,
            shape = classicShape,
            colors = CardDefaults.cardColors(containerColor = containerColor, contentColor = contentColor),
            elevation = classicElevation,
            content = content
        )
    }
}

/**
 * A plain card for screens that drew a Material [ElevatedCard] with its default colors (profile editor,
 * profile helper, scenes).
 *
 * In the Classic style it is that [ElevatedCard] with [classicElevation], exactly as before. Its color
 * is not the one of [AapsCard], so these screens could not simply move to [AapsCard] without a change
 * in Classic. In the Glass style ([AapsTheme.glass]) it is the same glass card as [AapsCard].
 *
 * @param modifier Modifier to be applied to the card
 * @param classicElevation the Material shadow in the Classic style
 * @param content The content of the card
 */
@Composable
fun AapsElevatedCard(
    modifier: Modifier = Modifier,
    classicElevation: CardElevation = CardDefaults.elevatedCardElevation(),
    content: @Composable ColumnScope.() -> Unit
) {
    val glass = AapsTheme.glass
    if (glass != null) {
        AapsCardGlass(glass, modifier, selected = false, onClick = null, content = content)
    } else {
        ElevatedCard(modifier = modifier, elevation = classicElevation, content = content)
    }
}

/**
 * A plain card for screens that drew a Material [Card] (the filled card), with its default colors or
 * with [classicColors]: info, history and analysis cards.
 *
 * In the Classic style it is that [Card], exactly as before. In the Glass style ([AapsTheme.glass]) it is
 * the same see-through glass card as [AapsCard], with [AapsGlassTokens.text1] as content color.
 *
 * Do not use it for a card that sets, shows or confirms a dose, carbs or a BG value (use [AapsSolidCard],
 * which stays opaque), nor for a warning or a card in a state (use [AapsStateCard], which keeps its color).
 *
 * @param modifier Modifier to be applied to the card
 * @param classicColors the colors in the Classic style
 * @param content The content of the card
 */
@Composable
fun AapsFilledCard(
    modifier: Modifier = Modifier,
    classicColors: CardColors = CardDefaults.cardColors(),
    content: @Composable ColumnScope.() -> Unit
) {
    val glass = AapsTheme.glass
    if (glass != null) {
        AapsCardGlass(glass, modifier, selected = false, onClick = null, content = content)
    } else {
        Card(modifier = modifier, colors = classicColors, content = content)
    }
}
