package app.aaps.plugins.source.anytime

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
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.max

class AnytimeBleManager(
    context: Context,
    private val onReading: (AnytimeGlucoseReading) -> Unit,
    private val onStateChanged: (AnytimeDriverSnapshot) -> Unit,
) : AnytimeDriver {

    enum class Phase {
        IDLE,
        SCANNING,
        CONNECTING,
        DISCOVERING,
        HANDSHAKING,
        STREAMING,
        ERROR,
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val registry = AnytimeRegistry(appContext)
    private val identityAdapter = AnytimeManagedSensorIdentityAdapter(appContext, registry)
    private val retryPolicy = AnytimeConnectRetryPolicy()
    private val ct5HistoryHealth = AnytimeHistoryBackfillState.Ct5HistoryHealth()
    private val ct5GapFailureTracker = AnytimeHistoryBackfillState.Ct5GapFailureTracker()
    private val random = SecureRandom()

    private var bluetoothGatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var isScanning = false
    private var isDiscoveryScanning = false
    private var sessionCounter = 0
    private var discoveryStartedForSession = false
    private var skipWarmupOnConnect = false

    private val writeQueue = ArrayDeque<ByteArray>()
    private var writeInFlight = false

    private val discoveredMap = LinkedHashMap<String, AnytimeDiscoveredDevice>()
    private val connectionLogLines = ArrayDeque<String>(160)
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private var phase: Phase = Phase.IDLE
    private var activeSensorId: String = ""
    private var activeDeviceName: String = ""
    private var activeAddress: String? = null
    private var activeFamily: AnytimeConstants.Family = AnytimeConstants.Family.UNKNOWN
    private var useLegacyCt2: Boolean = false
    private var streamingSinceMs: Long = 0L
    private var sessionConnectedAtMs: Long = 0L
    private var lastDataRxAtMs: Long = 0L

    private var lastGlucoseMgdl: Float? = null
    private var lastTimestampMs: Long = 0L
    private var lastGlucoseId: Int = -1
    private var batteryVolts: Float? = null
    private var batteryPercent: Int? = null
    private var transmitterVersion: String = ""
    private var isBound: Boolean = false
    private var lastError: String? = null

    private var pendingRandomA: IntArray? = null
    private var ct5CipherKey: Int = -1
    private var ct5TempId: String = ""
    private var ct5WideVoltage: Boolean = false
    private var ct5ReconnectDatePending: Boolean = false
    private var pendingCt5Gap: AnytimeHistoryBackfillState.GapRange? = null

    private var calibrator: AnytimeCalibrator? = null
    private var nativeState: AnytimeNativeState? = null
    private val trendPoints = ArrayDeque<AnytimeTrendEstimator.Point>(24)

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

    private fun logEvent(msg: String) {
        val line = "${timeFmt.format(Date())} $msg"
        synchronized(connectionLogLines) {
            if (connectionLogLines.size >= 160) {
                connectionLogLines.removeFirst()
            }
            connectionLogLines.addLast(line)
        }
        emitSnapshot()
    }

    override fun getConnectionLogText(): String = synchronized(connectionLogLines) {
        if (connectionLogLines.isEmpty()) "Nenhum evento registrado ainda."
        else connectionLogLines.joinToString("\n")
    }

    override fun clearConnectionLog() {
        synchronized(connectionLogLines) {
            connectionLogLines.clear()
        }
        emitSnapshot()
    }

    private val discoveryScanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val name = (result.scanRecord?.deviceName ?: device.name)?.trim().orEmpty()
            val addr = device.address ?: return
            if (!AnytimeConstants.isAnytimeDevice(name) && !AnytimeConstants.isLikelyPersistedSensorName(name)) {
                return
            }
            val entry = AnytimeConstants.resolveFamily(name)
            val canonical = resolveSensorId(name, addr)
            val item = AnytimeDiscoveredDevice(
                name = name.ifBlank { addr },
                address = addr,
                rssi = result.rssi,
                family = entry.family,
                canonicalId = canonical,
            )
            val isNew = !discoveredMap.containsKey(addr)
            discoveredMap[addr] = item
            if (isNew) {
                logEvent("Encontrado: ${item.name} ($addr • ${item.family.displayName} • ${item.rssi} dBm)")
            } else {
                emitSnapshot()
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val name = result.scanRecord?.deviceName ?: device.name
            val addr = device.address
            if (!isTargetDevice(name, addr)) return
            logEvent("Sensor alvo localizado: ${name ?: addr} ($addr • RSSI ${result.rssi})")
            stopScanInternal()
            activeDeviceName = name?.trim().orEmpty().ifBlank { activeDeviceName }
            activeAddress = addr
            val resolvedId = resolveSensorId(activeDeviceName, addr)
            bindSensorContext(resolvedId, activeDeviceName)
            openGatt(device, autoConnect = false)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (gatt != bluetoothGatt) return
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    retryPolicy.reset()
                    sessionCounter++
                    sessionConnectedAtMs = System.currentTimeMillis()
                    discoveryStartedForSession = false
                    ct5HistoryHealth.onSessionStart(sessionCounter)
                    logEvent("GATT conectado (sessão #$sessionCounter, status=$status) — pedindo MTU ${AnytimeConstants.DEFAULT_MTU}")
                    updatePhase(Phase.DISCOVERING, "DISCOVERING")
                    val mtuRequested = runCatching { gatt.requestMtu(AnytimeConstants.DEFAULT_MTU) }.getOrDefault(false)
                    if (mtuRequested) {
                        mainHandler.postDelayed({
                                                    if (gatt == bluetoothGatt && !discoveryStartedForSession && phase == Phase.DISCOVERING) {
                                                        discoveryStartedForSession = true
                                                        gatt.discoverServices()
                                                    }
                                                }, 3_000L)
                    } else {
                        discoveryStartedForSession = true
                        gatt.discoverServices()
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    ct5HistoryHealth.onSessionEnd(sessionCounter, System.currentTimeMillis())
                    logEvent("GATT desconectado (status=$status)")
                    closeGattInternal()
                    if (phase != Phase.IDLE) {
                        scheduleReconnect("DISCONNECTED (status=$status)")
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (gatt != bluetoothGatt) return
            logEvent("MTU ajustado para $mtu bytes (status=$status)")
            if (!discoveryStartedForSession && phase == Phase.DISCOVERING) {
                discoveryStartedForSession = true
                gatt.discoverServices()
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (gatt != bluetoothGatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                logEvent("Falha ao descobrir serviços (status=$status)")
                scheduleReconnect("SERVICE_DISCOVERY_FAILED ($status)")
                return
            }
            val boundChars = bindCharacteristics(gatt)
            if (!boundChars) {
                logEvent("Características Anytime não encontradas")
                scheduleReconnect("CHARACTERISTICS_NOT_FOUND")
                return
            }
            logEvent("Serviços vinculados (${activeFamily.displayName}) — ativando notificações")
            updatePhase(Phase.HANDSHAKING, "HANDSHAKING")
            enableNotifications(gatt)
        }
        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (gatt != bluetoothGatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                logEvent("Notificações ativadas — iniciando handshake")
                startHandshake()
            } else {
                logEvent("Falha ao ativar notificações (status=$status)")
                scheduleReconnect("CCCD_WRITE_FAILED ($status)")
            }
        }
        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (gatt != bluetoothGatt) return
            mainHandler.removeCallbacks(writeWatchdogRunnable)
            writeInFlight = false
            drainWriteQueue()
        }
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (gatt != bluetoothGatt) return
            @Suppress("DEPRECATION")
            val bytes = characteristic.value ?: return
            handleNotificationBytes(bytes)
        }
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (gatt != bluetoothGatt) return
            handleNotificationBytes(value)
        }
    }
    @Synchronized
    @SuppressLint("MissingPermission")
    override fun startDiscoveryScan() {
        val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            logEvent("Não foi possível buscar: Bluetooth desligado")
            return
        }
        val scanner = adapter.bluetoothLeScanner ?: return
        stopScanInternal()
        if (isDiscoveryScanning) {
            runCatching { scanner.stopScan(discoveryScanCallback) }
        }
        discoveredMap.clear()
        isDiscoveryScanning = true
        logEvent("Iniciando busca ativa de transmissores Anytime (15s)...")
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching { scanner.startScan(null, settings, discoveryScanCallback) }
        mainHandler.removeCallbacks(discoveryTimeoutRunnable)
        mainHandler.postDelayed(discoveryTimeoutRunnable, 15_000L)
    }
    @Synchronized
    @SuppressLint("MissingPermission")
    override fun stopDiscoveryScan() {
        if (!isDiscoveryScanning) return
        isDiscoveryScanning = false
        mainHandler.removeCallbacks(discoveryTimeoutRunnable)
        val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        runCatching { btManager?.adapter?.bluetoothLeScanner?.stopScan(discoveryScanCallback) }
        emitSnapshot()
    }
    @Synchronized
    override fun connectWithoutWarmup(sensorInput: String?) {
        skipWarmupOnConnect = true
        logEvent("Conectando sensor já ativo (sem aquecimento)...")
        start(sensorInput)
    }
    @Synchronized
    override fun start(sensorInput: String?) {
        stopDiscoveryScan()
        mainHandler.removeCallbacks(reconnectRunnable)
        retryPolicy.reset()
        AnytimeHistoryBackfillState.resetSessionState()
        val cleaned = sensorInput?.trim().orEmpty()
        if (cleaned.isNotEmpty()) {
            val mac = AnytimeConstants.macAddressFromSensorId(cleaned)
            if (mac != null) {
                activeAddress = mac
                activeSensorId = AnytimeConstants.canonicalSensorId(cleaned)
            } else if (AnytimeConstants.isAnytimeDevice(cleaned)) {
                activeDeviceName = cleaned
                activeSensorId = AnytimeConstants.canonicalSensorId(cleaned)
            }
        }
        if (activeSensorId.isEmpty()) {
            val saved = registry.sensors().firstOrNull()
            if (!saved.isNullOrBlank()) {
                activeSensorId = saved
                activeAddress = AnytimeConstants.macAddressFromSensorId(saved)
                activeDeviceName = registry.getDeviceName(saved)
            }
        }
        if (activeSensorId.isNotEmpty()) {
            bindSensorContext(activeSensorId, activeDeviceName)
        }
        logEvent("Iniciando conexão (${activeSensorId.ifBlank { "busca automática" }})")
        connectOrScanInternal()
    }
    @Synchronized
    override fun stop() {
        stopDiscoveryScan()
        mainHandler.removeCallbacks(reconnectRunnable)
        stopScanInternal()
        closeGattInternal()
        updatePhase(Phase.IDLE, "STOPPED")
        logEvent("Driver parado")
    }
    @Synchronized
    override fun reconnect() {
        stopDiscoveryScan()
        mainHandler.removeCallbacks(reconnectRunnable)
        retryPolicy.reset()
        closeGattInternal()
        logEvent("Reconexão manual solicitada")
        connectOrScanInternal()
    }
    @Synchronized
    override fun registerQr(sensorId: String, qrOrCode: String): AnytimeQrCalibration? {
        val id = identityAdapter.resolveCanonical(sensorId.ifBlank { activeSensorId })
        if (id.isEmpty()) return null
        val parsed = AnytimeQr.parse(qrOrCode) ?: return null
        registry.setQrContent(id, parsed.rawQr)
        registry.setKr(id, parsed.k, parsed.r)
        registry.setLifetimeDays(id, parsed.lifeTime)
        calibrator = AnytimeCalibrator(parsed.k, parsed.r).also {
            registry.restoreCalibratorState(id, it)
        }
        val currentNative = nativeState ?: AnytimeNativeAlgorithm.createState()
        nativeState = AnytimeNativeAlgorithm.setCal(currentNative, parsed.k.toDouble(), parsed.r.toDouble())
        registry.setCt3NativeStateHex(id, nativeState!!.toHex())
        logEvent("QR registrado ($id): K=${parsed.k}, R=${parsed.r}, ${parsed.lifeTime}d")
        if (activeFamily == AnytimeConstants.Family.CT5 && ct5CipherKey in 0..255 && writeChar != null) {
            val tid = ct5TempId.ifBlank { "0000" }
            enqueueWrite(AnytimeFrames.Builders.ct5SetParameters(parsed.k, parsed.r, ct5CipherKey, tid))
        }
        emitSnapshot()
        return parsed
    }
    @Synchronized
    override fun calibrateReferenceBg(bgMgdl: Float, timestampMs: Long) {
        if (bgMgdl !in 20f..600f) return
        val id = activeSensorId.ifEmpty { registry.sensors().firstOrNull().orEmpty() }
        if (id.isEmpty()) return
        val refId = if (lastGlucoseId >= 0) lastGlucoseId else 0
        registry.setReferenceBg(id, bgMgdl, refId, timestampMs)
        val mmol = bgMgdl / 18.0f
        calibrator?.setReferenceBgMmol(mmol, refId)
        val curNative = nativeState ?: AnytimeNativeAlgorithm.createState()
        val updatedNative = AnytimeNativeAlgorithm.inputBg(
            state = curNative,
            bgValue = mmol.toDouble(),
            rawValue = (lastGlucoseMgdl?.div(18.0) ?: mmol.toDouble()),
            curIndex = refId,
            age = max(0, refId * AnytimeConstants.DEFAULT_READING_INTERVAL_MINUTES),
        )
        nativeState = updatedNative
        registry.setCt3NativeStateHex(id, updatedNative.toHex())
        logEvent("Calibração enviada: ${bgMgdl.toInt()} mg/dL (id=$refId)")
        if (activeFamily == AnytimeConstants.Family.CT5 && writeChar != null) {
            enqueueWrite(AnytimeFrames.Builders.ct5InputBgMg(bgMgdl.toInt()))
        } else if (!useLegacyCt2 && writeChar != null) {
            enqueueWrite(AnytimeFrames.Builders.inputBgMgSummed(bgMgdl.toInt()))
        } else if (useLegacyCt2 && writeChar != null) {
            enqueueWrite(AnytimeFrames.Builders.ct2InputBgMg(bgMgdl.toInt()))
        }
        emitSnapshot()
    }
    @Synchronized
    override fun triggerHistoryBackfill() {
        val id = activeSensorId
        if (id.isEmpty() || writeChar == null) {
            logEvent("Histórico indisponível: sensor desconectado")
            return
        }
        AnytimeHistoryBackfillState.clearHistoryPullThrottle()
        logEvent("Solicitando histórico armazenado...")
        if (activeFamily == AnytimeConstants.Family.CT5) {
            val nextId = max(0, max(lastGlucoseId, registry.getCt5HighestImportedId(id)) + 1)
            enqueueWrite(AnytimeFrames.Builders.ct5PullGlucoseSeries(nextId, 15))
        } else if (!useLegacyCt2) {
            val nextId = max(0, lastGlucoseId + 1)
            enqueueWrite(AnytimeFrames.Builders.pullGlucoseSeriesSummed(nextId, 15))
        } else {
            val nextId = max(0, lastGlucoseId + 1)
            enqueueWrite(AnytimeFrames.Builders.ct2PullGlucose(nextId))
        }
    }
    @Synchronized
    override fun unbindSensor() {
        val id = activeSensorId
        if (writeChar != null) {
            if (activeFamily == AnytimeConstants.Family.CT5 && ct5TempId.length == 4) {
                enqueueWrite(AnytimeFrames.Builders.ct5EndCycle(ct5TempId))
            } else if (useLegacyCt2) {
                enqueueWrite(AnytimeFrames.Builders.ct2Unbind())
            } else {
                enqueueWrite(AnytimeFrames.Builders.unbindSummed())
            }
        }
        if (id.isNotEmpty()) {
            registry.setBound(id, false)
        }
        isBound = false
        logEvent("Sensor desvinculado")
        emitSnapshot()
    }
    @Synchronized
    override fun resetSession() {
        AnytimeHistoryBackfillState.resetSessionState()
        ct5HistoryHealth.reset()
        ct5GapFailureTracker.clear()
        skipWarmupOnConnect = false
        val id = activeSensorId
        if (id.isNotEmpty()) {
            registry.clearCt5PendingGap(id)
            registry.clearCt5GapFailure(id)
            nativeState = AnytimeNativeAlgorithm.createState()
            registry.setCt3NativeStateHex(id, nativeState!!.toHex())
        }
        if (writeChar != null) {
            if (useLegacyCt2) {
                enqueueWrite(AnytimeFrames.Builders.ct2Init())
            } else {
                enqueueWrite(AnytimeFrames.Builders.resetSummed())
            }
        }
        logEvent("Sessão resetada")
        emitSnapshot()
    }
    @Synchronized
    override fun runSelfTest() {
        if (writeChar == null) return
        if (AnytimeConstants.supportsSelfTest(activeFamily) || useLegacyCt2) {
            enqueueWrite(AnytimeFrames.Builders.ct2Check())
        } else {
            enqueueWrite(AnytimeFrames.Builders.checkSummed())
        }
    }
    @Synchronized
    override fun exportCt5Credentials(sensorId: String?): String? {
        val id = identityAdapter.resolveCanonical(sensorId?.ifBlank { activeSensorId })
        if (id.isEmpty()) return null
        val tmpFile = File(appContext.cacheDir, "ct5_export_$id.json")
        if (!registry.exportCt5CredentialsToFile(id, tmpFile)) return null
        val content = runCatching { tmpFile.readText(Charsets.UTF_8) }.getOrNull()
        tmpFile.delete()
        return content
    }
    @Synchronized
    override fun importCt5Credentials(jsonContent: String, targetSensorId: String?): AnytimeCt5CredentialBackup? {
        val parsed = AnytimeCt5CredentialFile.fromJson(jsonContent) ?: return null
        val id = identityAdapter.resolveCanonical(targetSensorId ?: parsed.sensorId)
        if (id.isEmpty()) return null
        val tmpFile = File(appContext.cacheDir, "ct5_import_$id.json")
        if (!AnytimeCt5CredentialFile.writeToFile(tmpFile, parsed.copy(sensorId = id))) return null
        val imported = registry.importCt5CredentialsFromFile(tmpFile, id)
        tmpFile.delete()
        if (imported != null) {
            ct5CipherKey = imported.cipherKey
            ct5TempId = imported.tempId
            if (id == activeSensorId) {
                emitSnapshot()
            }
        }
        return imported
    }
    @Synchronized
    override fun snapshot(): AnytimeDriverSnapshot {
        val id = activeSensorId
        val startMs = if (id.isNotEmpty()) registry.getSensorStartAtMs(id) else 0L
        val lifetimeDays = if (id.isNotEmpty()) registry.getLifetimeDays(id) else AnytimeConstants.DEFAULT_RATED_LIFETIME_DAYS
        val now = System.currentTimeMillis()
        val ageH = if (startMs > 0L && now > startMs) (now - startMs) / 3_600_000L else -1L
        val maxH = lifetimeDays * 24L
        val remH = if (ageH >= 0L) (maxH - ageH).coerceAtLeast(0L) else -1L
        val profile = AnytimeProfileResolver.resolve(activeDeviceName.ifBlank { id })
        val isWarmup = if (skipWarmupOnConnect) {
            false
        } else if (startMs > 0L) {
            AnytimeConstants.isWithinWarmup(startMs, now, profile.warmupMs())
        } else {
            false
        }
        return AnytimeDriverSnapshot(
            activeSensorId = id,
            deviceName = activeDeviceName,
            family = activeFamily,
            connectionState = phase.name,
            lastGlucoseMgdl = lastGlucoseMgdl,
            lastTimestampMs = lastTimestampMs,
            lastGlucoseId = lastGlucoseId,
            batteryVolts = batteryVolts,
            batteryPercent = batteryPercent,
            transmitterVersion = transmitterVersion,
            isBound = isBound,
            isWarmup = isWarmup,
            sensorAgeHours = ageH,
            remainingHours = remH,
            lastError = lastError,
            diagnostics = AnytimeHistoryBackfillState.diagnosticsSummary(),
            isDiscoveryScanning = isDiscoveryScanning,
            discoveredDevices = discoveredMap.values.toList(),
        )
    }
    @SuppressLint("MissingPermission")
    private fun connectOrScanInternal() {
        val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            updatePhase(Phase.ERROR, "BLUETOOTH_DISABLED")
            logEvent("Bluetooth desativado")
            return
        }
        val mac = activeAddress ?: AnytimeConstants.macAddressFromSensorId(activeSensorId)
        if (!mac.isNullOrBlank() && BluetoothAdapter.checkBluetoothAddress(mac)) {
            val device = runCatching { adapter.getRemoteDevice(mac) }.getOrNull()
            if (device != null) {
                activeAddress = mac
                openGatt(device, autoConnect = isBound)
                return
            }
        }
        startScanInternal(adapter)
    }
    @SuppressLint("MissingPermission")
    private fun startScanInternal(adapter: BluetoothAdapter) {
        if (isScanning) return
        val scanner = adapter.bluetoothLeScanner ?: run {
            updatePhase(Phase.ERROR, "BLE_SCANNER_UNAVAILABLE")
            return
        }
        isScanning = true
        updatePhase(Phase.SCANNING, "SCANNING")
        logEvent("Escaneando BLE pelo transmissor...")
        runCatching { scanner.startScan(scanCallback) }
    }
    @SuppressLint("MissingPermission")
    private fun stopScanInternal() {
        if (!isScanning) return
        isScanning = false
        val btManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        runCatching { btManager?.adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }
    @SuppressLint("MissingPermission")
    private fun openGatt(device: BluetoothDevice, autoConnect: Boolean) {
        closeGattInternal()
        updatePhase(Phase.CONNECTING, "CONNECTING")
        logEvent("Abrindo conexão GATT com ${device.address} (autoConnect=$autoConnect)")
        @Suppress("DEPRECATION")
        bluetoothGatt = device.connectGatt(appContext, autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }
    @SuppressLint("MissingPermission")
    private fun closeGattInternal() {
        mainHandler.removeCallbacks(writeWatchdogRunnable)
        writeQueue.clear()
        writeInFlight = false
        writeChar = null
        notifyChar = null
        bluetoothGatt?.let { gatt ->
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
        bluetoothGatt = null
    }
    private fun scheduleReconnect(reason: String) {
        lastError = reason
        if (isBound) {
            updatePhase(Phase.CONNECTING, "WAITING_NEXT_WAKE ($reason)")
            logEvent("Aguardando próximo ciclo do transmissor ($reason)")
            mainHandler.removeCallbacks(reconnectRunnable)
            mainHandler.postDelayed(reconnectRunnable, 750L)
            return
        }
        if (!retryPolicy.canRetry()) {
            updatePhase(Phase.ERROR, "RETRY_EXHAUSTED: $reason")
            logEvent("Tentativas esgotadas: $reason")
            return
        }
        val delay = retryPolicy.nextDelayMs()
        updatePhase(Phase.CONNECTING, "RETRY_IN_${delay}ms")
        logEvent("Nova tentativa em ${delay}ms ($reason)")
        mainHandler.postDelayed(reconnectRunnable, delay)
    }
    private fun bindCharacteristics(gatt: BluetoothGatt): Boolean {
        val profile = AnytimeProfileResolver.resolve(activeDeviceName.ifBlank { activeSensorId })
        val entry = AnytimeConstants.resolveFamily(activeDeviceName.ifBlank { activeSensorId })
        activeFamily = entry.family
        useLegacyCt2 = entry.family == AnytimeConstants.Family.CT2 ||
            (gatt.getService(AnytimeConstants.SERVICE_LEGACY_CT2) != null &&
                gatt.getService(AnytimeConstants.SERVICE_PRIMARY) == null)
        if (useLegacyCt2) {
            val svc = gatt.getService(AnytimeConstants.SERVICE_LEGACY_CT2) ?: return false
            notifyChar = svc.getCharacteristic(AnytimeConstants.CHAR_NOTIFY_LEGACY)
            writeChar = svc.getCharacteristic(AnytimeConstants.CHAR_WRITE_LEGACY)
            activeFamily = AnytimeConstants.Family.CT2
        } else {
            val svc = gatt.getService(AnytimeConstants.SERVICE_PRIMARY) ?: return false
            notifyChar = svc.getCharacteristic(AnytimeConstants.CHAR_NOTIFY_PRIMARY)
            writeChar = svc.getCharacteristic(AnytimeConstants.CHAR_WRITE_PRIMARY)
            if (activeFamily == AnytimeConstants.Family.UNKNOWN) {
                activeFamily = profile.family
            }
        }
        return writeChar != null && notifyChar != null
    }
    @SuppressLint("MissingPermission")
    private fun enableNotifications(gatt: BluetoothGatt) {
        val ch = notifyChar ?: return
        gatt.setCharacteristicNotification(ch, true)
        val cccd = ch.getDescriptor(AnytimeConstants.CCCD)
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
            startHandshake()
        }
    }
    private fun startHandshake() {
        if (activeFamily == AnytimeConstants.Family.CT5) {
            ct5ReconnectDatePending = false
            val savedCipher = registry.getCt5CipherKey(activeSensorId)
            val savedRandomB = registry.getCt5RandomB(activeSensorId)
            if (savedCipher in 0..255 && savedRandomB != null && savedRandomB.size == 4) {
                ct5CipherKey = savedCipher
                logEvent("CT5: validando sessão salva (checkID)")
                enqueueWrite(AnytimeFrames.Builders.ct5CheckId(savedRandomB))
            } else if (savedCipher in 0..255) {
                ct5CipherKey = savedCipher
                isBound = true
                registry.setBound(activeSensorId, true)
                logEvent("CT5: retomando com chave salva (lowPower)")
                enqueueWrite(AnytimeFrames.Builders.lowPowerSummed())
                updatePhase(Phase.STREAMING, "STREAMING")
            } else {
                logEvent("CT5: iniciando pareamento (getDate)")
                enqueueWrite(AnytimeFrames.Builders.ct5GetDate())
            }
            return
        }
        if (useLegacyCt2) {
            val name = activeDeviceName.ifBlank { activeSensorId }
            enqueueWrite(AnytimeFrames.Builders.ct2Handshake(name))
            enqueueWrite(AnytimeFrames.Builders.ct2SetDate(Calendar.getInstance()))
            enqueueWrite(AnytimeFrames.Builders.ct2Init())
            enqueueWrite(AnytimeFrames.Builders.ct2Check())
            return
        }
        enqueueWrite(AnytimeFrames.Builders.version())
        enqueueWrite(AnytimeFrames.Builders.setDateSummed(Calendar.getInstance()))
        enqueueWrite(AnytimeFrames.Builders.initSummed())
        enqueueWrite(AnytimeFrames.Builders.lowPowerSummed())
        updatePhase(Phase.STREAMING, "STREAMING")
    }
    private fun enqueueWrite(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        writeQueue.addLast(bytes)
        drainWriteQueue()
    }
    @SuppressLint("MissingPermission")
    private fun drainWriteQueue() {
        if (writeInFlight) return
        val gatt = bluetoothGatt ?: return
        val ch = writeChar ?: return
        val next = writeQueue.removeFirstOrNull() ?: return
        writeInFlight = true
        mainHandler.removeCallbacks(writeWatchdogRunnable)
        mainHandler.postDelayed(writeWatchdogRunnable, 4_000L)
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(ch, next, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.value = next
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(ch)
        }
        if (!ok) {
            mainHandler.removeCallbacks(writeWatchdogRunnable)
            writeInFlight = false
            writeQueue.addFirst(next)
            mainHandler.postDelayed({ drainWriteQueue() }, 80L)
        }
    }
    private fun handleNotificationBytes(data: ByteArray) {
        if (data.isEmpty()) return
        val now = System.currentTimeMillis()
        lastDataRxAtMs = now
        val opcode = data[0]
        if (activeFamily == AnytimeConstants.Family.CT5) {
            handleCt5Frame(data, opcode, now)
            return
        }
        if (useLegacyCt2 || AnytimeConstants.isCt14Opcode(opcode)) {
            handleCt2Frame(data, opcode, now)
            return
        }
        handleCt3FamilyFrame(data, opcode, now)
    }
    private fun handleCt5Frame(data: ByteArray, opcode: Byte, nowMs: Long) {
        when (opcode) {
            AnytimeConstants.RX_SET_DATE_ACK_A,
            AnytimeConstants.RX_SET_DATE_ACK_B -> {
                if (ct5ReconnectDatePending && isBound && ct5CipherKey in 0..255) {
                    ct5ReconnectDatePending = false
                    logEvent("CT5: relógio sincronizado — entrando em STREAMING")
                    enqueueWrite(AnytimeFrames.Builders.lowPowerSummed())
                    updatePhase(Phase.STREAMING, "STREAMING")
                } else {
                    ct5ReconnectDatePending = false
                    enqueueWrite(AnytimeFrames.Builders.checkSummed())
                }
            }
            AnytimeConstants.RX_CHECK -> {
                val randA = IntArray(4) { random.nextInt(256) }
                val randB = IntArray(4) { random.nextInt(256) }
                pendingRandomA = randA
                registry.setCt5RandomB(activeSensorId, randB)
                enqueueWrite(AnytimeFrames.Builders.ct5SetId(randA, randB))
            }
            AnytimeConstants.TX_CT5_SET_ID -> {
                val randA = pendingRandomA
                val randB = registry.getCt5RandomB(activeSensorId)
                if (randA != null) {
                    val key = AnytimeFrames.ct5SessionKeyFromSetIdResponse(data, randA)
                    if (key in 0..255) {
                        ct5CipherKey = key
                        registry.setCt5CipherKey(activeSensorId, key)
                        if (randB != null) {
                            registry.saveCt5RecoveryCredentials(activeSensorId, key, randB, ct5TempId)
                        }
                        logEvent("CT5: chave de sessão negociada (key=$key)")
                        enqueueWrite(AnytimeFrames.Builders.ct5QuerySsn())
                    }
                }
            }
            AnytimeConstants.RX_CT5_CHECK_ID -> {
                val ok = data.size >= 6 &&
                    AnytimeFrames.verifySum(data) &&
                    (data[1].toInt() and 0xFF) == 1
                if (ok && ct5CipherKey in 0..255) {
                    ct5ReconnectDatePending = true
                    enqueueWrite(AnytimeFrames.Builders.ct5GetDate())
                } else if (ct5CipherKey in 0..255) {
                    isBound = true
                    registry.setBound(activeSensorId, true)
                    enqueueWrite(AnytimeFrames.Builders.lowPowerSummed())
                    updatePhase(Phase.STREAMING, "STREAMING")
                } else {
                    isBound = false
                    registry.setBound(activeSensorId, false)
                    enqueueWrite(AnytimeFrames.Builders.ct5GetDate())
                }
            }
            AnytimeConstants.RX_CT5_QUERY_SSN -> {
                val ssn = AnytimeFrames.parseCt5QuerySsnResponse(data, ct5CipherKey)
                val parsedQr = if (!ssn.isNullOrBlank()) AnytimeQr.parse(ssn) else null
                val storedQr = AnytimeQr.parse(registry.getQrContent(activeSensorId))
                val setupCal = AnytimeQr.ct5SetupCalibration(
                    stored = parsedQr ?: storedQr,
                    voltageFlag = AnytimeQr.inferVoltageFlag(ssn),
                )
                if (parsedQr != null) {
                    registry.setQrContent(activeSensorId, parsedQr.rawQr)
                    registry.setKr(activeSensorId, parsedQr.k, parsedQr.r)
                    registry.setLifetimeDays(activeSensorId, parsedQr.lifeTime)
                }
                val tempId = (ssn?.takeLast(4)?.padStart(4, '0') ?: ct5TempId.ifBlank { (1000 + random.nextInt(9000)).toString() })
                ct5TempId = tempId
                registry.setCt5TempId(activeSensorId, tempId)
                registry.saveCt5RecoveryCredentials(
                    activeSensorId,
                    ct5CipherKey,
                    registry.getCt5RandomB(activeSensorId),
                    tempId,
                )
                if (ct5CipherKey in 0..255) {
                    enqueueWrite(AnytimeFrames.Builders.ct5SetParameters(setupCal.k, setupCal.r, ct5CipherKey, tempId))
                }
            }
            AnytimeConstants.RX_CT5_SET_PARAMETERS -> {
                enqueueWrite(AnytimeFrames.Builders.initSummed())
            }
            AnytimeConstants.RX_INIT -> {
                isBound = true
                registry.setBound(activeSensorId, true)
                logEvent("CT5: pareamento concluído — em modo STREAMING")
                enqueueWrite(AnytimeFrames.Builders.lowPowerSummed())
                updatePhase(Phase.STREAMING, "STREAMING")
            }
            AnytimeConstants.RX_CT5_PUSH_GLUCOSE -> {
                enqueueWrite(AnytimeFrames.Builders.ct5PushAck())
                var rec = AnytimeFrames.parseCt5CurrentRecord(data, ct5CipherKey)
                if (rec == null) {
                    val inferred = AnytimeFrames.inferCt5CipherFromCurrentRecord(data)
                    if (inferred != null) {
                        ct5CipherKey = inferred.cipherKey
                        registry.setCt5CipherKey(activeSensorId, inferred.cipherKey)
                        rec = inferred.record
                    }
                }
                if (rec != null) {
                    isBound = true
                    registry.setBound(activeSensorId, true)
                    if (phase == Phase.HANDSHAKING) {
                        updatePhase(Phase.STREAMING, "STREAMING")
                    }
                    processCt5ComputedRecord(rec, nowMs, isHistorical = false)
                }
            }
            AnytimeConstants.RX_CT5_SERIES -> {
                val records = AnytimeFrames.parseCt5SeriesRecords(data, ct5CipherKey, ct5WideVoltage)
                logEvent("CT5: histórico recebido (${records.size} registros)")
                var importedInBatch = 0
                for (rec in records) {
                    if (processCt5ComputedRecord(rec, nowMs, isHistorical = true)) {
                        importedInBatch++
                    }
                }
                val isNewRange = pendingCt5Gap != null
                ct5HistoryHealth.recordBatch(records.size, importedInBatch, isNewRange)
                val nextGap = AnytimeHistoryBackfillState.ct5GapAfterBatch(
                    currentGap = pendingCt5Gap,
                    batchRecords = records,
                    highestImportedId = registry.getCt5HighestImportedId(activeSensorId),
                    resolvedIds = registry.getCt5ResolvedHistoryIds(activeSensorId),
                    skippedIds = registry.getCt5SkippedHistoryIds(activeSensorId),
                )
                pendingCt5Gap = nextGap
                if (nextGap != null) {
                    registry.setCt5PendingGap(activeSensorId, nextGap.fromId, nextGap.stopBeforeId)
                    if (AnytimeHistoryBackfillState.isCt5HistoryLinkSettled(sessionConnectedAtMs, nowMs)) {
                        mainHandler.postDelayed({
                                                    if (bluetoothGatt != null && phase == Phase.STREAMING) {
                                                        enqueueWrite(
                                                            AnytimeFrames.Builders.ct5PullGlucoseSeries(
                                                                nextGap.fromId,
                                                                (nextGap.stopBeforeId - nextGap.fromId).coerceIn(1, 15),
                                                            )
                                                        )
                                                    }
                                                }, 400L)
                    }
                } else {
                    registry.clearCt5PendingGap(activeSensorId)
                    ct5GapFailureTracker.recordProgress()
                    registry.clearCt5GapFailure(activeSensorId)
                }
            }
            AnytimeConstants.RX_RESET -> {
                val state = AnytimeFrames.parseCt5BindState(data)
                if (state != null) {
                    isBound = state.isBound
                    registry.setBound(activeSensorId, state.isBound)
                    emitSnapshot()
                }
            }
        }
    }
    private fun processCt5ComputedRecord(
        rec: AnytimeComputedRecord,
        nowMs: Long,
        isHistorical: Boolean,
    ): Boolean {
        val prevHighestId = registry.getCt5HighestImportedId(activeSensorId)
        val sanitizedId = AnytimeHistoryBackfillState.sanitizeStoredGlucoseIdOnRollback(
            storedLastId = lastGlucoseId,
            incomingId = rec.glucoseId,
            storedStartMs = registry.getSensorStartAtMs(activeSensorId),
            nowMs = nowMs,
        )
        lastGlucoseId = max(sanitizedId, rec.glucoseId)
        registry.setLastGlucoseId(activeSensorId, lastGlucoseId)
        val existingTimeline = registry.getTimelineStartAtMs(activeSensorId)
        val existingStart = registry.getSensorStartAtMs(activeSensorId)
        if (AnytimeHistoryBackfillState.shouldReanchorTimeline(existingTimeline, existingStart, rec.glucoseId, nowMs)) {
            val anchor = nowMs - (rec.glucoseId.toLong() * AnytimeConstants.DEFAULT_READING_INTERVAL_MINUTES * 60_000L)
            registry.setTimelineStartAtMs(activeSensorId, anchor)
            if (existingStart <= 0L) {
                registry.setSensorStartAtMs(activeSensorId, anchor)
            }
        }
        if (rec.batteryRaw != Int.MIN_VALUE && rec.batteryRaw > 0) {
            val volts = rec.batteryRaw / 1000f
            batteryVolts = volts
            batteryPercent = AnytimeFrames.batteryPercent(volts, AnytimeConstants.BATTERY_LOW_VOLTS_CT3)
            registry.setVoltage(activeSensorId, volts)
        }
        registry.appendRawHistory(activeSensorId, rec.glucoseId, rec.iwNa, rec.ibNa)
        registry.appendTemperatureHistory(activeSensorId, rec.glucoseId, rec.temperatureC)
        val mgdlValue: Float? = if (rec.hasGlucose && rec.gluMgdl in 20..600) {
            val curScale = registry.getCt5RawScale(activeSensorId).takeIf { it > 0f } ?: 0f
            val curSamples = registry.getCt5RawScaleSamples(activeSensorId)
            val (nextScale, nextSamples) = AnytimeCt5RawScale.learn(curScale, curSamples, rec.iwNa, rec.gluMgdl)
            registry.setCt5RawScale(activeSensorId, nextScale, nextSamples)
            rec.gluMgdl.toFloat()
        } else {
            val curScale = registry.getCt5RawScale(activeSensorId)
            val curSamples = registry.getCt5RawScaleSamples(activeSensorId)
            AnytimeCt5RawScale.estimateGlucoseMgdl(curScale, curSamples, rec.iwNa)
        }
        if (mgdlValue == null) {
            if (!isHistorical) {
                logEvent("Pacote CT5 #${rec.glucoseId}: corrente bruta=${rec.iwNa} nA (aguardando escala)")
            }
            emitSnapshot()
            return false
        }
        if (!isHistorical && prevHighestId >= 0 && rec.glucoseId > prevHighestId + 1) {
            val gap = AnytimeHistoryBackfillState.ct5ReconnectGap(prevHighestId, rec.glucoseId)
            val merged = AnytimeHistoryBackfillState.ct5MergeGap(pendingCt5Gap, gap)
            pendingCt5Gap = merged
            if (merged != null) {
                registry.setCt5PendingGap(activeSensorId, merged.fromId, merged.stopBeforeId)
            }
        }
        registry.setCt5HighestImportedId(activeSensorId, rec.glucoseId)
        registry.addCt5ResolvedHistoryIds(activeSensorId, listOf(rec.glucoseId))
        AnytimeHistoryBackfillState.recordImported()
        val profile = AnytimeProfileResolver.resolve(activeDeviceName.ifBlank { activeSensorId })
        val startMs = registry.getSensorStartAtMs(activeSensorId)
        val sampleMs = nowMs - (max(0, lastGlucoseId - rec.glucoseId).toLong() * profile.readingIntervalMinutes * 60_000L)
        val inWarmup = if (skipWarmupOnConnect) false else AnytimeConstants.isWithinWarmup(startMs, sampleMs, profile.warmupMs())
        lastGlucoseMgdl = mgdlValue
        lastTimestampMs = sampleMs
        recordTrendPoint(sampleMs, mgdlValue / 18.0f)
        if (!isHistorical) {
            logEvent("Leitura CT5 #${rec.glucoseId}: ${mgdlValue.toInt()} mg/dL${if (inWarmup) " (aquecimento)" else ""}")
        }
        if (!inWarmup) {
            onReading(
                AnytimeGlucoseReading(
                    sensorId = activeSensorId,
                    glucoseId = rec.glucoseId,
                    timestampMs = sampleMs,
                    glucoseMgdl = mgdlValue,
                    trendSlopeMmolPerMin = trendPoints.toList().let { AnytimeTrendEstimator.estimate(it)?.slopeMmolPerMin },
                    isWarmup = false,
                    isBackfill = isHistorical,
                    temperatureC = rec.temperatureC,
                    rawCurrentNa = rec.iwNa,
                    backgroundCurrentNa = rec.ibNa,
                )
            )
        }
        if (!isHistorical && pendingCt5Gap != null && AnytimeHistoryBackfillState.isCt5HistoryLinkSettled(sessionConnectedAtMs, nowMs)) {
            val gap = pendingCt5Gap
            if (gap != null) {
                mainHandler.postDelayed({
                                            if (bluetoothGatt != null && phase == Phase.STREAMING) {
                                                enqueueWrite(
                                                    AnytimeFrames.Builders.ct5PullGlucoseSeries(
                                                        gap.fromId,
                                                        (gap.stopBeforeId - gap.fromId).coerceIn(1, 15),
                                                    )
                                                )
                                            }
                                        }, 400L)
            }
        }
        emitSnapshot()
        return true
    }
    private fun handleCt2Frame(data: ByteArray, opcode: Byte, nowMs: Long) {
        when (opcode) {
            AnytimeConstants.RX_CT2_CHECK -> {
                val res = AnytimeFrames.parseCt2CheckResponse(data) ?: return
                batteryPercent = res.powerByte.coerceIn(0, 100)
                registry.appendRawHistory(activeSensorId, max(0, lastGlucoseId), res.iwNa, res.ibNa)
                registry.appendTemperatureHistory(activeSensorId, max(0, lastGlucoseId), res.temperatureC)
                emitSnapshot()
            }
            AnytimeConstants.RX_CT2_PUSH_GLUCOSE,
            AnytimeConstants.RX_CT2_PULL_RESPONSE -> {
                val frame = AnytimeFrames.parseCt2GlucoseRecord(data) ?: return
                if (frame.isEndOfHistory) return
                frame.batteryPercent?.let {
                    batteryPercent = it.coerceIn(0, 100)
                }
                processRawRecord(frame.record, nowMs, isHistorical = frame.isHistorical)
            }
        }
    }
    private fun handleCt3FamilyFrame(data: ByteArray, opcode: Byte, nowMs: Long) {
        when (opcode) {
            AnytimeConstants.RX_CHECK -> {
                val profile = AnytimeProfileResolver.resolve(activeDeviceName.ifBlank { activeSensorId })
                val status = AnytimeFrames.parseCheckResponse(data, profile.lowBatteryVolts)
                if (status.batteryVolts > 0f) {
                    batteryVolts = status.batteryVolts
                    batteryPercent = AnytimeFrames.batteryPercent(status.batteryVolts, profile.lowBatteryVolts)
                    registry.setVoltage(activeSensorId, status.batteryVolts)
                }
                emitSnapshot()
            }
            AnytimeConstants.RX_TRANSMITTER_FORMAL -> {
                val ver = AnytimeFrames.parseFormalVersion(data)
                if (ver.isNotBlank()) {
                    transmitterVersion = ver
                    registry.setTransmitterVersion(activeSensorId, ver)
                    emitSnapshot()
                }
            }
            AnytimeConstants.RX_COMPUTED_GLUCOSE -> {
                val rec = AnytimeFrames.parseComputedRecord(data) ?: return
                if (rec.hasGlucose && rec.gluMgdl in 20..600) {
                    publishCalibratedMgdl(
                        glucoseId = rec.glucoseId,
                        mgdl = rec.gluMgdl.toFloat(),
                        nowMs = nowMs,
                        isHistorical = false,
                        tempC = rec.temperatureC,
                        iwNa = rec.iwNa,
                        ibNa = rec.ibNa,
                    )
                } else {
                    processRawRecord(
                        AnytimeRawRecord(
                            indexInPacket = 0,
                            glucoseId = rec.glucoseId,
                            ibNa = rec.ibNa,
                            iwNa = rec.iwNa,
                            temperatureC = rec.temperatureC,
                            recordBytes = data,
                        ),
                        nowMs,
                        isHistorical = false,
                    )
                }
            }
            AnytimeConstants.RX_PUSH_GLUCOSE,
            AnytimeConstants.RX_PULL_GLUCOSE -> {
                val records = AnytimeFrames.parseRawRecords(data, wideRecords = false)
                for (rec in records) {
                    processRawRecord(rec, nowMs, isHistorical = (opcode == AnytimeConstants.RX_PULL_GLUCOSE))
                }
            }
            AnytimeConstants.RX_SERIES,
            AnytimeConstants.RX_LEGACY_RAW_DUMP -> {
                val records = AnytimeFrames.parseWideRawSeriesRecords(data)
                for (rec in records) {
                    processRawRecord(rec, nowMs, isHistorical = true)
                }
            }
            AnytimeConstants.RX_RESET -> {
                val st = AnytimeFrames.parseResetResponse(data) ?: return
                isBound = st.isBound
                registry.setBound(activeSensorId, st.isBound)
                emitSnapshot()
            }
        }
    }
    private fun processRawRecord(record: AnytimeRawRecord, nowMs: Long, isHistorical: Boolean) {
        lastGlucoseId = max(lastGlucoseId, record.glucoseId)
        registry.setLastGlucoseId(activeSensorId, lastGlucoseId)
        registry.appendRawHistory(activeSensorId, record.glucoseId, record.iwNa, record.ibNa)
        registry.appendTemperatureHistory(activeSensorId, record.glucoseId, record.temperatureC)
        val profile = AnytimeProfileResolver.resolve(activeDeviceName.ifBlank { activeSensorId })
        val ageMin = max(0, record.glucoseId * profile.readingIntervalMinutes)
        val currentNative = nativeState ?: AnytimeNativeAlgorithm.createState()
        val updatedNative = AnytimeNativeAlgorithm.calcGlucose(
            state = currentNative,
            rawInput = record.iwNa.toDouble(),
            tempInput = record.temperatureC.toDouble(),
            curIndex = record.glucoseId,
            age = ageMin,
        )
        nativeState = updatedNative
        registry.setCt3NativeStateHex(activeSensorId, updatedNative.toHex())
        val cal = calibrator ?: run {
            val k = registry.getK(activeSensorId).takeIf { it > 0f } ?: AnytimeConstants.CT5_DEFAULT_K
            val r = registry.getR(activeSensorId).takeIf { it > 0f } ?: AnytimeConstants.CT5_DEFAULT_R
            AnytimeCalibrator(k, r).also {
                registry.restoreCalibratorState(activeSensorId, it)
                calibrator = it
            }
        }
        val calibrated = cal.calibrate(record)
        registry.saveCalibratorState(activeSensorId, cal)
        val mgdl = if (updatedNative.error == 0 && updatedNative.glucose > 0.0) {
            (updatedNative.glucose * 18.0).toFloat()
        } else {
            calibrated.glucoseMgdl
        }
        publishCalibratedMgdl(
            glucoseId = record.glucoseId,
            mgdl = mgdl,
            nowMs = nowMs,
            isHistorical = isHistorical,
            tempC = calibrated.temperatureC,
            iwNa = record.iwNa,
            ibNa = record.ibNa,
        )
    }
    private fun publishCalibratedMgdl(
        glucoseId: Int,
        mgdl: Float,
        nowMs: Long,
        isHistorical: Boolean,
        tempC: Float?,
        iwNa: Float?,
        ibNa: Float?,
    ) {
        val profile = AnytimeProfileResolver.resolve(activeDeviceName.ifBlank { activeSensorId })
        val startMs = registry.getSensorStartAtMs(activeSensorId)
        val sampleMs = nowMs - (max(0, lastGlucoseId - glucoseId).toLong() * profile.readingIntervalMinutes * 60_000L)
        val inWarmup = if (skipWarmupOnConnect) false else AnytimeConstants.isWithinWarmup(startMs, sampleMs, profile.warmupMs())
        lastGlucoseMgdl = mgdl
        lastTimestampMs = sampleMs
        recordTrendPoint(sampleMs, mgdl / 18.0f)
        if (!isHistorical) {
            logEvent("Leitura #$glucoseId: ${mgdl.toInt()} mg/dL${if (inWarmup) " (aquecimento)" else ""}")
        }
        if (!inWarmup) {
            onReading(
                AnytimeGlucoseReading(
                    sensorId = activeSensorId,
                    glucoseId = glucoseId,
                    timestampMs = sampleMs,
                    glucoseMgdl = mgdl,
                    trendSlopeMmolPerMin = trendPoints.toList().let { AnytimeTrendEstimator.estimate(it)?.slopeMmolPerMin },
                    isWarmup = false,
                    isBackfill = isHistorical,
                    temperatureC = tempC,
                    rawCurrentNa = iwNa,
                    backgroundCurrentNa = ibNa,
                )
            )
        }
        emitSnapshot()
    }
    private fun recordTrendPoint(timestampMs: Long, mmol: Float) {
        if (trendPoints.size >= 24) trendPoints.removeFirst()
        trendPoints.addLast(AnytimeTrendEstimator.Point(timestampMs, mmol))
    }
    private fun resolveSensorId(name: String, address: String?): String {
        val initial = AnytimeConstants.deriveInitialSensorId(name, address)
        return identityAdapter.resolveCanonical(initial).ifBlank {
            AnytimeConstants.canonicalSensorId(name.ifBlank { address.orEmpty() })
        }
    }
    private fun bindSensorContext(sensorId: String, deviceName: String) {
        val canonical = registry.registerSensor(sensorId)
        if (canonical.isEmpty()) return
        activeSensorId = canonical
        if (deviceName.isNotBlank()) {
            registry.setDeviceName(canonical, deviceName)
        }
        val persistedName = registry.getDeviceName(canonical).ifBlank { deviceName }
        val entry = AnytimeConstants.resolveFamily(persistedName.ifBlank { canonical })
        activeFamily = entry.family
        useLegacyCt2 = entry.family == AnytimeConstants.Family.CT2
        val profile = AnytimeProfileResolver.resolve(persistedName.ifBlank { canonical })
        val now = System.currentTimeMillis()
        if (skipWarmupOnConnect) {
            val pastWarmupStart = now - profile.warmupMs() - 60_000L
            val existingStart = registry.getSensorStartAtMs(canonical)
            if (existingStart <= 0L || AnytimeConstants.isWithinWarmup(existingStart, now, profile.warmupMs())) {
                registry.setSensorStartAtMs(canonical, pastWarmupStart)
            }
        } else if (registry.getSensorStartAtMs(canonical) <= 0L) {
            registry.setSensorStartAtMs(canonical, now)
        }
        if (streamingSinceMs <= 0L) {
            streamingSinceMs = now
        }
        val k = registry.getK(canonical).takeIf { it > 0f } ?: AnytimeConstants.CT5_DEFAULT_K
        val r = registry.getR(canonical).takeIf { it > 0f } ?: AnytimeConstants.CT5_DEFAULT_R
        calibrator = AnytimeCalibrator(k, r).also { registry.restoreCalibratorState(canonical, it) }
        val hex = registry.getCt3NativeStateHex(canonical)
        nativeState = AnytimeNativeState.fromHex(hex) ?: AnytimeNativeAlgorithm.createState()
        ct5CipherKey = registry.getCt5CipherKey(canonical)
        ct5TempId = registry.getCt5TempId(canonical)
        lastGlucoseId = registry.getLastGlucoseId(canonical)
        isBound = registry.isBound(canonical)
        transmitterVersion = registry.getTransmitterVersion(canonical)
        val savedV = registry.getVoltage(canonical)
        if (savedV > 0f) {
            batteryVolts = savedV
            batteryPercent = AnytimeFrames.batteryPercent(
                savedV,
                profile.lowBatteryVolts,
            )
        }
        val gapFrom = registry.getCt5PendingGapFrom(canonical)
        val gapStop = registry.getCt5PendingGapStopBefore(canonical)
        if (gapFrom >= 0 && gapStop > gapFrom) {
            pendingCt5Gap = AnytimeHistoryBackfillState.GapRange(gapFrom, gapStop)
        }
    }
    private fun isTargetDevice(name: String?, address: String?): Boolean {
        val targetMac = activeAddress ?: AnytimeConstants.macAddressFromSensorId(activeSensorId)
        if (!targetMac.isNullOrBlank() && !address.isNullOrBlank() &&
            targetMac.equals(address, ignoreCase = true)
        ) {
            return true
        }
        val targetName = activeDeviceName
        if (targetName.isNotBlank() && !name.isNullOrBlank() &&
            targetName.equals(name.trim(), ignoreCase = true)
        ) {
            return true
        }
        return AnytimeConstants.isAnytimeDevice(name)
    }
    private fun updatePhase(newPhase: Phase, detail: String) {
        phase = newPhase
        if (newPhase == Phase.STREAMING && streamingSinceMs <= 0L) {
            streamingSinceMs = System.currentTimeMillis()
        }
        if (newPhase == Phase.ERROR) {
            AnytimeHistoryBackfillState.recordError(detail, System.currentTimeMillis())
        } else {
            AnytimeHistoryBackfillState.clearError()
        }
        emitSnapshot()
    }
    private fun emitSnapshot() {
        onStateChanged(snapshot())
    }
}