package app.aaps.plugins.source.activities

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.Preview
import app.aaps.core.interfaces.logging.LoggerUtils
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.AapsTopAppBar
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.MetroAppCompatActivity
import app.aaps.plugins.source.R
import app.aaps.plugins.source.logs.DriverLogFilter
import app.aaps.plugins.source.logs.DriverLogReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Shows what the native sensor drivers have written, without leaving the app.
 *
 * The point is a user who has a sensor that does not work. Their lines are in `AndroidAPS.log`
 * already, but reaching them means exporting the whole log folder and opening a five megabyte file
 * on a phone. This screen reads the same file, keeps only the driver lines, and lets them be read
 * or shared as they are.
 *
 * It is read only. Nothing here talks to a sensor.
 */
class CgmDriverLogActivity : MetroAppCompatActivity() {

    @Inject lateinit var preferences: Preferences

    @Inject lateinit var loggerUtils: LoggerUtils

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Other apps may not draw over this screen: an overlay could hide what a tap really does, here on a
        // sensor (start, calibration, pre-soak). Same as ComposeMainActivity. Needs HIDE_OVERLAY_WINDOWS.
        window.setHideOverlayWindows(true)
        val start = intent.getStringExtra(EXTRA_FILTER)
            ?.let { name -> DriverLogFilter.entries.firstOrNull { it.name == name } }
            ?: DriverLogFilter.ALL
        setContent {
            CompositionLocalProvider(LocalPreferences provides preferences) {
                AapsTheme {
                    CgmDriverLogScreen(
                        logDirectory = loggerUtils.logDirectory,
                        startFilter = start,
                        onBack = { finish() },
                    )
                }
            }
        }
    }

    companion object {

        /** Name of the [DriverLogFilter] the screen should open on. */
        const val EXTRA_FILTER = "driver_log_filter"
    }
}

/** How much text a share may carry, so a long session cannot break the send. */
private const val MAX_SHARED_CHARACTERS = 200_000

/** How often the screen goes back to the file while it is open. */
private const val REFRESH_MILLIS = 5_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CgmDriverLogScreen(
    logDirectory: String,
    startFilter: DriverLogFilter,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var filter by remember { mutableStateOf(startFilter) }
    var lines by remember { mutableStateOf(emptyList<String>()) }
    var reloads by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()

    LaunchedEffect(filter, reloads) {
        while (true) {
            lines = withContext(Dispatchers.IO) { DriverLogReader.read(logDirectory, filter) }
            delay(REFRESH_MILLIS)
        }
    }

    // Follow the end of the log while the user is already there, and leave them alone once they
    // have scrolled up to read something.
    val atEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@derivedStateOf true
            last >= lines.size - 2
        }
    }
    LaunchedEffect(lines) {
        if (atEnd && lines.isNotEmpty()) listState.scrollToItem(lines.lastIndex)
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            AapsTopAppBar(
                title = { Text(stringResource(R.string.cgm_driver_log_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.libre3_nav_back),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { reloads++ }) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.cgm_driver_log_refresh),
                        )
                    }
                    IconButton(
                        enabled = lines.isNotEmpty(),
                        onClick = {
                            val text = lines.joinToString("\n").takeLast(MAX_SHARED_CHARACTERS)
                            val send = Intent(Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, text)
                            context.startActivity(
                                Intent.createChooser(send, context.getString(R.string.cgm_driver_log_share))
                            )
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = stringResource(R.string.cgm_driver_log_share),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = AapsSpacing.medium),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
        ) {
            // The chips scroll sideways. Three of them just fit a 360 dp phone today; a fourth
            // driver would have pushed one off the edge with no way to reach it.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
            ) {
                FilterChip(
                    selected = filter == DriverLogFilter.ALL,
                    onClick = { filter = DriverLogFilter.ALL },
                    label = { Text(stringResource(R.string.cgm_driver_log_filter_all)) },
                )
                FilterChip(
                    selected = filter == DriverLogFilter.LIBRE3,
                    onClick = { filter = DriverLogFilter.LIBRE3 },
                    label = { Text(stringResource(R.string.cgm_driver_log_filter_libre3)) },
                )
                FilterChip(
                    selected = filter == DriverLogFilter.DEXCOM_ONE_PLUS,
                    onClick = { filter = DriverLogFilter.DEXCOM_ONE_PLUS },
                    label = { Text(stringResource(R.string.cgm_driver_log_filter_oneplus)) },
                )
                FilterChip(
                    selected = filter == DriverLogFilter.DEXCOM_G6,
                    onClick = { filter = DriverLogFilter.DEXCOM_G6 },
                    label = { Text(stringResource(R.string.cgm_driver_log_filter_g6)) },
                )
            }
            if (lines.isEmpty()) {
                Text(stringResource(R.string.cgm_driver_log_empty))
            } else {
                // How many lines, and whether the screen is still following the end of the file.
                // "Is it still moving?" is the question this screen is opened to answer.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.cgm_driver_log_count, lines.size),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                    if (atEnd) {
                        Text(
                            text = stringResource(R.string.cgm_driver_log_follow),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                SelectionContainer {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(lines) { line ->
                            // Long lines wrap rather than run off the side. A phone is narrow and
                            // a driver line can be a whole hex frame; wrapping is the only way to
                            // read one without dragging it across the screen.
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Preview
@Composable
private fun CgmDriverLogScreenPreview() {
    MaterialTheme {
        CgmDriverLogScreen(logDirectory = "", startFilter = DriverLogFilter.ALL, onBack = {})
    }
}
