package app.aaps.plugins.source.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.dexcomg6.G6SensorCode
import app.aaps.plugins.source.DexcomG6CalibrationUi
import app.aaps.plugins.source.DexcomG6DriverLog
import app.aaps.plugins.source.DexcomG6Host
import app.aaps.plugins.source.DexcomG6ScreenState
import app.aaps.plugins.source.SourceStrings
import app.aaps.plugins.source.dexcomG6DurationText
import kotlinx.coroutines.delay

private const val LOG_REFRESH_MILLIS = 5_000L
private const val MAX_SHARED_CHARACTERS = 200_000

private enum class DexcomG6Tab { STATUS, READINGS }

/**
 * Plugin screen for the native G6 source, the same on Android and iPhone.
 *
 * Status uses [CgmScaffold], [CgmStateChip] and the warm-up ring. The driver log uses the same
 * line list as the ONE+ log. Readings is the list every BG source shows.
 */
internal class DexcomG6ComposeContent(
    private val title: String,
) : ComposablePluginContent {

    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?,
    ) {
        var tab by remember { mutableStateOf(DexcomG6Tab.STATUS) }
        var showLog by remember { mutableStateOf(false) }
        val readings = remember(title) { BgSourceComposeContent(title = title) }
        if (showLog) {
            LogPage(setToolbarConfig, onBack = { showLog = false })
            return
        }
        Column(modifier = Modifier.fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                DexcomG6Tab.entries.forEach { entry ->
                    Tab(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        text = {
                            Text(
                                stringResource(
                                    when (entry) {
                                        DexcomG6Tab.STATUS -> SourceStrings.dexcom_g6_tab_status
                                        DexcomG6Tab.READINGS -> SourceStrings.dexcom_g6_tab_readings
                                    },
                                ),
                            )
                        },
                    )
                }
            }
            Box(modifier = Modifier.weight(1f)) {
                when (tab) {
                    DexcomG6Tab.STATUS -> {
                        val backLabel = stringResource(CoreUiStrings.back)
                        val settingsLabel = stringResource(CoreUiStrings.settings)
                        LaunchedEffect(tab) {
                            setToolbarConfig(
                                ToolbarConfig(
                                    title = title,
                                    navigationIcon = {
                                        IconButton(onClick = onNavigateBack) {
                                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = backLabel)
                                        }
                                    },
                                    actions = settingsAction(onSettings, settingsLabel),
                                ),
                            )
                        }
                        val viewModel: DexcomG6ViewModel = metroViewModel()
                        val state by viewModel.plugin.screen.collectAsState()
                        DexcomG6StatusPane(
                            state = state,
                            onOpenLog = { showLog = true },
                            onStart = { code -> viewModel.plugin.startSensor(code) },
                            onStop = { viewModel.plugin.stopSensor() },
                        )
                    }
                    DexcomG6Tab.READINGS -> readings.Render(setToolbarConfig, onNavigateBack, onSettings)
                }
            }
        }
    }

    @Composable
    private fun LogPage(setToolbarConfig: (ToolbarConfig) -> Unit, onBack: () -> Unit) {
        val viewModel: DexcomG6ViewModel = metroViewModel()
        val host = viewModel.host
        var reloads by remember { mutableIntStateOf(0) }
        var lines by remember { mutableStateOf(emptyList<String>()) }
        val logTitle = stringResource(SourceStrings.cgm_driver_log_title)
        val backLabel = stringResource(CoreUiStrings.back)
        val refreshLabel = stringResource(SourceStrings.cgm_driver_log_refresh)
        val shareLabel = stringResource(SourceStrings.cgm_driver_log_share)
        LaunchedEffect(Unit) {
            setToolbarConfig(
                ToolbarConfig(
                    title = logTitle,
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = backLabel)
                        }
                    },
                    actions = {
                        IconButton(onClick = { reloads++ }) {
                            Icon(Icons.Filled.Refresh, contentDescription = refreshLabel)
                        }
                        host.logSharer?.let { share ->
                            IconButton(
                                enabled = lines.isNotEmpty(),
                                onClick = { share(lines.joinToString("\n").takeLast(MAX_SHARED_CHARACTERS)) },
                            ) {
                                Icon(Icons.Filled.Share, contentDescription = shareLabel)
                            }
                        }
                    },
                ),
            )
        }
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = true,
            onBackCompleted = onBack,
        )
        CgmScaffold(title = logTitle, onNavigate = onBack, showTopBar = false) {
            DexcomG6LogPane(host = host, reloads = reloads, onLinesChanged = { lines = it })
        }
    }

    private fun settingsAction(onSettings: (() -> Unit)?, label: String): @Composable RowScope.() -> Unit = {
        onSettings?.let { action ->
            IconButton(onClick = action) {
                Icon(Icons.Filled.Settings, contentDescription = label)
            }
        }
    }
}

