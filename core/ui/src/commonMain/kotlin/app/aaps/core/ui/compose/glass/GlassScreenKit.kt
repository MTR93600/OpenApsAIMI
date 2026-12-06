package app.aaps.core.ui.compose.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalInspectionMode
import app.aaps.core.ui.compose.isAapsDarkMode

/**
 * "Is this screen in dark mode" for every Glass-styled screen: [isAapsDarkMode], the same rule as
 * [app.aaps.core.ui.compose.AapsTheme], so a Glass screen is dark exactly when the rest of the app is
 * dark. In a preview, where there are no preferences, it follows the system.
 */
@Composable
fun isGlassDarkMode(): Boolean =
    if (LocalInspectionMode.current) isSystemInDarkTheme() else isAapsDarkMode()

/**
 * The background every Glass screen uses, wrapping the screen's scrollable content.
 *
 * In the Glass style the app root already draws the colored background under every screen, so this
 * draws nothing and lets it show. Elsewhere (Classic style, or a screen shown outside the app root) it
 * draws the plain vertical gradient of the Glass background.
 */
@Composable
fun GlassScreenBackground(
    isDark: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val background = if (LocalGlassAmbientDrawn.current) {
        Modifier
    } else {
        Modifier.background(
            Brush.verticalGradient(
                listOf(GlassColors.screenBgTop(isDark), GlassColors.screenBgBottom(isDark), GlassColors.screenBgTop(isDark))
            )
        )
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .then(background)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
        ) {
            CompositionLocalProvider(LocalContentColor provides GlassColors.textBright(isDark)) {
                content()
            }
        }
    }
}
