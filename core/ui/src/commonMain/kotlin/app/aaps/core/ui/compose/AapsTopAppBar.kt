package app.aaps.core.ui.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import app.aaps.core.ui.compose.glass.AapsGlassTokens
import app.aaps.core.ui.compose.glass.aapsGlassButtonSlot

/**
 * AAPS TopAppBar component with proper elevation visibility in dark mode.
 *
 * **Always use this instead of Material 3's bare [TopAppBar].** Direct uses of
 * `TopAppBar` mix differing default colors and break the consistent status-bar
 * appearance once edge-to-edge is enabled (the bar's container color extends
 * behind the status bar).
 *
 * Uses [MaterialTheme.colorScheme.surface] for the resting state and
 * [MaterialTheme.colorScheme.surfaceContainer] for the scrolled state — a
 * "seamless" look where the bar blends into the screen background, with a
 * subtle one-step elevation when content scrolls underneath.
 *
 * ## Usage convention
 *
 * - **`title`** — pass a plain `Text(...)` only. Do not embed icons in the
 *   title (no `Row { Icon; Text }` patterns). Material 3 reserves icons for
 *   the `navigationIcon` and `actions` slots.
 * - **`navigationIcon`** — choose by screen role:
 *     - **`Icons.Filled.Close` (✕)** for *modal tasks* the user either commits
 *       or abandons (any screen with a Save / OK / Confirm / Activate button —
 *       dialogs, editors, wizards, pickers). Backing out = cancel.
 *     - **`Icons.AutoMirrored.Filled.ArrowBack` (←)** for *pure navigation*
 *       (browse / list / settings / management screens with no commit button).
 *       Backing out = go to previous screen.
 *     - **`Icons.Filled.Menu` (≡)** only at top level (drawer entry).
 * - **`actions`** — keep to 2–3 icons max, right-aligned.
 *
 * ## Glass style
 *
 * When [AapsTheme.glass] is set, the bar is see-through at rest, so the colored background shows,
 * and nearly opaque ([AapsGlassTokens.navBar]) once content scrolls under it, so the title stays
 * readable. The back button and the actions sit on small glass circles (one pill for several
 * actions), and the title is bold. The buttons themselves, their touch targets and their content
 * descriptions do not change.
 *
 * @param title The title to be displayed in the center of the TopAppBar
 * @param modifier Modifier to be applied to the TopAppBar
 * @param navigationIcon The navigation icon displayed at the start of the TopAppBar
 * @param actions The actions displayed at the end of the TopAppBar
 *
 * @see AapsTopAppBarPreview
 * @see AapsTopAppBarWithNavAndActionsPreview
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AapsTopAppBar(
    title: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {}
) {
    val glass = AapsTheme.glass
    if (glass != null) {
        TopAppBar(
            title = { GlassTopBarTitle(title) },
            modifier = modifier,
            navigationIcon = { Box(Modifier.aapsGlassButtonSlot(glass)) { navigationIcon() } },
            actions = { GlassTopBarActions(glass, actions) },
            colors = glassTopAppBarColors(glass)
        )
        return
    }
    TopAppBar(
        title = title,
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    )
}

/**
 * AAPS TopAppBar component with scroll behavior support.
 *
 * **Always use this instead of Material 3's bare [TopAppBar]** — see the
 * single-arg overload above for the rationale.
 *
 * Uses [MaterialTheme.colorScheme.surface] for the resting state and
 * [MaterialTheme.colorScheme.surfaceContainer] for the scrolled state — a
 * "seamless" look where the bar blends into the screen background, with a
 * subtle one-step elevation when content scrolls underneath.
 *
 * @param title The title to be displayed in the center of the TopAppBar
 * @param scrollBehavior Scroll behavior for collapsing/expanding behavior
 * @param modifier Modifier to be applied to the TopAppBar
 * @param navigationIcon The navigation icon displayed at the start of the TopAppBar
 * @param actions The actions displayed at the end of the TopAppBar
 */
@ExperimentalMaterial3Api
@Composable
fun AapsTopAppBar(
    title: @Composable () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {}
) {
    val glass = AapsTheme.glass
    if (glass != null) {
        TopAppBar(
            title = { GlassTopBarTitle(title) },
            modifier = modifier,
            navigationIcon = { Box(Modifier.aapsGlassButtonSlot(glass)) { navigationIcon() } },
            actions = { GlassTopBarActions(glass, actions) },
            scrollBehavior = scrollBehavior,
            colors = glassTopAppBarColors(glass)
        )
        return
    }
    TopAppBar(
        title = title,
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        scrollBehavior = scrollBehavior,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
        )
    )
}

/** The bar colors of the Glass style, see the Glass section of [AapsTopAppBar]. */
@Composable
private fun glassTopAppBarColors(tokens: AapsGlassTokens): TopAppBarColors =
    TopAppBarDefaults.topAppBarColors(
        containerColor = Color.Transparent,
        scrolledContainerColor = tokens.navBar,
        navigationIconContentColor = tokens.text1,
        titleContentColor = tokens.text1,
        actionIconContentColor = tokens.text1
    )

/**
 * The title in bold, as in the mockup. A title that names `MaterialTheme.typography.titleLarge`
 * itself gets the bold one too, because that style is replaced here; the size stays the one of the
 * theme, so it still grows on a tablet.
 */
@Composable
private fun GlassTopBarTitle(title: @Composable () -> Unit) {
    val barStyle = LocalTextStyle.current
    val typography = MaterialTheme.typography
    val boldTitle = typography.titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = GlassTitleLetterSpacing)
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme,
        typography = typography.copy(titleLarge = boldTitle),
        shapes = MaterialTheme.shapes
    ) {
        // MaterialTheme sets its own text style; keep the one of the bar, made bold.
        ProvideTextStyle(barStyle.copy(fontWeight = FontWeight.Bold, letterSpacing = GlassTitleLetterSpacing), content = title)
    }
}

/** The actions on one glass pill (a circle for a single action). No actions: nothing is drawn. */
@Composable
private fun GlassTopBarActions(tokens: AapsGlassTokens, actions: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.aapsGlassButtonSlot(tokens),
        verticalAlignment = Alignment.CenterVertically,
        content = actions
    )
}

/** Slightly tighter letters for the bold title, as in the mockup (-0.01 em). */
private val GlassTitleLetterSpacing = (-0.01).em
