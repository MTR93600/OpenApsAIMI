package app.aaps.plugins.source.medtrum

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import app.aaps.core.keys.interfaces.withClick
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.source.AbstractBgSourcePlugin
import app.aaps.plugins.source.R
import app.aaps.plugins.source.compose.BgSourceComposeContent
import app.aaps.plugins.source.keys.MedtrumIntentKey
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
        .composeContent { _ ->
            MedtrumComposeContent(
                title = rh.gs(R.string.medtrum),
                onOpenSettings = {
                    MedtrumStatusActivity.launch(context)
                },
            )
        }
        .icon(IcGenericCgm)
        .pluginName(TextRef.AndroidRes(R.string.medtrum))
        .preferencesVisibleInSimpleMode(true)
        .description(TextRef.AndroidRes(R.string.description_source_medtrum)),
    ownPreferences = listOf(MedtrumIntentKey.Status),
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

    init {
        MedtrumStatusActivity.register(this, preferences)
    }

    private fun requiredRuntimePermissions(): List<String> = buildList {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun requiredPermissions(): List<PermissionGroup> = listOf(
        PermissionGroup(
            permissions = requiredRuntimePermissions(),
            rationaleTitle = TextRef.AndroidRes(R.string.medtrum_bt_permission_title),
            rationaleDescription = TextRef.AndroidRes(R.string.medtrum_bt_permission_description),
        )
    )

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "medtrum_nano_settings",
        title = TextRef.AndroidRes(R.string.medtrum),
        summary = TextRef.AndroidRes(R.string.description_source_medtrum),
        items = listOf(
            MedtrumIntentKey.Status.withClick {
                MedtrumStatusActivity.launch(context, this, preferences)
            }
        ),
        icon = pluginDescription.icon,
    )

    override suspend fun onStart() {
        super.onStart()
        MedtrumStatusActivity.register(this, preferences)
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
        val runtimePermissions = remember { requiredRuntimePermissions() }

        var hasAllPermissions by remember {
            mutableStateOf(
                runtimePermissions.all { perm ->
                    ContextCompat.checkSelfPermission(composeContext, perm) == PackageManager.PERMISSION_GRANTED
                }
            )
        }
        val permissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { results ->
            hasAllPermissions = results.values.all { it }
        }

        val initialHex = remember {
            val sn = MedtrumPersistence.getSerialNumber(context)
            if (sn > 0L) MedtrumPersistence.formatSerialHex(sn) else ""
        }
        var serialInput by remember { mutableStateOf(initialHex) }
        var calInput by remember { mutableStateOf("") }
        val isValidSerial = MedtrumPersistence.parseSerialNumber(serialInput) != null
        val logText = remember(currentTick) { bleManager.getConnectionLogText() }

        val isLinkActive = remember(currentTick) { bleManager.isConnectionActive() }
        val hasActiveSensor = remember(currentTick) { bleManager.hasActiveSensor() }
        val canStartNewSensor = bleManager.phase == MedtrumBleManager.Phase.STREAMING &&
            bleManager.sensorPhase == MedtrumProtocol.Phase.SETUP &&
            !hasActiveSensor

        CompositionLocalProvider(LocalPreferences provides preferences) {
            AapsTheme {
                Column(
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(AapsSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(AapsSpacing.large),
                ) {
                    if (!hasAllPermissions) {
                        Button(
                            onClick = {
                                permissionLauncher.launch(runtimePermissions.toTypedArray())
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
                        label = {
                            Text(
                                if (isLinkActive) "${stringResource(R.string.medtrum_serial_label)} (locked)"
                                else stringResource(R.string.medtrum_serial_label)
                            )
                        },
                        enabled = !isLinkActive,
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
                            enabled = isValidSerial && hasAllPermissions && !isLinkActive,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.medtrum_save_connect))
                        }
                        if (isLinkActive) {
                            Button(
                                onClick = { bleManager.stop() },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Disconnect")
                            }
                        } else {
                            OutlinedButton(
                                onClick = { bleManager.reconnect() },
                                enabled = isValidSerial && hasAllPermissions,
                            ) {
                                Text(stringResource(R.string.medtrum_reconnect))
                            }
                        }
                    }
                    if (isLinkActive) {
                        OutlinedButton(
                            onClick = { bleManager.reconnect() },
                            enabled = isValidSerial && hasAllPermissions,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.medtrum_reconnect))
                        }
                    }
                    Button(
                        onClick = { bleManager.startNewSensor() },
                        enabled = canStartNewSensor,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = if (hasActiveSensor) {
                                "Sensor already active"
                            } else {
                                stringResource(R.string.medtrum_start_sensor)
                            }
                        )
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
                                    text = "Connection Log (BLE)",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(
                                        onClick = {
                                            val clipboard = composeContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            clipboard?.setPrimaryClip(ClipData.newPlainText("Medtrum BLE Log", logText))
                                            Toast.makeText(composeContext, "Log copied", Toast.LENGTH_SHORT).show()
                                        }
                                    ) {
                                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                                        Text("Copy")
                                    }
                                    IconButton(onClick = { bleManager.clearConnectionLog() }) {
                                        Icon(Icons.Filled.DeleteOutline, contentDescription = "Clear log")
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
private class MedtrumComposeContent(
    private val title: String,
    private val onOpenSettings: () -> Unit,
) : ComposablePluginContent {
    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?
    ) {
        val readings = remember(title) { BgSourceComposeContent(title = title) }
        readings.Render(
            setToolbarConfig = setToolbarConfig,
            onNavigateBack = onNavigateBack,
            onSettings = onOpenSettings,
        )
    }
}