@Composable
internal fun DexcomG6StatusPane(
    state: DexcomG6ScreenState,
    onOpenLog: () -> Unit,
    onStart: (G6SensorCode) -> Unit,
    onStop: () -> Unit,
) {
    CgmScaffold(
        title = stringResource(SourceStrings.dexcom_g6_native),
        onNavigate = {},
        showTopBar = false,
    ) {
        CgmLazyColumn {
            item {
                val phase = state.warmup.phase
                if (phase == CgmWarmupPhase.WARMING || phase == CgmWarmupPhase.PAIRING) {
                    val totalMs = state.warmupTotalMs.toFloat()
                    val progress = state.warmup.remainingMs?.let { left ->
                        (1f - left / totalMs).coerceIn(0f, 1f)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(AapsSpacing.warmupRingMax),
                    ) {
                        CgmWarmupRing(progress = progress, state = phase.toUiState()) {
                            val remaining = state.warmup.remainingMs
                            Text(
                                text = if (remaining != null) {
                                    stringResource(SourceStrings.dexcom_g6_time_left, dexcomG6DurationText(remaining))
                                } else {
                                    stringResource(phaseLabel(phase))
                                },
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                    }
                }
            }
            item {
                CgmCard {
                    CgmCardHeader(
                        title = stringResource(SourceStrings.dexcom_g6_native),
                        trailing = {
                            CgmStateChip(
                                state = state.warmup.phase.toUiState(),
                                label = stringResource(phaseLabel(state.warmup.phase)),
                            )
                        },
                    )
                    if (state.idMissing) {
                        Text(stringResource(SourceStrings.dexcom_g6_id_missing))
                    }
                    if (state.listenOnly) {
                        Text(stringResource(SourceStrings.dexcom_g6_listen_only_on))
                    }
                    CgmKeyValueRow(
                        label = stringResource(SourceStrings.dexcom_g6_row_transmitter),
                        value = state.transmitterId.ifBlank { stringResource(SourceStrings.dexcom_g6_value_none) },
                    )
                    CgmKeyValueRow(
                        label = stringResource(SourceStrings.dexcom_g6_row_session),
                        value = stringResource(
                            if (state.sessionUp) SourceStrings.dexcom_g6_session_up else SourceStrings.dexcom_g6_session_down,
                        ),
                    )
                    CgmKeyValueRow(
                        label = stringResource(SourceStrings.dexcom_g6_row_glucose),
                        value = glucoseText(state),
                    )
                    CgmKeyValueRow(
                        label = stringResource(SourceStrings.dexcom_g6_row_calibration),
                        value = stringResource(calibrationLabel(state.calibration)),
                    )
                    CgmKeyValueRow(
                        label = stringResource(SourceStrings.dexcom_g6_row_model),
                        value = state.model ?: stringResource(SourceStrings.dexcom_g6_value_none),
                    )
                    CgmKeyValueRow(
                        label = stringResource(SourceStrings.dexcom_g6_row_battery),
                        value = state.battery ?: stringResource(SourceStrings.dexcom_g6_value_none),
                    )
                    CgmKeyValueRow(
                        label = stringResource(SourceStrings.dexcom_g6_row_firmware),
                        value = state.firmware ?: stringResource(SourceStrings.dexcom_g6_value_none),
                    )
                    CgmKeyValueRow(
                        label = stringResource(SourceStrings.dexcom_g6_row_runtime),
                        value = state.runtimeDays?.let { stringResource(SourceStrings.dexcom_g6_runtime_days, it) }
                            ?: stringResource(SourceStrings.dexcom_g6_value_none),
                    )
                    state.lastFailure?.let { failure ->
                        CgmKeyValueRow(
                            label = stringResource(SourceStrings.dexcom_g6_row_failure),
                            value = failure,
                        )
                    }
                    Button(onClick = onOpenLog, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(SourceStrings.cgm_driver_log_open))
                    }
                }
            }
            item {
                DexcomG6CommandCard(state = state, onStart = onStart, onStop = onStop)
            }
        }
    }
}

@Composable
private fun glucoseText(state: DexcomG6ScreenState): String {
    val mgdl = state.glucoseMgDl ?: return stringResource(SourceStrings.dexcom_g6_value_none)
    return stringResource(SourceStrings.dexcom_g6_glucose_value, mgdl, stringResource(trendLabel(state.trend)))
}

@Composable
internal fun DexcomG6LogPane(
    host: DexcomG6Host,
    reloads: Int,
    onLinesChanged: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var log by remember { mutableStateOf<DexcomG6DriverLog?>(null) }
    val listState = rememberLazyListState()
    LaunchedEffect(reloads) {
        while (true) {
            val read = host.driverLog()
            log = read
            onLinesChanged(read.lines)
            delay(LOG_REFRESH_MILLIS)
        }
    }
    val lines = log?.lines.orEmpty()
    LaunchedEffect(lines.size) {
        val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
        val following = last == null || last >= lines.size - 3
        if (following && lines.isNotEmpty()) listState.scrollToItem(lines.lastIndex)
    }
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
    ) {
        log?.let { current ->
            Text(
                text = stringResource(current.note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (lines.isEmpty()) {
            Text(stringResource(SourceStrings.cgm_driver_log_empty))
        } else {
            Text(
                text = stringResource(SourceStrings.cgm_driver_log_count, lines.size),
                style = MaterialTheme.typography.labelMedium,
            )
            SelectionContainer {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    items(lines) { line ->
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

private fun phaseLabel(phase: CgmWarmupPhase): TextRef = when (phase) {
    CgmWarmupPhase.IDLE -> SourceStrings.dexcom_g6_phase_idle
    CgmWarmupPhase.PAIRING -> SourceStrings.dexcom_g6_phase_pairing
    CgmWarmupPhase.CONNECTING -> SourceStrings.dexcom_g6_phase_connecting
    CgmWarmupPhase.RECONNECTING -> SourceStrings.dexcom_g6_phase_reconnecting
    CgmWarmupPhase.WARMING -> SourceStrings.dexcom_g6_phase_warming
    CgmWarmupPhase.READY -> SourceStrings.dexcom_g6_phase_ready
    CgmWarmupPhase.FAILED -> SourceStrings.dexcom_g6_phase_failed
}

private fun calibrationLabel(calibration: DexcomG6CalibrationUi): TextRef = when (calibration) {
    DexcomG6CalibrationUi.NONE -> SourceStrings.dexcom_g6_calibration_none
    DexcomG6CalibrationUi.WARMUP -> SourceStrings.dexcom_g6_calibration_warmup
    DexcomG6CalibrationUi.NEEDED -> SourceStrings.dexcom_g6_calibration_needed
    DexcomG6CalibrationUi.OK -> SourceStrings.dexcom_g6_calibration_ok
    DexcomG6CalibrationUi.FAILED -> SourceStrings.dexcom_g6_calibration_failed
    DexcomG6CalibrationUi.STOPPED -> SourceStrings.dexcom_g6_calibration_stopped
}

private fun trendLabel(trend: TrendArrow): TextRef = when (trend) {
    TrendArrow.NONE -> SourceStrings.dexcom_g6_trend_none
    TrendArrow.TRIPLE_UP, TrendArrow.DOUBLE_UP -> SourceStrings.dexcom_g6_trend_fast_up
    TrendArrow.SINGLE_UP -> SourceStrings.dexcom_g6_trend_up
    TrendArrow.FORTY_FIVE_UP -> SourceStrings.dexcom_g6_trend_slow_up
    TrendArrow.FLAT -> SourceStrings.dexcom_g6_trend_flat
    TrendArrow.FORTY_FIVE_DOWN -> SourceStrings.dexcom_g6_trend_slow_down
    TrendArrow.SINGLE_DOWN -> SourceStrings.dexcom_g6_trend_down
    TrendArrow.DOUBLE_DOWN, TrendArrow.TRIPLE_DOWN -> SourceStrings.dexcom_g6_trend_fast_down
}
