package app.aaps.plugins.source.sibionics

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.icons.IcGenericCgm
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.source.AbstractBgSourcePlugin
import app.aaps.plugins.source.R
import app.aaps.plugins.source.compose.AnytimeQrScannerView
import app.aaps.plugins.source.compose.BgSourceComposeContent
import app.aaps.plugins.source.keys.SibionicsIntentKey
import app.aaps.plugins.source.keys.SibionicsStringKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(487)
@SingleIn(AppScope::class)
@Inject
class SibionicsPlugin(
    rh: ResourceHelper,
    logger: AAPSLogger,
    preferences: Preferences,
    config: Config,
    private val context: Context,
    persistenceLayer: PersistenceLayer,
    rxBus: RxBus,
    notificationManager: NotificationManager,
) : AbstractBgSourcePlugin(
    PluginDescription()
        .mainType(PluginType.BGSOURCE)
        .icon(IcGenericCgm)
        .pluginName(TextRef.AndroidRes(R.string.sibionics_native_name))
        .preferencesVisibleInSimpleMode(true)
        .description(TextRef.AndroidRes(R.string.sibionics_native_description)),
    ownPreferences = listOf(SibionicsIntentKey.Status),
    logger, rh, preferences, config, notificationManager
), BgSource {

    var snapshotState by mutableStateOf(SibionicsDriverSnapshot())
        private set

    var uiTick by mutableIntStateOf(0)
        private set

    var selectedVariant by mutableStateOf(SibionicsConstants.Variant.SB2_SPLIT)
        private set

    var isStartScreenOpen by mutableStateOf(false)
        private set

    var isQrScannerOpen by mutableStateOf(false)
        private set

    var lastQrPreviewMessage by mutableStateOf<String?>(null)
        private set

    private val bleManager = SibionicsBleManager(
        context = context,
        logger = logger,
        persistenceLayer = persistenceLayer,
        rxBus = rxBus,
        onStateChanged = { snap ->
            snapshotState = snap
            uiTick++
        },
    )

    init {
        SibionicsStatusActivity.register(this, preferences)
        pluginDescription.composeContent { _ ->
            SibionicsPluginComposeContent(
                title = "Sibionics Direct",
                plugin = this@SibionicsPlugin,
            )
        }
    }

    override fun requiredPermissions(): List<PermissionGroup> = listOf(
        PermissionGroup(
            permissions = listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            ),
            rationaleTitle = TextRef.AndroidRes(R.string.anytime_bt_permission_title),
            rationaleDescription = TextRef.AndroidRes(R.string.anytime_bt_permission_description),
        )
    )

    fun openStatusScreen() {
        SibionicsStatusActivity.launch(context, this, preferences)
    }

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "sibionics_native_settings",
        title = TextRef.AndroidRes(R.string.sibionics_native_settings_title),
        summary = TextRef.AndroidRes(R.string.sibionics_native_settings_summary),
        items = listOf(
            SibionicsIntentKey.Status.withClick {
                openStatusScreen()
            }
        ),
        icon = pluginDescription.icon,
    )

    fun savedSensorId(): String = preferences.get(SibionicsStringKey.SensorId).trim().uppercase(Locale.US)
    fun savedQrCode(): String = preferences.get(SibionicsStringKey.QrCode).trim()
    fun getConnectionLogText(): String = bleManager.getConnectionLogText()
    fun clearConnectionLog() {
        bleManager.clearConnectionLog()
        uiTick++
    }

    fun startDiscoveryScan() = bleManager.startDiscoveryScan()
    fun stopDiscoveryScan() = bleManager.stopDiscoveryScan()
    fun triggerReconnect() = bleManager.reconnect()
    fun triggerDisconnect() = bleManager.stop()
    fun triggerBackfill() = bleManager.triggerBackfill()
    fun triggerResetSession() = bleManager.resetSession()
    fun triggerCalibrate(mgdl: Int) = bleManager.calibrate(mgdl)

    fun selectVariant(variant: SibionicsConstants.Variant) {
        selectedVariant = variant
        preferences.put(SibionicsStringKey.VariantId, variant.id)
    }

    fun openStartScreen() {
        lastQrPreviewMessage = null
        isQrScannerOpen = false
        isStartScreenOpen = true
    }

    fun closeStartScreen() {
        bleManager.stopDiscoveryScan()
        isQrScannerOpen = false
        isStartScreenOpen = false
    }

    fun openQrScanner() {
        isQrScannerOpen = true
    }

    fun closeQrScanner() {
        isQrScannerOpen = false
    }

    fun onQrScanned(rawCode: String): Boolean {
        val cleaned = rawCode.trim()
        if (cleaned.isEmpty()) return false
        preferences.put(SibionicsStringKey.QrCode, cleaned)
        val parsed = SibionicsProtocol.parseQrCode(cleaned)
        if (parsed != null) {
            if (parsed.serial.isNotEmpty()) {
                preferences.put(SibionicsStringKey.SensorId, parsed.serial)
            }
            parsed.suggestedVariant?.let { selectVariant(it) }
            lastQrPreviewMessage = "QR válido • Serial: ${parsed.serial} • Sens.: ${parsed.decodedSensitivity}"
        } else {
            lastQrPreviewMessage = "Código capturado: $cleaned"
        }
        isQrScannerOpen = false
        return true
    }

    fun connectDiscoveredDevice(device: SibionicsDiscoveredDevice, withoutWarmup: Boolean) {
        preferences.put(SibionicsStringKey.SensorId, device.canonicalId)
        bleManager.start(
            sensorInput = device.address,
            qrCode = savedQrCode(),
            variant = selectedVariant,
            withoutWarmup = withoutWarmup,
        )
        isQrScannerOpen = false
        isStartScreenOpen = false
    }
    fun startNewSensor(sensorInput: String, qrCode: String, variant: SibionicsConstants.Variant) {
        selectVariant(variant)
        val cleanQr = qrCode.trim()
        val parsed = SibionicsProtocol.parseQrCode(cleanQr)
        val resolvedId = SibionicsConstants.canonicalSensorId(sensorInput)
            .ifBlank { parsed?.serial.orEmpty() }
        if (resolvedId.isNotEmpty()) preferences.put(SibionicsStringKey.SensorId, resolvedId)
        if (cleanQr.isNotEmpty()) preferences.put(SibionicsStringKey.QrCode, cleanQr)
        bleManager.start(
            sensorInput = resolvedId.ifBlank { null },
            qrCode = cleanQr,
            variant = variant,
            withoutWarmup = false,
        )
        isQrScannerOpen = false
        isStartScreenOpen = false
    }
    override suspend fun onStart() {
        super.onStart()
        SibionicsStatusActivity.register(this, preferences)
        selectedVariant = SibionicsConstants.Variant.fromId(preferences.get(SibionicsStringKey.VariantId))
        val savedId = savedSensorId()
        if (savedId.isNotBlank()) {
            bleManager.start(
                sensorInput = savedId,
                qrCode = savedQrCode(),
                variant = selectedVariant,
                withoutWarmup = false,
            )
        }
    }
    override suspend fun onStop() {
        super.onStop()
        isQrScannerOpen = false
        isStartScreenOpen = false
        bleManager.stop()
    }
    override fun hasSensorError(): Boolean =
        snapshotState.connectionState == SibionicsBleManager.Phase.ERROR.name
}
internal class SibionicsPluginComposeContent(
    private val title: String,
    private val plugin: SibionicsPlugin,
) : ComposablePluginContent {
    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?,
    ) {
        val readings = remember(title) { BgSourceComposeContent(title = title) }
        readings.Render(
            setToolbarConfig = setToolbarConfig,
            onNavigateBack = onNavigateBack,
            onSettings = {
                plugin.openStatusScreen()
            },
        )
    }
}
@Composable
internal fun SibionicsSettingsComposeContent(
    plugin: SibionicsPlugin,
    modifier: Modifier = Modifier,
) {
    if (plugin.isQrScannerOpen) {
        AnytimeQrScannerView(
            onScanned = { code -> plugin.onQrScanned(code) },
            onClose = { plugin.closeQrScanner() },
            modifier = modifier.fillMaxSize(),
        )
        return
    }
    if (plugin.isStartScreenOpen) {
        SibionicsStartSensorScreen(
            plugin = plugin,
            onCancel = { plugin.closeStartScreen() },
            modifier = modifier,
        )
        return
    }
    val snap = plugin.snapshotState
    val tick = plugin.uiTick
    val context = LocalContext.current
    var calibrationText by rememberSaveable { mutableStateOf("") }
    var confirmReset by remember { mutableStateOf(false) }
    val logText = remember(tick) { plugin.getConnectionLogText() }
    val isLinkActive = snap.connectionState != SibionicsBleManager.Phase.IDLE.name &&
        snap.connectionState != SibionicsBleManager.Phase.ERROR.name
    val isConnected = snap.connectionState in listOf(
        SibionicsBleManager.Phase.STREAMING.name,
        SibionicsBleManager.Phase.REQUESTING_DATA.name,
        SibionicsBleManager.Phase.AUTHENTICATING.name,
        SibionicsBleManager.Phase.ACTIVATING.name,
        SibionicsBleManager.Phase.SYNCING_TIME.name,
    )
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(AapsSpacing.large),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium),
    ) {
        item {
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(
                    modifier = Modifier.padding(AapsSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = snap.deviceName.ifBlank { snap.activeSensorId.ifBlank { "Nenhum sensor Sibionics" } },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "Estado: ${snap.connectionState}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = snap.variant.displayName,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                    ) {
                        Button(
                            onClick = {
                                if (snap.isDiscoveryScanning) plugin.stopDiscoveryScan()
                                else plugin.startDiscoveryScan()
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.BluetoothSearching, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (snap.isDiscoveryScanning) "Parar Busca" else "Buscar BLE")
                        }
                        OutlinedButton(
                            onClick = { plugin.openStartScreen() },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Novo Sensor / QR")
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                    ) {
                        OutlinedButton(
                            onClick = { plugin.triggerReconnect() },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reconectar")
                        }
                        Button(
                            onClick = {
                                confirmReset = false
                                plugin.triggerDisconnect()
                            },
                            enabled = isLinkActive,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.BluetoothDisabled, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Desconectar")
                        }
                    }
                }
            }
        }
        if (snap.isDiscoveryScanning || snap.discoveredDevices.isNotEmpty()) {
            item {
                OutlinedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(AapsSpacing.large),
                        verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                    ) {
                        Text(
                            text = if (snap.isDiscoveryScanning) "Buscando sensores Sibionics..."
                            else "Sensores encontrados (${snap.discoveredDevices.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        snap.discoveredDevices.forEach { dev ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "${dev.name} • ${dev.address} (${dev.rssi} dBm)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Button(
                                            onClick = { plugin.connectDiscoveredDevice(dev, withoutWarmup = true) },
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Text("Conectar (sem aquecer)", fontSize = 12.sp)
                                        }
                                        OutlinedButton(
                                            onClick = { plugin.connectDiscoveredDevice(dev, withoutWarmup = false) },
                                        ) {
                                            Text("Iniciar Novo", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(
                    modifier = Modifier.padding(AapsSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                ) {
                    Text(
                        text = "Telemetria e Sessão",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    HorizontalDivider()
                    SibionicsRow("ID / Serial", snap.activeSensorId.ifBlank { "--" })
                    SibionicsRow("Última Glicose", snap.lastGlucoseMgdl?.let { "${it.toInt()} mg/dL" } ?: "--")
                    val configuration = LocalConfiguration.current
                    val dateFormat = remember(configuration) {
                        SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault())
                    }
                    SibionicsRow(
                        "Horário",
                        if (snap.lastTimestampMs > 0L) dateFormat.format(Date(snap.lastTimestampMs)) else "--",
                    )
                    SibionicsRow("Aquecimento", if (snap.isWarmup) "Em aquecimento (60m)" else "Concluído")
                    SibionicsRow(
                        "Vida Útil",
                        if (snap.sensorAgeHours >= 0L) "${snap.sensorAgeHours}h usadas • ${snap.remainingHours}h restantes" else "--",
                    )
                    SibionicsRow(
                        "Bateria Transmissor",
                        snap.batteryPercent?.let { pct ->
                            if (snap.batteryIsEstimated) "$pct% (estimada)" else "$pct%"
                        } ?: "--",
                    )
                    SibionicsRow("Sensibilidade QR", String.format(Locale.US, "%.2f", snap.sensitivity))
                    snap.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                        SibionicsRow("Aviso", err, isError = true)
                    }
                }
            }
        }
        item {
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(
                    modifier = Modifier.padding(AapsSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                ) {
                    Text(
                        text = "Calibração e Manutenção",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = calibrationText,
                            onValueChange = { calibrationText = it.filter { ch -> ch.isDigit() }.take(3) },
                            label = { Text("Ponta de dedo (mg/dL)") },
                            singleLine = true,
                            enabled = isConnected,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = {
                                val mgdl = calibrationText.toIntOrNull()
                                if (mgdl != null && mgdl in 20..600) {
                                    plugin.triggerCalibrate(mgdl)
                                    calibrationText = ""
                                }
                            },
                            enabled = isConnected && (calibrationText.toIntOrNull() ?: 0) in 20..600,
                        ) {
                            Text("Calibrar")
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                        verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                    ) {
                        OutlinedButton(
                            onClick = { plugin.triggerBackfill() },
                            enabled = isConnected,
                        ) {
                            Text("Puxar Histórico")
                        }
                        if (!confirmReset) {
                            OutlinedButton(
                                onClick = { confirmReset = true },
                                enabled = isConnected,
                            ) {
                                Text("Resetar Sessão")
                            }
                        } else {
                            Button(
                                onClick = {
                                    plugin.triggerResetSession()
                                    confirmReset = false
                                },
                                enabled = isConnected,
                            ) {
                                Text("Confirmar Reset")
                            }
                            OutlinedButton(onClick = { confirmReset = false }) {
                                Text("Cancelar")
                            }
                        }
                    }
                }
            }
        }
        item {
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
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
                            text = "Registro BLE",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Row {
                            TextButton(
                                onClick = {
                                    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cb?.setPrimaryClip(ClipData.newPlainText("Sibionics BLE Log", logText))
                                    Toast.makeText(context, "Log copiado", Toast.LENGTH_SHORT).show()
                                }
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null)
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Copiar")
                            }
                            IconButton(onClick = { plugin.clearConnectionLog() }) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Limpar")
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
@Composable
private fun SibionicsStartSensorScreen(
    plugin: SibionicsPlugin,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var chosenVariant by remember { mutableStateOf(plugin.selectedVariant) }
    var qrInput by rememberSaveable { mutableStateOf(plugin.savedQrCode()) }
    var sensorInput by rememberSaveable { mutableStateOf(plugin.savedSensorId()) }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(AapsSpacing.large),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium),
    ) {
        item {
            Text(
                text = "1. Escanear QR Code da Caixa / Aplicador",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Button(
                onClick = { plugin.openQrScanner() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Ler QR Code Sibionics (Câmera ou Foto)")
            }
            plugin.lastQrPreviewMessage?.let { msg ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
        item {
            Text(
                text = "2. Escolha o modelo Sibionics",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        items(SibionicsConstants.Variant.entries) { variant ->
            val selected = chosenVariant == variant
            OutlinedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        chosenVariant = variant
                        plugin.selectVariant(variant)
                    },
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                    else MaterialTheme.colorScheme.surface,
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = variant.displayName, fontWeight = FontWeight.Bold)
                        Text(
                            text = variant.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (selected) {
                        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        item {
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                Column(
                    modifier = Modifier.padding(AapsSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium),
                ) {
                    OutlinedTextField(
                        value = qrInput,
                        onValueChange = { qrInput = it },
                        label = { Text("Código QR GS1 (0697283164...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = sensorInput,
                        onValueChange = { sensorInput = it.uppercase(Locale.US) },
                        label = { Text("MAC Bluetooth ou Serial (opcional se leu QR)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                    ) {
                        OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) {
                            Text("Cancelar")
                        }
                        Button(
                            onClick = { plugin.startNewSensor(sensorInput, qrInput, chosenVariant) },
                            modifier = Modifier.weight(1.4f),
                        ) {
                            Text("Iniciar e Conectar")
                        }
                    }
                }
            }
        }
    }
}
@Composable
private fun SibionicsRow(label: String, value: String, isError: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}