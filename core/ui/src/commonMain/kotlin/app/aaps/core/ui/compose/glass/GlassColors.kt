package app.aaps.core.ui.compose.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

/**
 * Shared color tokens for the Glass visual language, used by the Glass dashboard skin and by the
 * Glass-restyled screens, so every Glass screen looks the same on Android and iOS. The accent colors
 * are here. The neutral colors follow the style: [AapsGlass] in the Glass style, the old values of
 * these screens in the Classic style.
 */
object GlassColors {
    val skyBlue = Color(0xFF38BDF8)
    val skyBlueDark = Color(0xFF0284C7)
    val emerald = Color(0xFF10B981)
    val amber = Color(0xFFF59E0B)
    val red = Color(0xFFEF4444)
    val indigo = Color(0xFF6366F1)

    /** Highlight for a dashboard metric that needs attention (was the `dashboard_metric_attention` colour resource). */
    val metricAttention = Color(0xFFFFC107)

    // The neutral colors below follow the style. In the Glass style ([AapsTheme.glass] is set) they
    // are the Glass style tokens ([AapsGlass]), so the Glass home, the Glass screens and the rest of
    // the app use one palette. In the Classic style they are the values these screens always had, so
    // Classic looks exactly as before. The names stay for the screens that already use them.

    @Composable
    @ReadOnlyComposable
    fun textBright(isDark: Boolean): Color = styleTokens(isDark)?.text1 ?: if (isDark) Color(0xFFF8FAFC) else Color(0xFF0F172A)

    @Composable
    @ReadOnlyComposable
    fun textMuted(isDark: Boolean): Color = styleTokens(isDark)?.text2 ?: if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)

    @Composable
    @ReadOnlyComposable
    fun cardBgStart(isDark: Boolean): Color = styleTokens(isDark)?.cardFillStart ?: if (isDark) Color(0x24FFFFFF) else Color(0xF5FFFFFF)

    @Composable
    @ReadOnlyComposable
    fun cardBgEnd(isDark: Boolean): Color = styleTokens(isDark)?.cardFillEnd ?: if (isDark) Color(0x0EFFFFFF) else Color(0xE0EEF2FA)

    @Composable
    @ReadOnlyComposable
    fun borderCard(isDark: Boolean): Color = styleTokens(isDark)?.edge ?: if (isDark) Color(0x26FFFFFF) else Color(0xB8CBD5E1)

    @Composable
    @ReadOnlyComposable
    fun screenBgTop(isDark: Boolean): Color = styleTokens(isDark)?.ambientTop ?: if (isDark) Color(0xFF070E1B) else Color(0xFFF1F5F9)

    @Composable
    @ReadOnlyComposable
    fun screenBgBottom(isDark: Boolean): Color = styleTokens(isDark)?.ambientBottom ?: if (isDark) Color(0xFF0B1424) else Color(0xFFE8EEF8)

    /**
     * The floating navigation bar. Nearly opaque on purpose: there is no backdrop blur in this app,
     * so a see-through bar would show the glucose chart through its labels.
     */
    @Composable
    @ReadOnlyComposable
    fun navBarBgStart(isDark: Boolean): Color = styleTokens(isDark)?.navBar ?: if (isDark) Color(0xF0182234) else Color(0xF5FFFFFF)

    @Composable
    @ReadOnlyComposable
    fun navBarBgEnd(isDark: Boolean): Color = styleTokens(isDark)?.navBar ?: if (isDark) Color(0xF00E1828) else Color(0xF0EEF2FA)

    /** A bottom sheet opened over a Glass home. Opaque: a sheet carries its own content. */
    @Composable
    @ReadOnlyComposable
    fun sheetBg(isDark: Boolean): Color = styleTokens(isDark)?.sheet ?: if (isDark) Color(0xFF0E1828) else Color(0xFFF1F5F9)

    /** The Glass style tokens for [isDark] when the Glass style is on, null in the Classic style. */
    @Composable
    @ReadOnlyComposable
    private fun styleTokens(isDark: Boolean): AapsGlassTokens? = if (LocalAapsGlass.current != null) AapsGlass.tokens(isDark) else null
}
