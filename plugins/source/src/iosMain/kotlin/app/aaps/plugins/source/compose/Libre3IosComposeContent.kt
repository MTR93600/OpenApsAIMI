package app.aaps.plugins.source.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.source.Libre3IosHost
import app.aaps.plugins.source.SourceStrings
import kotlin.time.Clock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How often the status screen reads the driver again while it is open. */
private const val STATUS_REFRESH_MILLIS = 2_000L

private enum class Libre3IosTab { STATUS, READINGS }

/**
 * The Libre 3 plugin tab on iPhone.
 *
 * Status is the sensor card, the NFC scan and the way into the driver log. Readings is the list
 * every BG source shows. The log is a screen of its own; back returns to Status.
 */
internal class Libre3IosComposeContent(
    private val title: String,
    private val host: Libre3IosHost,
) : ComposablePluginContent {

    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?,
    ) {
        var tab by remember { mutableStateOf(Libre3IosTab.STATUS) }
        var showLog by remember { mutableStateOf(false) }
        val readings = remember(title) { BgSourceComposeContent(title = title) }

        if (showLog) {
            LogPage(setToolbarConfig, onBack = { showLog = false })
            return
        }
        Column(modifier = Modifier.fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                Libre3IosTab.entries.forEach { entry ->
                    Tab(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        text = {
                            Text(
                                stringResource(
                                    when (entry) {
                                        Libre3IosTab.STATUS   -> SourceStrings.libre3_ios_tab_status
                                        Libre3IosTab.READINGS -> SourceStrings.libre3_ios_tab_readings
                                    },
                                ),
                            )
                        },
                    )
                }
            }
            Box(modifier = Modifier.weight(1f)) {
                when (tab) {
                    Libre3IosTab.STATUS   -> StatusPage(setToolbarConfig, onNavigateBack) { showLog = true }
                    Libre3IosTab.READINGS -> readings.Render(setToolbarConfig, onNavigateBack, onSettings)
                }
            }
        }
    }

    @Composable
    private fun StatusPage(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onOpenLog: () -> Unit,
    ) {
        var ui by remember { mutableStateOf<Libre3IosStatusUi?>(null) }
        val notice by host.scanNotice.collectAsStateWithLifecycle()
        LaunchedEffect(Unit) {
            while (true) {
                ui = host.readStatus(Clock.System.now().toEpochMilliseconds())
                delay(STATUS_REFRESH_MILLIS)
            }
        }
        val backLabel = stringResource(CoreUiStrings.back)
        // Once per visit. The status refresh must not write the toolbar again on every tick.
        LaunchedEffect(title, backLabel) {
            setToolbarConfig(
                ToolbarConfig(
                    title = title,
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = backLabel)
                        }
                    },
                    actions = {},
                ),
            )
        }
        val scanSlot by host.scanSlot.collectAsStateWithLifecycle()
        ui?.let { current ->
            Libre3IosStatusScreen(
                ui = current,
                scanNotice = notice,
                scanSlot = scanSlot,
                onScanSlot = host::chooseScanSlot,
                onScan = host::startNfcScan,
                onOpenLog = onOpenLog,
                onSessionButton = { host.sessionButtonClick() },
                onForget = host::forgetSensor,
                onPromote = host::promoteStagingSensor,
            )
        }
    }

    @Composable
    private fun LogPage(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onBack: () -> Unit,
    ) {
        var lines by remember { mutableStateOf<List<String>>(emptyList()) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(Unit) {
            while (true) {
                lines = host.readLogLines(Clock.System.now().toEpochMilliseconds())
                delay(STATUS_REFRESH_MILLIS)
            }
        }
        val backLabel = stringResource(CoreUiStrings.back)
        val logTitle = stringResource(SourceStrings.cgm_driver_log_title)
        val shareLabel = stringResource(SourceStrings.cgm_driver_log_share)
        val canShare = lines.isNotEmpty()
        // Only when the title or the share state changes. A new line must not rebuild the toolbar.
        LaunchedEffect(logTitle, backLabel, shareLabel, canShare) {
            setToolbarConfig(
                ToolbarConfig(
                    title = logTitle,
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = backLabel)
                        }
                    },
                    actions = {
                        IconButton(
                            enabled = canShare,
                            onClick = {
                                scope.launch {
                                    host.shareDriverLog(Clock.System.now().toEpochMilliseconds())
                                }
                            },
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = shareLabel)
                        }
                    },
                ),
            )
        }
        Libre3IosLogScreen(lines = lines)
    }
}
