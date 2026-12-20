package app.aaps.core.ui.compose

import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.AapsSpacing.extraLarge
import app.aaps.core.ui.compose.AapsSpacing.extraSmall
import app.aaps.core.ui.compose.AapsSpacing.large
import app.aaps.core.ui.compose.AapsSpacing.medium
import app.aaps.core.ui.compose.AapsSpacing.small
import app.aaps.core.ui.compose.AapsSpacing.xxLarge

/**
 * Centralized spacing and dimension constants for AAPS Compose UI.
 *
 * **Generic spacing scale** — use for padding, margins, arrangement spacing:
 * - [extraSmall] (2.dp), [small] (4.dp), [medium] (8.dp),
 *   [large] (12.dp), [extraLarge] (16.dp), [xxLarge] (24.dp)
 *
 * **Domain-specific dimensions** — named constants for specific UI elements.
 *
 * This is a plain object (no CompositionLocal) because spacing values are
 * static and theme-independent.
 *
 * **Usage:**
 * ```kotlin
 * Modifier.padding(AapsSpacing.medium)  // 8.dp
 * Modifier.size(AapsSpacing.bgCircleSize)  // 126.dp
 * ```
 */
object AapsSpacing {

    // Generic spacing scale
    val extraSmall = 2.dp
    val small = 4.dp
    val medium = 8.dp
    val large = 12.dp
    val extraLarge = 16.dp
    val xxLarge = 24.dp

    // BG circle dimensions
    val bgCircleSize = 126.dp
    val bgRingStrokeWidth = 8.dp

    // Trend arrow drawn next to a BG value
    val trendArrowSize = 20.dp

    // Spinner shown inside a Button while its action runs. Small enough not to grow the button,
    // and a thin stroke, because the default 4 dp reads as a blob at this size.
    val buttonSpinnerSize = 18.dp
    val buttonSpinnerStrokeWidth = 2.dp

    // Space below the last item of a list on a screen with a FloatingActionButton (56 dp button, 16 dp margin,
    // 16 dp gap), so the button never covers that item when the list is scrolled to the end
    val fabClearance = 88.dp

    // Ring drawn inside the small FAB that shows pump communication. Smaller than the 40 dp button,
    // so it sits between the button edge and the 24 dp icon without touching either
    val pumpFabRingSize = 36.dp
    val pumpFabRingStrokeWidth = 2.dp

    // Chip dimensions
    val chipCornerRadius = 8.dp
    val chipHeight = 35.dp
    val chipIconSize = 24.dp
    val chipProgressHeight = 3.dp

    // A small icon beside a label, as beside the IOB and COB names over their big numbers
    val smallIconSize = 16.dp

    /** Widest column a form or status screen should occupy on a tablet. */
    val readableContentMaxWidth = 560.dp

    /** Shortest height of a tappable list row (sensor scan result, etc.). */
    val listRowMinHeight = 56.dp

    /** Below this width a screen keeps one column instead of splitting into two panes. */
    val paneMinWidth = 360.dp

    /** Smallest usable CGM warm-up ring. */
    val warmupRingMin = 120.dp

    /** Largest CGM warm-up ring, so it does not swallow a tablet pane. */
    val warmupRingMax = 240.dp

    /** Tall enough to read a trend, short enough to leave the card it sits in scannable. */
    val chartHeight = 140.dp

    /** The trace itself. */
    val chartLineStroke = 2.dp

    /** A guide line behind the trace. Thin on purpose, so it never competes with the trace. */
    val chartGuideStroke = 1.dp
}
