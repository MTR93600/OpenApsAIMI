package app.aaps.plugins.source.medtrum

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PermissionGroup
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.source.AbstractBgSourcePlugin
import app.aaps.plugins.source.R
import app.aaps.plugins.source.SourceStrings
import app.aaps.plugins.source.compose.BgSourceComposeContent
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlin.math.roundToInt

@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(485)
@SingleIn(AppScope::class)
@Inject
class MedtrumNanoPlugin(
    rh: ResourceHelper,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    config: Config,
    private val context: Context,
    persistenceLayer: PersistenceLayer,
    rxBus: RxBus,
    notificationManager: NotificationManager,
) : AbstractBgSourcePlugin(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .composeContent { plugin ->
            MedtrumComposeContent(
                title = rh.gs(R.string.medtrum),
                plugin = plugin as MedtrumNanoPlugin
            )
        }
        .icon(IcGenericCgm)
        .pluginName(TextRef.AndroidRes(R.string.medtrum))
        .preferencesVisibleInSimpleMode(true)
        .description(TextRef.AndroidRes(R.string.description_source_medtrum)),
    ownPreferences = emptyList(),
    aapsLogger, rh, preferences, config, notificationManager
), BgSource {

    private var uiTick by mutableIntStateOf(0)

    private val bleManager = MedtrumBleManager(
        context = context,
        aapsLogger = aapsLogger,
        persistenceLayer = persistenceLayer,
        rxBus = rxBus,
        onStatusChanged = { uiTick++ },
    )

    override fun requiredPermissions(): List<PermissionGroup> = listOf(
        PermissionGroup(
            permissions = listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            ),
            rationaleTitle = TextRef.AndroidRes(R.string.medtrum_bt_permission_title),
            rationaleDescription = TextRef.AndroidRes(R.string.medtrum_bt_permission_description),
        )
    )

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "medtrum_settings",
        title = TextRef.AndroidRes(R.string.medtrum),
        summary = TextRef.AndroidRes(R.string.description_source_medtrum),
        items = emptyList(),
        icon = pluginDescription.icon,
    )

    override suspend fun onStart() {
        super.onStart()
        val savedSerial = MedtrumPersistence.getSerialNumber(context)
        if (savedSerial > 0L) {
            bleManager.start(MedtrumPersistence.formatSerialHex(savedSerial))
        }
    }

    override suspend fun onStop() {
        super.onStop()
        bleManager.stop()
    }

    override fun hasSensorError(): Boolean = bleManager.authGaveUp || bleManager.deviceRejected

    @Composable
    fun MedtrumComposeScreen(modifier: Modifier = Modifier) {
        val currentTick = uiTick
        if (currentTick < 0) return

        val composeContext = LocalContext.current
        var hasBtPermission by remember {
            mutableStateOf(
                ContextCompat.checkSelfPermission(composeContext, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                    ContextCompat.checkSelfPermission(composeContext, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            )
        }
        val permissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { results ->
            hasBtPermission = results.values.all { it }
        }

        val initialHex = remember {
            val sn = MedtrumPersistence.getSerialNumber(context)
            if (sn > 0L) MedtrumPersistence.formatSerialHex(sn) else ""
        }
        var serialInput by remember { mutableStateOf(initialHex) }
        var calInput by remember { mutableStateOf("") }
        val isValidSerial = MedtrumPersistence.parseSerialNumber(serialInput) != null
        val logText = remember(currentTick) { bleManager.getConnectionLogText() }

        CompositionLocalProvider(LocalPreferences provides preferences) {
            AapsTheme {
                Column(
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(AapsSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(AapsSpacing.large),
                ) {
                    if (!hasBtPermission) {
                        Button(
                            onClick = {
                                permissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.BLUETOOTH_SCAN,
                                        Manifest.permission.BLUETOOTH_CONNECT,
                                    )
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.medtrum_bt_permission_title))
                        }
                    }

                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(AapsSpacing.large),
                            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                        ) {
                            Text(
                                text = stringResource(R.string.medtrum_status_label, bleManager.getStatusText()),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Bold,
                            )
                            val bg = bleManager.lastGlucoseMgdl
                            if (bg != null) {
                                Text(
                                    text = stringResource(R.string.medtrum_last_glucose, bg.roundToInt()),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            if (bleManager.batteryMillivolts > 0) {
                                Text(
                                    text = stringResource(R.string.medtrum_battery, bleManager.batteryMillivolts),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            val ageH = MedtrumSensorLife.ageHours(bleManager.sensorStartMs, System.currentTimeMillis())
                            val remH = MedtrumSensorLife.remainingHours(bleManager.sensorStartMs, System.currentTimeMillis())
                            if (ageH >= 0) {
                                Text(
                                    text = stringResource(
                                        R.string.medtrum_wear_time,
                                        ageH / 24,
                                        ageH % 24,
                                        remH / 24,
                                        remH % 24,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = serialInput,
                        onValueChange = { if (it.length <= 8) serialInput = it.uppercase() },
                        label = { Text(stringResource(R.string.medtrum_serial_label)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium),
                    ) {
                        Button(
                            onClick = { bleManager.start(serialInput) },
                            enabled = isValidSerial && hasBtPermission,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.medtrum_save_connect))
                        }
                        OutlinedButton(
                            onClick = { bleManager.reconnect() },
                            enabled = isValidSerial && hasBtPermission,
                        ) {
                            Text(stringResource(R.string.medtrum_reconnect))
                        }
                    }
                    Button(
                        onClick = { bleManager.startNewSensor() },
                        enabled = bleManager.phase == MedtrumBleManager.Phase.STREAMING,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.medtrum_start_sensor))
                    }
                    if (bleManager.phase == MedtrumBleManager.Phase.STREAMING) {
                        OutlinedTextField(
                            value = calInput,
                            onValueChange = { calInput = it.filter { c -> c.isDigit() } },
                            label = { Text(stringResource(R.string.medtrum_calibrate_label)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                val mgdl = calInput.toIntOrNull()
                                if (mgdl != null && mgdl in 20..600) {
                                    bleManager.calibrate(mgdl)
                                    calInput = ""
                                }
                            },
                            enabled = (calInput.toIntOrNull() ?: 0) in 20..600,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.medtrum_send_calibration))
                        }
                    }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(AapsSpacing.medium),
                            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Registro de ligação (BLE)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(
                                        onClick = {
                                            val clipboard = composeContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            clipboard?.setPrimaryClip(ClipData.newPlainText("Medtrum BLE Log", logText))
                                            Toast.makeText(composeContext, "Registro copiado", Toast.LENGTH_SHORT).show()
                                        }
                                    ) {
                                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                                        Text("Copiar")
                                    }
                                    IconButton(onClick = { bleManager.clearConnectionLog() }) {
                                        Icon(Icons.Filled.DeleteOutline, contentDescription = "Limpar registro")
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 100.dp, max = 220.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                                    .verticalScroll(rememberScrollState())
                                    .padding(8.dp)
                            ) {
                                Text(
                                    text = logText,
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 15.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
private enum class MedtrumTab { STATUS, READINGS }
private class MedtrumComposeContent(
    private val title: String,
    private val plugin: MedtrumNanoPlugin,
) : ComposablePluginContent {
    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?
    ) {
        var tab by remember { mutableStateOf(MedtrumTab.STATUS) }
        val readings = remember(title) { BgSourceComposeContent(title = title) }
        Column(modifier = Modifier.fillMaxSize()) {
            PrimaryTabRow(selectedTabIndex = tab.ordinal) {
                MedtrumTab.entries.forEach { entry ->
                    Tab(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        text = {
                            Text(
                                app.aaps.core.ui.compose.stringResource(
                                    when (entry) {
                                        MedtrumTab.STATUS -> SourceStrings.dexcom_oneplus_tab_status
                                        MedtrumTab.READINGS -> SourceStrings.dexcom_oneplus_tab_readings
                                    }
                                )
                            )
                        }
                    )
                }
            }
            Box(modifier = Modifier.weight(1f)) {
                when (tab) {
                    MedtrumTab.STATUS -> {
                        val backLabel = app.aaps.core.ui.compose.stringResource(CoreUiStrings.back)
                        val settingsLabel = app.aaps.core.ui.compose.stringResource(CoreUiStrings.settings)
                        LaunchedEffect(tab) {
                            setToolbarConfig(
                                ToolbarConfig(
                                    title = title,
                                    navigationIcon = {
                                        IconButton(onClick = onNavigateBack) {
                                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = backLabel)
                                        }
                                    },
                                    actions = {
                                        onSettings?.let { action ->
                                            IconButton(onClick = action) {
                                                Icon(Icons.Filled.Settings, contentDescription = settingsLabel)
                                            }
                                        }
                                    }
                                )
                            )
                        }
                        Box(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                            plugin.MedtrumComposeScreen()
                        }
                    }
                    MedtrumTab.READINGS -> readings.Render(setToolbarConfig, onNavigateBack, onSettings)
                }
            }
        }
    }
}

