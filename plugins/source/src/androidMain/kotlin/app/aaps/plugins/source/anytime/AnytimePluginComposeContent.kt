package app.aaps.plugins.source.anytime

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
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as composeStringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.plugins.source.compose.AnytimeQrScannerView
import app.aaps.plugins.source.compose.BgSourceComposeContent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// 1. Tela Principal do Plugin: Exibe APENAS a tela de Leituras
internal class AnytimePluginComposeContent(
    private val title: String,
    private val plugin: AnytimePlugin,
) : ComposablePluginContent {

    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?,
    ) {
        val context = LocalContext.current
        val readings = remember(title) { BgSourceComposeContent(title = title) }
        readings.Render(
            setToolbarConfig = setToolbarConfig,
            onNavigateBack = onNavigateBack,
            onSettings = {
                context.startActivity(
                    android.content.Intent(context, AnytimeStatusActivity::class.java)
                )
            },
        )
    }
}

// 2. Tela de Status / Configurações aberta pela AnytimeStatusActivity
@Composable
internal fun AnytimeSettingsComposeContent(
    plugin: AnytimePlugin,
    modifier: Modifier = Modifier,
) {
    if (plugin.isQrScannerOpen) {
        AnytimeBackHandler(onBack = { plugin.closeQrScanner() })
        AnytimeQrScannerView(
            onScanned = { code -> plugin.onQrScanned(code) },
            onClose = { plugin.closeQrScanner() },
            modifier = modifier.fillMaxSize(),
        )
        return
    }

    if (plugin.isStartScreenOpen) {
        AnytimeBackHandler(onBack = { plugin.closeStartScreen() })
        AnytimeStartSensorScreen(
            plugin = plugin,
            onCancel = { plugin.closeStartScreen() },
            modifier = modifier,
        )
        return
    }

    AnytimeStatusTab(plugin = plugin, modifier = modifier)
}

