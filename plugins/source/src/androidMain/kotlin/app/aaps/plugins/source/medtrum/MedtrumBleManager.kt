package app.aaps.plugins.source.medtrum

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventRefreshOverview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.UUID

@SuppressLint("MissingPermission")
class MedtrumBleManager(
    private val context: Context,
    private val aapsLogger: AAPSLogger,
    private val persistenceLayer: PersistenceLayer,
    private val rxBus: RxBus,
    private val onStatusChanged: () -> Unit,
) {

    companion object {
        private val SERVICE_UUID = UUID.fromString("669A9002-0008-968F-E311-6050405558B3")
        private val CHAR_CGM_DATA_UUID = UUID.fromString("669a9140-0008-968f-e311-6050405558b3")
        private val CHAR_CTRL_POINT_UUID = UUID.fromString("669a9101-0008-968f-e311-6050405558b3")
        private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val WATCHDOG_MS = 10L * 60L * 1000L
        private const val RECONNECT_DELAY_MS = 3_000L
        private const val DISCOVERY_DELAY_MS = 250L
        private const val ATTEMPT_TIMEOUT_MS = 60_000L
        private const val SETUP_TIMEOUT_MS = 60_000L
        private const val KEEPALIVE_MS = 30_000L
        private const val MAX_AUTH_FAILURES = 3

        private const val GLUCOSE_MIN_MGDL = 1.0
        private const val GLUCOSE_MAX_MGDL = 600.0

        private val MEDTRUM_EPOCH_MS: Long = run {
            val cal = java.util.Calendar.getInstance()
            cal.set(2014, 0, 1, 0, 0, 0)
            cal.set(java.util.Calendar.MILLISECOND, 0)
            cal.timeInMillis
        }
    }

    enum class Phase { IDLE, CONNECTING, DISCOVERING, SUBSCRIBING, AUTH, SYNCING, STREAMING, ERROR }

    @Volatile var phase: Phase = Phase.IDLE
        private set

    @Volatile var sensorPhase: MedtrumProtocol.Phase? = null
        private set

    @Volatile var lastGlucoseMgdl: Double? = null
        private set

    @Volatile var lastReadingAtMs: Long = 0L
        private set

    @Volatile var batteryMillivolts: Int = 0
        private set

    @Volatile var sensorStartMs: Long = 0L
        private set

    @Volatile var authGaveUp: Boolean = false
        private set

    @Volatile var deviceRejected: Boolean = false
        private set

    private var serialLong: Long = 0L
    private var stopRequested = false
    private var linkUp = false
    private var authAccepted = false
    private var authFailureCount = 0
    private var authSession: MedtrumAuthSession? = null
    private val reconnectPolicy = MedtrumReconnectPolicy()

    private var bluetoothGatt: BluetoothGatt? = null
    private var activeDevice: BluetoothDevice? = null
    private var charCgmData: BluetoothGattCharacteristic? = null
    private var charCtrlPoint: BluetoothGattCharacteristic? = null
    private var pendingCccd: UUID? = null
    private var isScanning = false

    private var runningTime = 0L
    private var insertTime = 0L
    private var pendingCalibrationMgdl: Int? = null

    private val stateLock = Any()
    private val txQueue = ArrayDeque<ByteArray>()
    private var txInFlight = false
    private val rxBuffer = ByteArrayOutputStream()
    private var rxExpected = -1

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var handlerThread = HandlerThread("MedtrumBLE").also { it.start() }
    private var handler = Handler(handlerThread.looper)

    private val bluetoothAdapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    fun getStatusText(): String = when {
        serialLong <= 0L -> "Serial não configurado"
        authGaveUp -> "Erro de autenticação (verifique o Serial)"
        deviceRejected -> "Dispositivo incompatível"
        phase == Phase.IDLE -> "Aguardando conexão"
        phase == Phase.CONNECTING -> if (isScanning) "Procurando sensor..." else "Conectando..."
        phase == Phase.DISCOVERING -> "Descobrindo serviços..."
        phase == Phase.SUBSCRIBING -> "Inscrevendo notificações..."
        phase == Phase.AUTH -> "Autenticando..."
        phase == Phase.SYNCING -> "Sincronizando..."
        phase == Phase.STREAMING -> when (sensorPhase) {
            MedtrumProtocol.Phase.SETUP -> "Pronto para iniciar sensor"
            MedtrumProtocol.Phase.TRANSITION,
            MedtrumProtocol.Phase.HYDRATION -> "Aquecendo sensor..."
            else -> if (lastReadingAtMs > 0L) "Conectado" else "Conectado (aguardando leitura)"
        }
        phase == Phase.ERROR -> "Erro de conexão"
        else -> "Desconectado"
    }

    fun start(serialHex: String) {
        val parsed = MedtrumPersistence.parseSerialNumber(serialHex) ?: return
        val previous = MedtrumPersistence.getSerialNumber(context)
        if (previous != 0L && previous != parsed) {
            MedtrumPersistence.setLastBtAddress(context, "")
            MedtrumPersistence.setLegacyAuth(context, false)
            MedtrumPersistence.setSensorStartMs(context, 0L)
            MedtrumPersistence.setSessionKey(context, "")
            activeDevice = null
        }
        MedtrumPersistence.setSerialNumber(context, parsed)
        MedtrumPersistence.setSensorId(context, MedtrumPersistence.canonicalSensorId(parsed))

        serialLong = parsed
        sensorStartMs = MedtrumPersistence.getSensorStartMs(context)
        stopRequested = false
        authFailureCount = 0
        authGaveUp = false
        deviceRejected = false

        handler.post { connectInternal() }
    }

    fun stop() {
        stopRequested = true
        handler.removeCallbacksAndMessages(null)
        stopScan()
        closeGatt()
        resetSession()
        phase = Phase.IDLE
        onStatusChanged()
    }

    fun reconnect() {
        authFailureCount = 0
        authGaveUp = false
        deviceRejected = false
        stopRequested = false
        handler.post {
            stopScan()
            closeGatt()
            resetSession()
            phase = Phase.IDLE
            applyRoute(reconnectPolicy.onLinkLost())
            connectInternal()
        }
    }

    fun startNewSensor(): Boolean {
        if (phase != Phase.STREAMING) return false
        val seconds = (System.currentTimeMillis() - MEDTRUM_EPOCH_MS) / 1000L
        aapsLogger.info(LTag.BGSOURCE, "Medtrum: enviando comando para iniciar novo sensor (seconds=$seconds)")
        enqueue(MedtrumProtocol.startSensor(seconds))
        enqueue(MedtrumProtocol.readState())
        return true
    }

    fun calibrate(glucoseMgDl: Int): Boolean {
        if (glucoseMgDl <= 0 || phase != Phase.STREAMING) return false
        if (runningTime == 0L || insertTime == 0L) {
            pendingCalibrationMgdl = glucoseMgDl
            enqueue(MedtrumProtocol.readState())
            return true
        }
        val elapsed = (runningTime - insertTime).coerceAtLeast(0L).toInt()
        aapsLogger.info(LTag.BGSOURCE, "Medtrum: enviando calibração $glucoseMgDl mg/dL (elapsed=${elapsed}s)")
        enqueue(MedtrumProtocol.calibrate(glucoseMgDl, elapsed, 0))
        return true
    }

    private fun connectInternal() {
        if (stopRequested || serialLong <= 0L || authGaveUp || deviceRejected) return
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) {
            phase = Phase.IDLE
            onStatusChanged()
            return
        }

        if (activeDevice == null && reconnectPolicy.route == MedtrumReconnectPolicy.Route.DIRECT) {
            val savedMac = MedtrumPersistence.getLastBtAddress(context)
            if (savedMac.isNotBlank() && BluetoothAdapter.checkBluetoothAddress(savedMac)) {
                activeDevice = runCatching { adapter.getRemoteDevice(savedMac) }.getOrNull()
            }
        }

        phase = Phase.CONNECTING
        onStatusChanged()
        armDeadline(ATTEMPT_TIMEOUT_MS)

        val target = activeDevice
        if (target != null) {
            stopScan()
            aapsLogger.debug(LTag.BGSOURCE, "Medtrum: conectando diretamente a ${target.address}")
            bluetoothGatt = target.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } else {
            startScan()
        }
    }

    private fun startScan() {
        val scanner = bluetoothAdapter?.bluetoothLeScanner ?: return
        if (isScanning) return
        isScanning = true
        onStatusChanged()
        aapsLogger.debug(LTag.BGSOURCE, "Medtrum: iniciando scan BLE para SN ${MedtrumPersistence.formatSerialHex(serialLong)}")
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching { scanner.startScan(null, settings, scanCallback) }
    }

    private fun stopScan() {
        if (!isScanning) return
        isScanning = false
        runCatching { bluetoothAdapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (stopRequested) return
            val mfgData = result.scanRecord?.getManufacturerSpecificData(MedtrumProtocol.MANUFACTURER_ID) ?: return
            val advertisedSn = MedtrumProtocol.parseAdvertisedSerial(mfgData) ?: return
            if (advertisedSn == serialLong) {
                aapsLogger.info(LTag.BGSOURCE, "Medtrum: sensor encontrado em ${result.device.address}")
                stopScan()
                activeDevice = result.device
                MedtrumPersistence.setLastBtAddress(context, result.device.address)
                handler.post { connectInternal() }
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (stopRequested) {
                runCatching { gatt.close() }
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                armDeadline(SETUP_TIMEOUT_MS)
                linkUp = true
                reconnectPolicy.onConnected()
                bluetoothGatt = gatt
                activeDevice = gatt.device
                gatt.device?.address?.let { MedtrumPersistence.setLastBtAddress(context, it) }
                phase = Phase.DISCOVERING
                onStatusChanged()
                handler.postDelayed({
                                        if (phase == Phase.DISCOVERING && bluetoothGatt === gatt) {
                                            if (!gatt.discoverServices()) {
                                                dropLink("discoverServices falhou")
                                            }
                                        }
                                    }, DISCOVERY_DELAY_MS)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val wasUp = linkUp
                linkUp = false
                handler.removeCallbacksAndMessages(null)
                phase = Phase.IDLE
                resetSession()
                runCatching { gatt.close() }
                bluetoothGatt = null
                val route = if (wasUp) reconnectPolicy.onLinkLost() else reconnectPolicy.onAttemptFailed()
                applyRoute(route)
                onStatusChanged()
                if (!stopRequested && !authGaveUp && !deviceRejected) {
                    handler.postDelayed({ connectInternal() }, RECONNECT_DELAY_MS)
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (stopRequested || bluetoothGatt !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                runCatching { gatt.disconnect() }
                return
            }
            val service = gatt.getService(SERVICE_UUID)
            val cgm = service?.getCharacteristic(CHAR_CGM_DATA_UUID)
            val ctrl = service?.getCharacteristic(CHAR_CTRL_POINT_UUID)
            if (service == null || cgm == null || ctrl == null) {
                deviceRejected = true
                phase = Phase.ERROR
                MedtrumPersistence.setLastBtAddress(context, "")
                activeDevice = null
                closeGatt()
                resetSession()
                onStatusChanged()
                return
            }
            charCgmData = cgm
            charCtrlPoint = ctrl
            phase = Phase.SUBSCRIBING
            pendingCccd = CHAR_CGM_DATA_UUID
            onStatusChanged()
            if (!setCccd(gatt, cgm, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
                runCatching { gatt.disconnect() }
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (stopRequested || bluetoothGatt !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                runCatching { gatt.disconnect() }
                return
            }
            val charUuid = descriptor.characteristic?.uuid ?: return
            if (charUuid == CHAR_CGM_DATA_UUID) {
                pendingCccd = CHAR_CTRL_POINT_UUID
                val ctrl = charCtrlPoint ?: return
                if (!setCccd(gatt, ctrl, BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)) {
                    runCatching { gatt.disconnect() }
                }
            } else if (charUuid == CHAR_CTRL_POINT_UUID && pendingCccd == CHAR_CTRL_POINT_UUID) {
                pendingCccd = null
                phase = Phase.AUTH
                val session = MedtrumAuthSession(MedtrumPersistence.isLegacyAuth(context))
                authSession = session
                onStatusChanged()
                sendAuthRequest(session.legacy)
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (stopRequested || bluetoothGatt !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                runCatching { gatt.disconnect() }
                return
            }
            handler.post {
                synchronized(stateLock) {
                    txInFlight = false
                    pumpTxQueueLocked()
                }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (stopRequested || bluetoothGatt !== gatt) return
            val data = characteristic.value ?: return
            when (characteristic.uuid) {
                CHAR_CGM_DATA_UUID -> onCgmData(data)
                CHAR_CTRL_POINT_UUID -> onCtrlPointPdu(data)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun setCccd(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray): Boolean {
        if (!gatt.setCharacteristicNotification(characteristic, true)) return false
        val descriptor = characteristic.getDescriptor(CCCD_UUID) ?: return false
        descriptor.value = value
        return gatt.writeDescriptor(descriptor)
    }

    private fun onCtrlPointPdu(pdu: ByteArray) {
        val complete = synchronized(stateLock) {
            if (rxExpected < 0) {
                val declared = MedtrumProtocol.declaredLength(pdu)
                if (declared < 0 || pdu.size < 2) return
                val available = minOf(declared, pdu.size - 2)
                rxBuffer.write(pdu, 2, available)
                if (rxBuffer.size() >= declared) takeBufferedResponse() else {
                    rxExpected = declared
                    null
                }
            } else {
                rxBuffer.write(pdu, 0, pdu.size)
                if (rxBuffer.size() >= rxExpected) takeBufferedResponse() else null
            }
        } ?: return
        finishResponse(complete)
    }

    private fun takeBufferedResponse(): ByteArray {
        val value = rxBuffer.toByteArray()
        rxBuffer.reset()
        rxExpected = -1
        return value
    }

    private fun finishResponse(value: ByteArray) {
        val response = MedtrumProtocol.parseResponse(value) ?: return
        when (response.opCode) {
            MedtrumProtocol.OP_AUTH -> onAuthResponse(response)
            MedtrumProtocol.OP_READ_STATE -> onStateResponse(response, value)
            MedtrumProtocol.OP_START_SENSOR -> {
                aapsLogger.info(LTag.BGSOURCE, "Medtrum: resposta startSensor ok=${response.ok} error=${response.errorCode}")
                enqueue(MedtrumProtocol.readState())
            }
        }
    }

    private fun sendAuthRequest(legacy: Boolean) {
        val role = if (legacy) MedtrumProtocol.ROLE_LEGACY else MedtrumProtocol.ROLE_MODERN
        val key = if (legacy) MedtrumCrypt.legacyKeyGen(serialLong) else MedtrumCrypt.keyGen(serialLong)
        enqueue(MedtrumProtocol.authorize(role, key))
    }

    private fun onAuthResponse(response: MedtrumProtocol.Response) {
        val session = authSession ?: return
        if (response.responseCode != MedtrumProtocol.RESPONSE_AUTH || !response.ok) {
            if (session.onRejected()) {
                sendAuthRequest(session.legacy)
                return
            }
            authFailureCount++
            if (authFailureCount >= MAX_AUTH_FAILURES) {
                authGaveUp = true
                handler.removeCallbacksAndMessages(null)
                linkUp = false
                closeGatt()
                resetSession()
                phase = Phase.ERROR
                onStatusChanged()
                return
            }
            runCatching { bluetoothGatt?.disconnect() }
            return
        }

        authFailureCount = 0
        authAccepted = true
        handler.removeCallbacks(deadlineRunnable)
        if (MedtrumPersistence.isLegacyAuth(context) != session.legacy) {
            MedtrumPersistence.setLegacyAuth(context, session.legacy)
        }
        phase = Phase.SYNCING
        onStatusChanged()

        val seconds = (System.currentTimeMillis() - MEDTRUM_EPOCH_MS) / 1000L
        enqueue(MedtrumProtocol.calibrateTime(seconds))
        enqueue(MedtrumProtocol.readState())
        handler.postDelayed({
                                if (phase == Phase.SYNCING) {
                                    phase = Phase.STREAMING
                                    armWatchdog()
                                    scheduleKeepAlive()
                                    onStatusChanged()
                                }
                            }, 1_000L)
    }

    private fun onStateResponse(response: MedtrumProtocol.Response, unframed: ByteArray) {
        if (!response.ok) return
        val state = MedtrumProtocol.parseStateRecord(unframed) ?: return
        sensorPhase = state.phase
        insertTime = state.insertTime
        runningTime = state.runningTime
        batteryMillivolts = state.batteryMillivolts

        val candidateStart = MedtrumSensorLife.startFromElapsed(System.currentTimeMillis(), state.elapsedSeconds)
        if (MedtrumSensorLife.shouldReplaceStart(sensorStartMs, candidateStart)) {
            sensorStartMs = candidateStart
            MedtrumPersistence.setSensorStartMs(context, candidateStart)
        }
        onStatusChanged()

        val pending = pendingCalibrationMgdl ?: return
        pendingCalibrationMgdl = null
        calibrate(pending)
    }

    private fun onCgmData(data: ByteArray) {
        if (!authAccepted) return
        val record = MedtrumProtocol.parseCgmRecord(data) ?: return
        sensorPhase = record.phase
        if (phase != Phase.STREAMING) {
            phase = Phase.STREAMING
            scheduleKeepAlive()
            onStatusChanged()
        }
        armWatchdog()

        val glucose = record.glucoseMgdl
        if (glucose == null) {
            onStatusChanged()
            return
        }
        if (glucose < GLUCOSE_MIN_MGDL || glucose > GLUCOSE_MAX_MGDL) return

        val nowMs = System.currentTimeMillis()
        lastGlucoseMgdl = glucose
        lastReadingAtMs = nowMs
        onStatusChanged()

        val gv = GV(
            timestamp = nowMs,
            value = glucose,
            raw = record.signal.toDouble(),
            noise = null,
            trendArrow = TrendArrow.NONE,
            sourceSensor = SourceSensor.MEDTRUM_UNKNOWN,
        )
        scope.launch {
            runCatching {
                persistenceLayer.insertCgmSourceData(Sources.Medtrum, listOf(gv), emptyList(), sensorStartMs.takeIf { it > 0L })
                rxBus.send(EventRefreshOverview("MedtrumPlugin"))
            }.onFailure {
                aapsLogger.error(LTag.BGSOURCE, "Medtrum: erro ao salvar glicose", it)
            }
        }
    }

    private fun enqueue(commandData: ByteArray) {
        handler.post {
            if (stopRequested) return@post
            synchronized(stateLock) {
                MedtrumProtocol.encode(commandData).forEach { txQueue.addLast(it) }
                pumpTxQueueLocked()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun pumpTxQueueLocked() {
        if (stopRequested || txInFlight) return
        val gatt = bluetoothGatt ?: return
        val ch = charCtrlPoint ?: return
        val pdu = txQueue.removeFirstOrNull() ?: return
        ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        ch.value = pdu
        txInFlight = true
        if (!gatt.writeCharacteristic(ch)) {
            txInFlight = false
            runCatching { gatt.disconnect() }
        }
    }

    private val deadlineRunnable = Runnable {
        if (stopRequested || phase == Phase.STREAMING || phase == Phase.SYNCING) return@Runnable
        val route = reconnectPolicy.onAttemptFailed()
        closeGatt()
        linkUp = false
        resetSession()
        phase = Phase.IDLE
        applyRoute(route)
        onStatusChanged()
        connectInternal()
    }

    private val keepAliveRunnable: Runnable = Runnable {
        if (stopRequested || phase != Phase.STREAMING) return@Runnable
        enqueue(MedtrumProtocol.readState())
        handler.postDelayed(keepAliveRunnable, KEEPALIVE_MS)
    }

    private val watchdogRunnable = Runnable {
        if (stopRequested || phase != Phase.STREAMING) return@Runnable
        if (System.currentTimeMillis() - lastReadingAtMs < WATCHDOG_MS) {
            armWatchdog()
            return@Runnable
        }
        dropLink("watchdog")
    }

    private fun armDeadline(timeoutMs: Long) {
        handler.removeCallbacks(deadlineRunnable)
        handler.postDelayed(deadlineRunnable, timeoutMs)
    }

    private fun scheduleKeepAlive() {
        handler.removeCallbacks(keepAliveRunnable)
        handler.postDelayed(keepAliveRunnable, KEEPALIVE_MS)
    }

    private fun armWatchdog() {
        handler.removeCallbacks(watchdogRunnable)
        handler.postDelayed(watchdogRunnable, WATCHDOG_MS)
    }

    private fun dropLink(reason: String) {
        aapsLogger.warn(LTag.BGSOURCE, "Medtrum: desconectando ($reason)")
        handler.removeCallbacksAndMessages(null)
        linkUp = false
        phase = Phase.IDLE
        closeGatt()
        resetSession()
        applyRoute(reconnectPolicy.onLinkLost())
        onStatusChanged()
        if (!stopRequested) handler.postDelayed({ connectInternal() }, RECONNECT_DELAY_MS)
    }

    private fun applyRoute(route: MedtrumReconnectPolicy.Route) {
        if (route == MedtrumReconnectPolicy.Route.SCAN) {
            activeDevice = null
        }
    }

    private fun closeGatt() {
        runCatching { bluetoothGatt?.disconnect() }
        runCatching { bluetoothGatt?.close() }
        bluetoothGatt = null
    }

    private fun resetSession() {
        charCgmData = null
        charCtrlPoint = null
        pendingCccd = null
        authSession = null
        pendingCalibrationMgdl = null
        authAccepted = false
        sensorPhase = null
        synchronized(stateLock) {
            txQueue.clear()
            txInFlight = false
            rxBuffer.reset()
            rxExpected = -1
        }
    }
}