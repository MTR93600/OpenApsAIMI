package app.aaps.core.ui.compose.glass

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight

/** What a [GlassButton] does. It sets the fill. */
enum class GlassButtonKind {

    /** The main action of a screen or a dialog: violet gradient, white text. */
    PRIMARY,

    /** Any other action: a glass tile with the main text color. */
    SECONDARY,

    /** An action that stops or removes something, for example "Deactivate pod": red gradient, white text. */
    DESTRUCTIVE
}

/**
 * A button of the Glass style: a rounded tile of [AapsGlass.ButtonRadius] with bold text.
 *
 * It is a Material [Button], so the click, the ripple, the focus, the disabled state and the "button"
 * role for a screen reader are the same as for any Material button, and [modifier] (weight, semantics)
 * lands on the button itself. Only the fill is drawn differently. The tile is at least
 * [AapsGlass.ButtonMinHeight] high, the size of the touch target, so the drawn tile and the ripple are
 * the same shape. Buttons above each other therefore need a gap from their parent.
 */
@Composable
fun GlassButton(
    onClick: () -> Unit,
    tokens: AapsGlassTokens,
    modifier: Modifier = Modifier,
    kind: GlassButtonKind = GlassButtonKind.SECONDARY,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit
) {
    val contentColor = if (kind == GlassButtonKind.SECONDARY) tokens.text1 else AapsGlass.onAccent
    Button(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = AapsGlass.ButtonMinHeight)
            .alpha(if (enabled) 1f else AapsGlass.DISABLED_ALPHA)
            .glassButtonFill(tokens, kind),
        enabled = enabled,
        shape = RoundedCornerShape(AapsGlass.ButtonRadius),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = contentColor,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = contentColor
        ),
        elevation = null,
        contentPadding = contentPadding
    ) {
        val row = this
        CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontWeight = FontWeight.Bold)) {
            row.content()
        }
    }
}

/** The fill of a [GlassButton] for its [kind]. */
private fun Modifier.glassButtonFill(tokens: AapsGlassTokens, kind: GlassButtonKind): Modifier = drawBehind {
    val radius = AapsGlass.ButtonRadius.toPx()
    when (kind) {
        GlassButtonKind.SECONDARY   ->
            drawAapsGlass(tokens, Offset.Zero, size, radius, tokens.tileFill, tokens.edge, shadow = false)

        GlassButtonKind.PRIMARY     ->
            drawAapsGlass(
                tokens, Offset.Zero, size, radius,
                Brush.linearGradient(listOf(AapsGlass.buttonAccentStart, AapsGlass.accentEnd)), AapsGlass.accentEdge, shadow = false
            )

        GlassButtonKind.DESTRUCTIVE ->
            drawAapsGlass(
                tokens, Offset.Zero, size, radius,
                Brush.linearGradient(listOf(AapsGlass.warningStart, AapsGlass.warningEnd)), AapsGlass.accentEdge, shadow = false
            )
    }
}