@Composable
private fun AnytimeStatusTab(
    plugin: AnytimePlugin,
    modifier: Modifier = Modifier,
) {
    val snap = plugin.snapshotState
    val currentTick = plugin.uiTick
    val context = LocalContext.current
    var calibrationText by rememberSaveable { mutableStateOf("") }
    var showConfirmReset by remember { mutableStateOf(false) }
    val logText = remember(currentTick) { plugin.getConnectionLogText() }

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
                                text = if (snap.activeSensorId.isBlank()) {
                                    "Nenhum sensor iniciado"
                                } else {
                                    snap.deviceName.ifBlank { snap.activeSensorId }
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "Modelo: ${plugin.selectedModel.title} • Estado: ${snap.connectionState}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                text = snap.family.displayName,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                    ) {
                        Button(
                            onClick = { plugin.connectWithoutWarmup() },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Bluetooth, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Conectar (sem aquecer)")
                        }

                        OutlinedButton(
                            onClick = { plugin.triggerReconnect() },
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Reconectar")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                    ) {
                        OutlinedButton(
                            onClick = { plugin.openStartScreen() },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Novo Sensor / QR")
                        }
                        OutlinedButton(
                            onClick = {
                                if (snap.isDiscoveryScanning) {
                                    plugin.stopDiscoveryScan()
                                } else {
                                    plugin.startDiscoveryScan()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.BluetoothSearching, contentDescription = null)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (snap.isDiscoveryScanning) "Parar Busca" else "Buscar Bluetooth")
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
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (snap.isDiscoveryScanning) {
                                    "Sensores encontrados (buscando...)"
                                } else {
                                    "Sensores encontrados (${snap.discoveredDevices.size})"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (snap.isDiscoveryScanning) {
                                TextButton(onClick = { plugin.stopDiscoveryScan() }) {
                                    Text("Parar")
                                }
                            }
                        }
                        if (snap.discoveredDevices.isEmpty()) {
                            Text(
                                text = "Procurando transmissores Anytime por perto...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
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
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = dev.name,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                                Text(
                                                    text = "${dev.address} • ${dev.family.displayName} • ${dev.rssi} dBm",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Button(
                                                onClick = { plugin.connectDiscoveredDevice(dev, skipWarmup = true) },
                                                modifier = Modifier.weight(1f),
                                            ) {
                                                Text("Conectar (sem aquecer)", fontSize = 12.sp)
                                            }
                                            OutlinedButton(
                                                onClick = { plugin.connectDiscoveredDevice(dev, skipWarmup = false) },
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
                        text = "Estado da Sessão",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    HorizontalDivider()
                    StatusRow(
                        label = "ID do Sensor",
                        value = snap.activeSensorId.ifBlank { "--" },
                    )
                    StatusRow(
                        label = "Última Glicose",
                        value = snap.lastGlucoseMgdl?.let { "${it.toInt()} mg/dL" } ?: "--",
                    )
                    StatusRow(
                        label = "Horário da Leitura",
                        value = formatTimestamp(snap.lastTimestampMs),
                    )
                    StatusRow(
                        label = "Aquecimento",
                        value = if (snap.isWarmup) "Em aquecimento" else "Concluído",
                    )
                    StatusRow(
                        label = "Idade / Restante",
                        value = if (snap.sensorAgeHours >= 0L) {
                            "${snap.sensorAgeHours}h usadas • ${snap.remainingHours.coerceAtLeast(0L)}h restantes"
                        } else {
                            "--"
                        },
                    )
                    StatusRow(
                        label = "Bateria",
                        value = buildString {
                            snap.batteryPercent?.let { append("$it%") }
                            snap.batteryVolts?.let {
                                if (isNotEmpty()) append(" • ")
                                append(String.format(Locale.US, "%.2f V", it))
                            }
                            if (isEmpty()) append("--")
                        },
                    )
                    val errorMsg = snap.lastError
                    if (!errorMsg.isNullOrBlank()) {
                        StatusRow(
                            label = "Último Aviso",
                            value = errorMsg,
                            isError = true,
                        )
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
                        text = "Calibração e Histórico",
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
                            enabled = (calibrationText.toIntOrNull() ?: 0) in 20..600,
                        ) {
                            Text("Calibrar")
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                        verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                    ) {
                        OutlinedButton(onClick = { plugin.triggerHistoryBackfill() }) {
                            Text("Puxar Histórico")
                        }
                        if (!showConfirmReset) {
                            OutlinedButton(onClick = { showConfirmReset = true }) {
                                Text("Resetar Sessão")
                            }
                        } else {
                            Button(
                                onClick = {
                                    plugin.triggerResetSession()
                                    showConfirmReset = false
                                }
                            ) {
                                Text("Confirmar Reset")
                            }
                            OutlinedButton(onClick = { showConfirmReset = false }) {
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
                            text = "Registro de ligação (BLE)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    clipboard?.setPrimaryClip(ClipData.newPlainText("Anytime BLE Log", logText))
                                    Toast.makeText(context, "Registro copiado", Toast.LENGTH_SHORT).show()
                                }
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                                Text("Copiar")
                            }
                            IconButton(onClick = { plugin.clearConnectionLog() }) {
                                Icon(Icons.Filled.DeleteOutline, contentDescription = "Limpar registro")
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 110.dp, max = 240.dp)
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
private fun AnytimeStartSensorScreen(
    plugin: AnytimePlugin,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snap = plugin.snapshotState
    var selectedModel by remember { mutableStateOf(plugin.selectedModel) }
    var sensorIdInput by rememberSaveable {
        mutableStateOf(plugin.savedSensorId().ifBlank { plugin.snapshotState.activeSensorId })
    }
    var qrOrCodeInput by rememberSaveable { mutableStateOf(plugin.savedQrCode()) }
    val latestSavedQr = plugin.savedQrCode()
    LaunchedEffect(latestSavedQr) {
        if (latestSavedQr.isNotBlank() && latestSavedQr != qrOrCodeInput) {
            qrOrCodeInput = latestSavedQr
        }
    }
    val latestSavedSensor = plugin.savedSensorId()
    LaunchedEffect(latestSavedSensor) {
        if (latestSavedSensor.isNotBlank() && sensorIdInput.isBlank()) {
            sensorIdInput = latestSavedSensor
        }
    }
    val parsedPreview = remember(qrOrCodeInput) { AnytimeQr.parse(qrOrCodeInput) }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(AapsSpacing.large),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium),
    ) {
        item {
            Text(
                text = "1. Buscar transmissor por Bluetooth (sem digitar)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Button(
                onClick = {
                    if (snap.isDiscoveryScanning) plugin.stopDiscoveryScan() else plugin.startDiscoveryScan()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.AutoMirrored.Filled.BluetoothSearching, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (snap.isDiscoveryScanning) "Parar Busca Bluetooth" else "Buscar Transmissores Próximos")
            }
        }
        if (snap.discoveredDevices.isNotEmpty()) {
            items(snap.discoveredDevices) { dev ->
                OutlinedCard(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "${dev.name} (${dev.family.displayName})",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "MAC: ${dev.address} • Sinal: ${dev.rssi} dBm",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { plugin.connectDiscoveredDevice(dev, skipWarmup = true) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Conectar (sem aquecer)", fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = { plugin.connectDiscoveredDevice(dev, skipWarmup = false) },
                            ) {
                                Text("Novo Sensor", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
        item {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "2. Escolha o modelo do sensor",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Toque no modelo correspondente ao seu transmissor/sensor Anytime.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        items(AnytimeSensorModelOption.entries) { model ->
            val isSelected = selectedModel == model
            OutlinedCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        selectedModel = model
                        plugin.selectModel(model)
                    },
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(
                    width = if (isSelected) 2.dp else 1.dp,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                ),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = model.title,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        )
                        Text(
                            text = model.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
        item {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "3. QR Code ou Código de Calibração (opcional)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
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
                    Button(
                        onClick = { plugin.openQrScanner() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.QrCodeScanner, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Ler QR Code (Câmera ou Foto)")
                    }
                    OutlinedTextField(
                        value = qrOrCodeInput,
                        onValueChange = { qrOrCodeInput = it.uppercase(Locale.US) },
                        label = { Text("QR Code ou código de 7 dígitos (opcional no CT5)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val statusMessage = plugin.lastQrStatusMessage
                    if (parsedPreview != null) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "QR reconhecido • Formato ${parsedPreview.format.name} • K=${parsedPreview.k} / R=${parsedPreview.r} • Vida útil: ${parsedPreview.lifeTime} dias",
                                modifier = Modifier.padding(10.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    } else if (!statusMessage.isNullOrBlank()) {
                        Text(
                            text = statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    OutlinedTextField(
                        value = sensorIdInput,
                        onValueChange = { sensorIdInput = it.uppercase(Locale.US) },
                        label = { Text("Nome BLE ou MAC do Transmissor (opcional se usou busca)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
                    ) {
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(composeStringResource(android.R.string.cancel))
                        }
                        Button(
                            onClick = {
                                plugin.startNewSensor(
                                    sensorInput = sensorIdInput,
                                    qrOrManualCode = qrOrCodeInput,
                                    model = selectedModel,
                                )
                            },
                            modifier = Modifier.weight(1.4f),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.BluetoothSearching, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Iniciar e Conectar")
                        }
                    }
                }
            }
        }
    }
}
@Composable
private fun StatusRow(
    label: String,
    value: String,
    isError: Boolean = false,
) {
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
@Composable
private fun AnytimeBackHandler(onBack: () -> Unit) {
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = true,
        onBackCompleted = onBack,
    )
}
private fun formatTimestamp(timestampMs: Long): String {
    if (timestampMs <= 0L) return "--"
    return SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))
}