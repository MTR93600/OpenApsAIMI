package app.aaps.plugins.source.sibionics

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

data class SibionicsDiscoveredDevice(
    val name: String,
    val address: String,
    val rssi: Int,
    val canonicalId: String,
)

data class SibionicsDriverSnapshot(
    val activeSensorId: String = "",
    val deviceName: String = "",
    val macAddress: String = "",
    val variant: SibionicsConstants.Variant = SibionicsConstants.Variant.SB2_SPLIT,
    val connectionState: String = "IDLE",
    val lastGlucoseMgdl: Float? = null,
    val lastTimestampMs: Long = 0L,
    val lastIndex: Int = 0,
    val isWarmup: Boolean = false,
    val sensorAgeHours: Long = -1L,
    val remainingHours: Long = -1L,
    val sensitivity: Float = 1.27f,
    val batteryPercent: Int? = null,
    val batteryIsEstimated: Boolean = false,
    val lastError: String? = null,
    val isDiscoveryScanning: Boolean = false,
    val discoveredDevices: List<SibionicsDiscoveredDevice> = emptyList(),
)

@SuppressLint("MissingPermission")
class SibionicsBleManager(
    private val context: Context,
    private val logger: AAPSLogger,
    private val persistenceLayer: PersistenceLayer,
    private val rxBus: RxBus,
    private val onStateChanged: (SibionicsDriverSnapshot) -> Unit,
) {
    enum class Phase {
        IDLE,
        SCANNING,
        CONNECTING,
        DISCOVERING,
        AUTHENTICATING,
        ACTIVATING,
        SYNCING_TIME,
        REQUESTING_DATA,
        STREAMING,
        ERROR,
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val registry = SibionicsRegistry(appContext)
    private val engine = SibionicsAlgorithmEngine()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var bluetoothGatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null

    private var isScanning = false
    private var isDiscoveryScanning = false
    private var skipWarmup = false

    private val writeQueue = ArrayDeque<ByteArray>()
    private var writeInFlight = false

    private val discoveredMap = LinkedHashMap<String, SibionicsDiscoveredDevice>()
    private val connectionLog = ArrayDeque<String>(160)
    private val recentReadings = ArrayDeque<Pair<Long, Double>>(12)
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private var phase: Phase = Phase.IDLE
    private var activeSensorId: String = ""
    private var activeDeviceName: String = ""
    private var activeMacAddress: String = ""
    private var activeVariant: SibionicsConstants.Variant = SibionicsConstants.Variant.SB2_SPLIT
    private var protocolMode: SibionicsConstants.ProtocolMode = SibionicsConstants.ProtocolMode.UNKNOWN
    private var authFallbackQueue: ArrayDeque<SibionicsConstants.Variant> = ArrayDeque()

    private var lastGlucoseMgdl: Float? = null
    private var lastTimestampMs: Long = 0L
    private var lastIndex: Int = 0
    private var batteryPercent: Int? = null
    private var lastError: String? = null
    private val reconnectRunnable = Runnable {
        if (phase != Phase.IDLE) {
            connectOrScanInternal()
        }
    }

    private val discoveryTimeoutRunnable = Runnable {
        if (isDiscoveryScanning) {
            logEvent("Busca Bluetooth finalizada (${discoveredMap.size} sensor(es))")
            stopDiscoveryScan()
        }
    }

    private val writeWatchdogRunnable = Runnable {
        if (writeInFlight) {
            writeInFlight = false
            drainWriteQueue()
        }
    }

    private val authTimeoutRunnable = Runnable {
        if (phase == Phase.AUTHENTICATING) {
            tryNextAuthVariant("timeout de autenticação")
        }
    }

    private val chinesePollRunnable = Runnable {
        if (phase == Phase.STREAMING && protocolMode == SibionicsConstants.ProtocolMode.CHINESE) {
            sendChineseRequest()
            scheduleChinesePoll()
        }
    }

    private val settlePriorityRunnable = Runnable {
        if (phase == Phase.STREAMING || phase == Phase.REQUESTING_DATA || phase == Phase.AUTHENTICATING) {
            runCatching {
                bluetoothGatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
            }
            logEvent("Prioridade BLE ajustada para BALANCED (evita status 147)")
        }
    }

    private fun logEvent(msg: String) {
        val line = "${timeFmt.format(Date())} $msg"
        synchronized(connectionLog) {
            if (connectionLog.size >= 160) connectionLog.removeFirst()
            connectionLog.addLast(line)
        }
        emitSnapshot()
    }

    fun getConnectionLogText(): String = synchronized(connectionLog) {
        if (connectionLog.isEmpty()) "Nenhum evento BLE registrado ainda."
        else connectionLog.joinToString("\n")
    }

    fun clearConnectionLog() {
        synchronized(connectionLog) { connectionLog.clear() }
        emitSnapshot()
    }

    fun snapshot(): SibionicsDriverSnapshot {
        val id = activeSensorId
        val startMs = if (id.isNotEmpty()) registry.getSensorStartMs(id) else 0L
        val now = System.currentTimeMillis()
        val ageHours = if (startMs > 0L && now >= startMs) (now - startMs) / 3_600_000L else -1L
        val maxHours = activeVariant.extendedDays * 24L
        val remHours = if (ageHours >= 0L) (maxHours - ageHours).coerceAtLeast(0L) else -1L
        val isWarmup = !skipWarmup && startMs > 0L && (now - startMs) < SibionicsConstants.WARMUP_MS
        val sens = if (id.isNotEmpty()) registry.getSensitivity(id) else 1.27f

        // Usa bateria BLE real (0x2A19) se disponível, ou estima pela vida útil do transmissor (~200 dias)
        val effectiveBattery = batteryPercent ?: if (lastIndex > 0) {
            (100 - ((lastIndex / 288_000f) * 100f).toInt()).coerceIn(5, 100)
        } else {
            null
        }
        val isEst = batteryPercent == null && effectiveBattery != null

        return SibionicsDriverSnapshot(
            activeSensorId = id,
            deviceName = activeDeviceName,
            macAddress = activeMacAddress,
            variant = activeVariant,
            connectionState = phase.name,
            lastGlucoseMgdl = lastGlucoseMgdl,
            lastTimestampMs = lastTimestampMs,
            lastIndex = lastIndex,
            isWarmup = isWarmup,
            sensorAgeHours = ageHours,
            remainingHours = remHours,
            sensitivity = sens,
            batteryPercent = effectiveBattery,
            batteryIsEstimated = isEst,
            lastError = lastError,
            isDiscoveryScanning = isDiscoveryScanning,
            discoveredDevices = discoveredMap.values.toList(),
        )
    }

    fun startDiscoveryScan() {
        val adapter = bluetoothAdapter() ?: return
        if (!adapter.isEnabled) {
            logEvent("Não foi possível buscar: Bluetooth desligado")
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: return
        stopScanInternal()
        if (isDiscoveryScanning) runCatching { scanner.stopScan(discoveryScanCallback) }
        discoveredMap.clear()
        isDiscoveryScanning = true
        logEvent("Iniciando busca por sensores Sibionics (15s)...")
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching { scanner.startScan(null, settings, discoveryScanCallback) }
        mainHandler.removeCallbacks(discoveryTimeoutRunnable)
        mainHandler.postDelayed(discoveryTimeoutRunnable, 15_000L)
        emitSnapshot()
    }

    fun stopDiscoveryScan() {
        if (!isDiscoveryScanning) return
        isDiscoveryScanning = false
        mainHandler.removeCallbacks(discoveryTimeoutRunnable)
        runCatching { bluetoothAdapter()?.bluetoothLeScanner?.stopScan(discoveryScanCallback) }
        emitSnapshot()
    }

    fun start(
        sensorInput: String?,
        qrCode: String? = null,
        variant: SibionicsConstants.Variant? = null,
        withoutWarmup: Boolean = false,
    ) {
        stopDiscoveryScan()
        mainHandler.removeCallbacks(reconnectRunnable)
        skipWarmup = withoutWarmup

        val parsedQr = SibionicsProtocol.parseQrCode(qrCode)
        val cleanInput = SibionicsConstants.canonicalSensorId(sensorInput)
        val resolvedId = when {
            cleanInput.isNotEmpty() -> cleanInput
            parsedQr != null && parsedQr.serial.isNotEmpty() -> parsedQr.serial
            else -> registry.activeSensorId()
        }

        if (resolvedId.isNotEmpty()) {
            activeSensorId = resolvedId
            registry.setActiveSensorId(resolvedId)

            val mac = parsedQr?.macAddress
                ?: SibionicsConstants.macFromCanonicalId(resolvedId)
                ?: registry.getMacAddress(resolvedId)
            if (mac.isNotBlank()) {
                activeMacAddress = mac
                registry.setMacAddress(resolvedId, mac)
            }

            val chosenVariant = variant
                ?: parsedQr?.suggestedVariant
                ?: registry.getVariant(resolvedId)
            activeVariant = chosenVariant
            registry.setVariant(resolvedId, chosenVariant)
            protocolMode = if (chosenVariant.usesChineseFraming) {
                SibionicsConstants.ProtocolMode.CHINESE
            } else {
                SibionicsConstants.ProtocolMode.V120
            }

            if (!qrCode.isNullOrBlank()) {
                registry.setQrCode(resolvedId, qrCode)
            }
            val sens = parsedQr?.decodedSensitivity ?: registry.getSensitivity(resolvedId)
            registry.setSensitivity(resolvedId, sens)

            activeDeviceName = registry.getDeviceName(resolvedId)
            lastIndex = registry.getLastIndex(resolvedId)

            val now = System.currentTimeMillis()
            if (withoutWarmup) {
                val existingStart = registry.getSensorStartMs(resolvedId)
                if (existingStart <= 0L || (now - existingStart) < SibionicsConstants.WARMUP_MS) {
                    registry.setSensorStartMs(resolvedId, now - SibionicsConstants.WARMUP_MS - 60_000L)
                }
            } else if (registry.getSensorStartMs(resolvedId) <= 0L) {
                registry.setSensorStartMs(resolvedId, now)
            }

            engine.configure(chosenVariant, sens)
            registry.getCalibrations(resolvedId).forEach { cal ->
                engine.applyCalibration(cal.glucoseMgdl, null)
            }
        }

        logEvent("Iniciando conexão Sibionics (${activeSensorId.ifBlank { "busca automática" }} • ${activeVariant.displayName})")
        connectOrScanInternal()
    }
    fun stop() {
        stopDiscoveryScan()
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.removeCallbacks(authTimeoutRunnable)
        mainHandler.removeCallbacks(chinesePollRunnable)
        mainHandler.removeCallbacks(settlePriorityRunnable)
        stopScanInternal()
        closeGattInternal()
        phase = Phase.IDLE
        logEvent("Driver Sibionics parado")
    }

    fun reconnect() {
        stopDiscoveryScan()
        mainHandler.removeCallbacks(reconnectRunnable)
        stopScanInternal()
        closeGattInternal()
        logEvent("Reconexão manual solicitada")
        connectOrScanInternal()
    }

    fun calibrate(glucoseMgdl: Int) {
        if (glucoseMgdl !in 20..600) return
        engine.applyCalibration(glucoseMgdl, lastGlucoseMgdl)
        if (activeSensorId.isNotEmpty()) {
            registry.addCalibration(
                activeSensorId,
                SibionicsCalibrationPoint(glucoseMgdl, System.currentTimeMillis(), lastIndex),
            )
        }
        logEvent("Calibração aplicada: $glucoseMgdl mg/dL (idx=$lastIndex)")
        emitSnapshot()
    }

    fun triggerBackfill() {
        if (writeChar == null) {
            logEvent("Histórico indisponível: sensor desconectado")
            return
        }
        val fromIdx = (lastIndex - 60).coerceAtLeast(1)
        logEvent("Solicitando histórico a partir do índice #$fromIdx...")
        if (protocolMode == SibionicsConstants.ProtocolMode.CHINESE) {
            enqueueWrite(SibionicsProtocol.buildChineseDataRequest(fromIdx, SibionicsConstants.macBytes(activeMacAddress)))
        } else {
            enqueueWrite(SibionicsProtocol.buildDataRequestPacket(fromIdx))
        }
    }

    fun resetSession() {
        skipWarmup = false
        lastIndex = 0
        lastGlucoseMgdl = null
        synchronized(recentReadings) { recentReadings.clear() }
        engine.reset()
        if (activeSensorId.isNotEmpty()) {
            registry.resetSensorSession(activeSensorId)
            registry.setSensorStartMs(activeSensorId, System.currentTimeMillis())
        }
        logEvent("Sessão Sibionics resetada")
        emitSnapshot()
    }

    private fun bluetoothAdapter(): BluetoothAdapter? =
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun connectOrScanInternal() {
        val adapter = bluetoothAdapter()
        if (adapter == null || !adapter.isEnabled) {
            phase = Phase.ERROR
            lastError = "Bluetooth desativado"
            logEvent("Bluetooth desativado")
            return
        }
        startScanInternal(adapter)
    }

    private fun startScanInternal(adapter: BluetoothAdapter) {
        if (isScanning) return
        val scanner = adapter.bluetoothLeScanner ?: return
        isScanning = true
        phase = Phase.SCANNING
        logEvent("Escaneando BLE pelo transmissor Sibionics...")
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching { scanner.startScan(null, settings, scanCallback) }
    }

    private fun stopScanInternal() {
        if (!isScanning) return
        isScanning = false
        runCatching { bluetoothAdapter()?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    private val discoveryScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val name = (result.scanRecord?.deviceName ?: device.name)?.trim().orEmpty()
            val addr = device.address ?: return
            val hasService = result.scanRecord?.serviceUuids?.any { it.uuid == SibionicsConstants.SERVICE_UUID } == true
            if (!hasService && !SibionicsConstants.isSibionicsBleDevice(name)) return

            val canonical = SibionicsConstants.canonicalSensorId(addr)
            val item = SibionicsDiscoveredDevice(
                name = name.ifBlank { "Sibionics ($addr)" },
                address = addr,
                rssi = result.rssi,
                canonicalId = canonical,
            )
            val isNew = !discoveredMap.containsKey(addr)
            discoveredMap[addr] = item
            if (isNew) {
                logEvent("Encontrado: ${item.name} ($addr • ${item.rssi} dBm)")
            } else {
                emitSnapshot()
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val name = (result.scanRecord?.deviceName ?: device.name)?.trim().orEmpty()
            val addr = device.address ?: return
            val hasService = result.scanRecord?.serviceUuids?.any { it.uuid == SibionicsConstants.SERVICE_UUID } == true

            val matchesTarget = when {
                activeMacAddress.isNotBlank() -> activeMacAddress.equals(addr, ignoreCase = true)
                activeSensorId.isNotBlank() -> SibionicsConstants.canonicalSensorId(addr) == activeSensorId ||
                    SibionicsConstants.normalizeBleName(name).contains(SibionicsConstants.normalizeBleName(activeSensorId))
                else -> hasService || SibionicsConstants.isSibionicsBleDevice(name)
            }
            if (!matchesTarget) return

            logEvent("Sensor Sibionics encontrado: ${name.ifBlank { addr }} ($addr)")
            stopScanInternal()
            activeDeviceName = name.ifBlank { activeDeviceName }
            activeMacAddress = addr
            if (activeSensorId.isBlank()) {
                activeSensorId = SibionicsConstants.canonicalSensorId(addr)
                registry.setActiveSensorId(activeSensorId)
            }
            if (activeSensorId.isNotBlank()) {
                registry.setMacAddress(activeSensorId, addr)
                if (name.isNotBlank()) registry.setDeviceName(activeSensorId, name)
            }
            SibionicsConstants.Variant.resolveFromBleName(name)?.let { detected ->
                activeVariant = detected
                if (activeSensorId.isNotEmpty()) registry.setVariant(activeSensorId, detected)
            }
            openGatt(device)
        }
    }

    private fun openGatt(device: BluetoothDevice) {
        closeGattInternal()
        phase = Phase.CONNECTING
        logEvent("Conectando GATT a ${device.address}...")
        bluetoothGatt = device.connectGatt(appContext, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun closeGattInternal() {
        mainHandler.removeCallbacks(writeWatchdogRunnable)
        mainHandler.removeCallbacks(authTimeoutRunnable)
        mainHandler.removeCallbacks(chinesePollRunnable)
        mainHandler.removeCallbacks(settlePriorityRunnable)
        writeQueue.clear()
        writeInFlight = false
        writeChar = null
        notifyChar = null
        bluetoothGatt?.let { g ->
            runCatching { g.disconnect() }
            runCatching { g.close() }
        }
        bluetoothGatt = null
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (gatt !== bluetoothGatt) return
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    phase = Phase.DISCOVERING
                    logEvent("GATT conectado (status=$status) — negociando prioridade e serviços")
                    runCatching { gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                    mainHandler.removeCallbacks(settlePriorityRunnable)
                    mainHandler.postDelayed(settlePriorityRunnable, 2_500L)
                    mainHandler.postDelayed({ runCatching { gatt.discoverServices() } }, 250L)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    logEvent("GATT desconectado (status=$status)")
                    closeGattInternal()
                    if (phase != Phase.IDLE) {
                        phase = Phase.CONNECTING
                        emitSnapshot()
                        mainHandler.removeCallbacks(reconnectRunnable)
                        mainHandler.postDelayed(reconnectRunnable, 1_500L)
                    }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (gatt !== bluetoothGatt || status != BluetoothGatt.GATT_SUCCESS) {
                logEvent("Falha na descoberta de serviços (status=$status)")
                return
            }
            val svc = gatt.getService(SibionicsConstants.SERVICE_UUID)
            val nChar = svc?.getCharacteristic(SibionicsConstants.CHAR_NOTIFY_UUID)
            val wChar = svc?.getCharacteristic(SibionicsConstants.CHAR_WRITE_UUID)
            if (svc == null || wChar == null || nChar == null) {
                phase = Phase.ERROR
                lastError = "Serviço BLE FF30/FF31/FF32 não encontrado"
                logEvent("Erro: características Sibionics FF31/FF32 não encontradas")
                return
            }
            notifyChar = nChar
            writeChar = wChar
            phase = Phase.AUTHENTICATING
            logEvent("Serviço FF30 vinculado (Notify=FF31, Write=FF32) — ativando notificações")
            enableNotifications(gatt, nChar)

            // Tenta ler nível de bateria padrão BLE (0x180F / 0x2A19) se exposto pelo transmissor
            val batChar = gatt.getService(SibionicsConstants.BATTERY_SERVICE_UUID)
                ?.getCharacteristic(SibionicsConstants.BATTERY_LEVEL_UUID)
            if (batChar != null) {
                mainHandler.postDelayed({ runCatching { gatt.readCharacteristic(batChar) } }, 800L)
            }
        }
        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (gatt !== bluetoothGatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                startProtocolHandshake()
            } else {
                logEvent("Falha ao habilitar CCCD (status=$status)")
            }
        }
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (gatt === bluetoothGatt && status == BluetoothGatt.GATT_SUCCESS &&
                characteristic.uuid == SibionicsConstants.BATTERY_LEVEL_UUID
            ) {
                @Suppress("DEPRECATION")
                handleBatteryBytes(characteristic.value)
            }
        }
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            if (gatt === bluetoothGatt && status == BluetoothGatt.GATT_SUCCESS &&
                characteristic.uuid == SibionicsConstants.BATTERY_LEVEL_UUID
            ) {
                handleBatteryBytes(value)
            }
        }
        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (gatt !== bluetoothGatt) return
            mainHandler.removeCallbacks(writeWatchdogRunnable)
            writeInFlight = false
            drainWriteQueue()
        }
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (gatt !== bluetoothGatt) return
            @Suppress("DEPRECATION")
            val bytes = characteristic.value ?: return
            handleRxBytes(bytes)
        }
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (gatt !== bluetoothGatt) return
            handleRxBytes(value)
        }
    }
    private fun handleBatteryBytes(bytes: ByteArray?) {
        val lvl = bytes?.firstOrNull()?.toInt()?.and(0xFF) ?: return
        if (lvl in 0..100) {
            batteryPercent = lvl
            logEvent("Bateria do transmissor: $lvl%")
            emitSnapshot()
        }
    }

    private fun enableNotifications(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        gatt.setCharacteristicNotification(characteristic, true)
        val cccd = characteristic.getDescriptor(SibionicsConstants.CCCD_UUID)
        if (cccd != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                gatt.writeDescriptor(cccd)
            }
        } else {
            startProtocolHandshake()
        }
    }

    private fun startProtocolHandshake() {
        if (activeVariant.usesChineseFraming) {
            protocolMode = SibionicsConstants.ProtocolMode.CHINESE
            sendChineseRequest()
        } else {
            protocolMode = SibionicsConstants.ProtocolMode.V120
            authFallbackQueue = ArrayDeque(SibionicsConstants.Variant.keyFallbackOrder(activeVariant))
            val first = authFallbackQueue.removeFirstOrNull() ?: activeVariant
            sendV120Auth(first)
        }
    }

    private fun sendV120Auth(candidate: SibionicsConstants.Variant) {
        activeVariant = candidate
        val key = SibionicsProtocol.deriveSessionKey(candidate)
        if (key == null) {
            tryNextAuthVariant("chave inválida para ${candidate.displayName}")
            return
        }
        phase = Phase.AUTHENTICATING
        logEvent("Enviando Auth V120 (${candidate.displayName})...")
        val macBytes = SibionicsConstants.macBytes(activeMacAddress)
        enqueueWrite(SibionicsProtocol.buildAuthPacket(macBytes, key))
        mainHandler.removeCallbacks(authTimeoutRunnable)
        mainHandler.postDelayed(authTimeoutRunnable, 5_000L)
    }

    private fun tryNextAuthVariant(reason: String) {
        mainHandler.removeCallbacks(authTimeoutRunnable)
        val next = authFallbackQueue.removeFirstOrNull()
        if (next != null) {
            logEvent("Retry Auth ($reason) -> ${next.displayName}")
            sendV120Auth(next)
        } else {
            phase = Phase.ERROR
            lastError = "Falha de autenticação V120"
            logEvent("Erro: sensor não aceitou nenhuma chave de autenticação")
        }
    }

    private fun sendChineseRequest() {
        phase = Phase.REQUESTING_DATA
        logEvent("Solicitando dados protocolo AA55 (idx=${lastIndex.coerceAtLeast(1)})...")
        enqueueWrite(
            SibionicsProtocol.buildChineseDataRequest(
                lastIndex.coerceAtLeast(1),
                SibionicsConstants.macBytes(activeMacAddress),
            )
        )
    }

    private fun scheduleChinesePoll() {
        mainHandler.removeCallbacks(chinesePollRunnable)
        mainHandler.postDelayed(chinesePollRunnable, 60_000L)
    }

    private fun handleRxBytes(raw: ByteArray) {
        if (raw.isEmpty()) return
        val now = System.currentTimeMillis()

        if (raw.size >= 2 && raw[0] == 0xAA.toByte() && raw[1] == 0x55.toByte()) {
            when (val res = SibionicsProtocol.parseChinese(raw, now)) {
                is SibionicsProtocol.ParseResult.ChineseEcho -> {
                    protocolMode = SibionicsConstants.ProtocolMode.CHINESE
                    logEvent("Eco AA55 recebido — aguardando leituras")
                }
                is SibionicsProtocol.ParseResult.ChineseData -> {
                    protocolMode = SibionicsConstants.ProtocolMode.CHINESE
                    phase = Phase.STREAMING
                    lastError = null
                    processBatch(res.entries, now)
                    scheduleChinesePoll()
                }
                is SibionicsProtocol.ParseResult.V120AuthRequired -> {
                    sendV120Auth(activeVariant)
                }
                else -> Unit
            }
            return
        }

        when (val res = SibionicsProtocol.parseV120(raw, now)) {
            is SibionicsProtocol.ParseResult.V120AuthRequired -> {
                sendV120Auth(activeVariant)
            }
            is SibionicsProtocol.ParseResult.Handshake -> {
                handleV120Handshake(res.response)
            }
            is SibionicsProtocol.ParseResult.V120Data -> {
                mainHandler.removeCallbacks(authTimeoutRunnable)
                phase = Phase.STREAMING
                lastError = null
                processBatch(res.entries, now)
            }
            is SibionicsProtocol.ParseResult.ChecksumError -> {
                logEvent("Aviso: checksum inválido no pacote RX")
            }
            is SibionicsProtocol.ParseResult.Unknown -> {
                // Pacote auxiliar ignorado
            }
            else -> Unit
        }
    }

    private fun handleV120Handshake(response: SibionicsProtocol.ResponseType) {
        mainHandler.removeCallbacks(authTimeoutRunnable)
        when (response) {
            SibionicsProtocol.ResponseType.AUTH_ACCEPTED -> {
                if (activeSensorId.isNotEmpty()) {
                    registry.setVariant(activeSensorId, activeVariant)
                }
                engine.configure(activeVariant, registry.getSensitivity(activeSensorId))
                phase = Phase.ACTIVATING
                logEvent("Auth aceito (${activeVariant.displayName}) — enviando ativação (0x07)")
                enqueueWrite(SibionicsProtocol.buildActivationPacket())
            }
            SibionicsProtocol.ResponseType.TIME_SYNC_NEEDED -> {
                phase = Phase.SYNCING_TIME
                logEvent("Sincronizando relógio do sensor (0x03)...")
                enqueueWrite(SibionicsProtocol.buildTimeSyncPacket())
            }
            SibionicsProtocol.ResponseType.DATA_REQUESTED -> {
                phase = Phase.REQUESTING_DATA
                val reqIdx = lastIndex.coerceAtLeast(1)
                logEvent("Solicitando dados de glicose a partir do índice #$reqIdx (0x08)...")
                enqueueWrite(SibionicsProtocol.buildDataRequestPacket(reqIdx))
            }
            SibionicsProtocol.ResponseType.STREAMING_READY -> {
                phase = Phase.STREAMING
                lastError = null
                logEvent("Streaming Sibionics ativo! Aguardando pacotes...")
                emitSnapshot()
            }
        }
    }

    private fun processBatch(records: List<SibionicsRawRecord>, nowMs: Long) {
        if (records.isEmpty()) return
        val startMs = if (activeSensorId.isNotEmpty()) registry.getSensorStartMs(activeSensorId) else 0L
        val newGvs = ArrayList<GV>()

        for (rec in records.sortedBy { it.index }) {
            if (rec.index < lastIndex && !rec.isLive) continue
            val mgdl = engine.processReading(rec) ?: continue
            if (rec.index >= lastIndex) {
                lastIndex = rec.index + 1
                if (activeSensorId.isNotEmpty()) {
                    registry.setLastIndex(activeSensorId, lastIndex)
                }
            }

            val inWarmup = !skipWarmup && startMs > 0L && (rec.timestampMs - startMs) < SibionicsConstants.WARMUP_MS
            lastGlucoseMgdl = mgdl
            lastTimestampMs = rec.timestampMs

            if (inWarmup) {
                if (rec.isLive) {
                    logEvent("Aquecimento #${rec.index}: ${mgdl.toInt()} mg/dL (não enviado ao loop)")
                }
                continue
            }

            if (mgdl in 20.0f..600.0f) {
                val arrow = computeTrendArrow(mgdl.toDouble(), rec.timestampMs)
                newGvs.add(
                    GV(
                        timestamp = rec.timestampMs,
                        value = mgdl.toDouble(),
                        raw = (rec.rawCurrent * SibionicsConstants.MGDL_PER_MMOLL).toDouble(),
                        noise = null,
                        trendArrow = arrow,
                        sourceSensor = activeVariant.sourceSensor,
                    )
                )
                if (rec.isLive) {
                    logEvent("Leitura #${rec.index}: ${mgdl.toInt()} mg/dL (${arrow.name})")
                }
            }
        }

        if (newGvs.isNotEmpty()) {
            if (records.none { it.isLive }) {
                logEvent("Histórico recebido: +${newGvs.size} leituras (até #${lastIndex - 1})")
            }
            scope.launch {
                runCatching {
                    persistenceLayer.insertCgmSourceData(
                        Sources.SiBionic,
                        newGvs,
                        emptyList(),
                        startMs.takeIf { it > 0L },
                    )
                    rxBus.send(EventRefreshOverview("SibionicsPlugin"))
                }.onFailure {
                    logger.error(LTag.BGSOURCE, "Sibionics: falha ao salvar glicose no banco", it)
                }
            }
        }
        emitSnapshot()
    }

    private fun computeTrendArrow(currentBg: Double, currentMs: Long): TrendArrow {
        synchronized(recentReadings) {
            while (recentReadings.isNotEmpty() && currentMs - recentReadings.first().first > 15L * 60_000L) {
                recentReadings.removeFirst()
            }
            val ref = recentReadings.firstOrNull { (ts, _) ->
                ((currentMs - ts) / 60_000.0) in 3.5..15.0
            } ?: recentReadings.lastOrNull { (ts, _) ->
                ((currentMs - ts) / 60_000.0) in 0.8..15.0
            }
            recentReadings.addLast(currentMs to currentBg)
            if (recentReadings.size > 10) recentReadings.removeFirst()
            val (refMs, refBg) = ref ?: return TrendArrow.NONE
            val dtMin = (currentMs - refMs) / 60_000.0
            if (dtMin < 0.8) return TrendArrow.NONE
            val rate = (currentBg - refBg) / dtMin
            return when {
                rate >= 3.0 -> TrendArrow.DOUBLE_UP
                rate >= 2.0 -> TrendArrow.SINGLE_UP
                rate >= 1.0 -> TrendArrow.FORTY_FIVE_UP
                rate > -1.0 -> TrendArrow.FLAT
                rate > -2.0 -> TrendArrow.FORTY_FIVE_DOWN
                rate > -3.0 -> TrendArrow.SINGLE_DOWN
                else -> TrendArrow.DOUBLE_DOWN
            }
        }
    }
    private fun enqueueWrite(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        writeQueue.addLast(bytes)
        drainWriteQueue()
    }
    private fun drainWriteQueue() {
        if (writeInFlight) return
        val gatt = bluetoothGatt ?: return
        val ch = writeChar ?: return
        val next = writeQueue.removeFirstOrNull() ?: return
        writeInFlight = true
        mainHandler.removeCallbacks(writeWatchdogRunnable)
        mainHandler.postDelayed(writeWatchdogRunnable, 4_000L)
        val writeType = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(ch, next, writeType) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.writeType = writeType
            @Suppress("DEPRECATION")
            ch.value = next
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(ch)
        }
        if (!ok) {
            mainHandler.removeCallbacks(writeWatchdogRunnable)
            writeInFlight = false
            writeQueue.addFirst(next)
            mainHandler.postDelayed({ drainWriteQueue() }, 150L)
        }
    }
    private fun emitSnapshot() {
        onStateChanged(snapshot())
    }
}