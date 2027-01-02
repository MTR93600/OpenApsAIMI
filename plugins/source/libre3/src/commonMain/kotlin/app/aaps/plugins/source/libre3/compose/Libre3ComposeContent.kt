package app.aaps.plugins.source.libre3.compose

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.aaps.core.interfaces.pump.ble.BleCentral
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.PluginTab
import app.aaps.core.ui.compose.PluginTabsContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.dialogs.OkCancelDialog
import app.aaps.core.ui.compose.dialogs.OkDialog
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.core.ui.compose.pump.BleReadyCheck
import app.aaps.core.ui.compose.pump.PumpOverviewScreen
import app.aaps.core.ui.compose.rememberPluginTabsState
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.source.compose.BgSourceComposeContent
import app.aaps.plugins.source.libre3.Libre3Strings
import app.aaps.plugins.source.libre3.ports.Libre3Phone

/** How much text a share may carry, so a long log cannot break the send. */
private const val MAX_SHARED_CHARACTERS = 200_000

private const val TAB_STATUS = "status"
private const val TAB_SECOND = "second"
private const val TAB_READINGS = "readings"

/**
 * The plugin tab of the Libre 3 source, with the layout of the other CGM drivers: Status (the sensor) and Readings (the
 * list every BG source shows). The scan wizard and the driver log take the place of the tabs while they are open.
 */
class Libre3ComposeContent(
    private val pluginName: String,
    private val bleReadyCheck: BleReadyCheck,
    private val central: BleCentral,
    private val phone: Libre3Phone
) : ComposablePluginContent {

    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?
    ) {
        val viewModel: Libre3ViewModel = metroViewModel()
        val status by viewModel.status.collectAsStateWithLifecycle()
        val scanning by viewModel.scanning.collectAsStateWithLifecycle()
        val wizard by viewModel.wizard.collectAsStateWithLifecycle()
        val second by viewModel.secondSensor.collectAsStateWithLifecycle()
        val dialog by viewModel.dialog.collectAsStateWithLifecycle()
        val readings = remember { BgSourceComposeContent(title = pluginName) }
        val tabs = rememberPluginTabsState()
        var askForget by remember { mutableStateOf(false) }
        var showLog by remember { mutableStateOf(false) }

        // Asks to turn on Bluetooth and grant the permissions when needed.
        bleReadyCheck.Check(central, onReady = {}, onFailed = {})

        wizard?.let { state ->
            Libre3ScanWizard(
                state = state,
                scanning = scanning,
                phone = phone,
                actions = Libre3WizardActions(
                    onNext = viewModel::wizardNext,
                    onBack = viewModel::wizardBack,
                    onClose = {
                        viewModel.closeWizard()
                        tabs.select(TAB_STATUS)
                    },
                    onTag = viewModel::onWizardTag,
                    onScanEmulated = if (viewModel.emulated) viewModel::scanEmulated else null
                ),
                setToolbarConfig = setToolbarConfig
            )
            return
        }

        if (showLog) {
            LogScreen(setToolbarConfig, onBack = { showLog = false })
            return
        }

        val actions = remember(viewModel) {
            Libre3StatusActions(
                onStart = viewModel::startSensor,
                onScan = viewModel::scanSensor,
                onForget = { askForget = true },
                onOpenLog = { showLog = true },
                onStartSecond = viewModel::startSecondSensor
            )
        }
        val secondActions = remember(viewModel) { Libre3SecondSensorActions(onSwitch = viewModel::askSwitch, onGiveUp = viewModel::askGiveUpSecond) }
        PluginTabsContent(
            state = tabs,
            tabs = listOfNotNull(
                PluginTab(stringResource(Libre3Strings.libre3_tab_status), key = TAB_STATUS) {
                    PluginToolbar(setToolbarConfig, onNavigateBack, onSettings)
                    Libre3StatusOverview(input = status, format = viewModel.format, actions = actions)
                },
                // Only while there is a second sensor in its pre-soak.
                second?.let { input ->
                    PluginTab(stringResource(Libre3Strings.libre3_tab_second), key = TAB_SECOND) {
                        PluginToolbar(setToolbarConfig, onNavigateBack, onSettings)
                        PumpOverviewScreen(
                            state = Libre3SecondSensorState.build(input, viewModel.format, secondActions),
                            customContent = {
                                Text(
                                    text = stringResource(Libre3Strings.libre3_second_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        )
                    }
                },
                PluginTab(stringResource(Libre3Strings.libre3_tab_readings), key = TAB_READINGS) {
                    readings.Render(setToolbarConfig, onNavigateBack, onSettings)
                }
            )
        )

        dialog?.let { shown ->
            val confirm = shown.confirm
            if (confirm != null) OkCancelDialog(title = shown.title, message = shown.text, onConfirm = confirm, onDismiss = viewModel::closeDialog)
            else OkDialog(title = shown.title, message = shown.text, onDismiss = viewModel::closeDialog)
        }

        if (askForget) {
            OkCancelDialog(
                title = stringResource(Libre3Strings.libre3_forget_sensor),
                message = stringResource(Libre3Strings.libre3_forget_confirm),
                onConfirm = {
                    askForget = false
                    viewModel.forgetSensor()
                },
                onDismiss = { askForget = false }
            )
        }
    }

    /** The toolbar of the Status tab. Readings sets its own, so each tab sets it when it is chosen. */
    @Composable
    private fun PluginToolbar(setToolbarConfig: (ToolbarConfig) -> Unit, onNavigateBack: () -> Unit, onSettings: (() -> Unit)?) {
        LaunchedEffect(Unit) {
            setToolbarConfig(
                ToolbarConfig(
                    title = pluginName,
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(CoreUiStrings.back))
                        }
                    },
                    actions = {
                        onSettings?.let { action ->
                            IconButton(onClick = action) {
                                Icon(Icons.Filled.Settings, contentDescription = stringResource(CoreUiStrings.settings))
                            }
                        }
                    }
                )
            )
        }
    }

    /** The driver log, opened from Status. Back returns to the tabs. */
    @Composable
    private fun LogScreen(setToolbarConfig: (ToolbarConfig) -> Unit, onBack: () -> Unit) {
        val viewModel: Libre3LogViewModel = metroViewModel()
        val title = stringResource(Libre3Strings.libre3_log)
        var reloads by remember { mutableIntStateOf(0) }
        var lines by remember { mutableStateOf(emptyList<String>()) }
        LaunchedEffect(Unit) {
            setToolbarConfig(
                ToolbarConfig(
                    title = title,
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(CoreUiStrings.back))
                        }
                    },
                    actions = {
                        IconButton(onClick = { reloads++ }) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(Libre3Strings.libre3_log_refresh))
                        }
                        IconButton(
                            enabled = lines.isNotEmpty(),
                            onClick = { phone.shareLog(lines.joinToString("\n").takeLast(MAX_SHARED_CHARACTERS)) }
                        ) {
                            Icon(Icons.Filled.Share, contentDescription = stringResource(Libre3Strings.libre3_log_share))
                        }
                    }
                )
            )
        }
        NavigationBackHandler(state = rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = true, onBackCompleted = onBack)
        Libre3LogScreen(viewModel = viewModel, reloads = reloads, onLinesChanged = { lines = it })
    }
}
