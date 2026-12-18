package app.aaps.pump.omnipod.dashctl.android.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.ble.session.BleAdapterState
import app.aaps.core.interfaces.pump.ble.session.BleCentral
import app.aaps.core.interfaces.pump.ble.session.BleCentralEvent
import app.aaps.core.interfaces.pump.ble.session.BleCharProperty
import app.aaps.core.interfaces.pump.ble.session.BleGattCharacteristic
import app.aaps.core.interfaces.pump.ble.session.BleGattService
import app.aaps.pump.omnipod.dashctl.comm.io.sameUuid
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/**
 * A [BleCentral] on Android `BluetoothGatt`, with the behaviour of `CoreBluetoothCentral` on the
 * iPhone, so the shared Dash link code (`DashHeldConnection`, `DashBleLink`) runs the same on both
 * phones:
 *
 * - **One radio thread.** Every call of this central runs on its own thread [name] and the caller
 *   waits for it, as `QueuedBleCentral` does on the CoreBluetooth queue. Every GATT and scan callback
 *   is posted to that thread before it becomes an event, so [events] always runs there, one event
 *   after the other. [postAfter] runs a block on it later.
 * - **One GATT operation at a time, queued.** Android refuses a second operation while one runs,
 *   CoreBluetooth queues them. So a write, a descriptor write, a service discovery and the MTU request
 *   go into one queue per link and start one by one. A call returns true once its operation is queued.
 *   An operation with no answer after [OPERATION_TIMEOUT_MS] cuts the link: a GATT stack that lost an
 *   answer does not come back by itself.
 * - **A write without response** has no event, as on iOS. It counts as sent once Android took it;
 *   [canSendWriteWithoutResponse] is false while any operation of the link is queued or running,
 *   which is the flow control `DashBleLink` waits on.
 * - **The link is up after the MTU.** With [requestedMtu], the link is reported up
 *   ([BleCentralEvent.Link] connected) only after Android answered the MTU request, or after
 *   [MTU_TIMEOUT_MS]. iOS negotiates the MTU by itself before `didConnect`; the Omnipod 5 needs a large
 *   one (milos/o5 `O5Connection`: 512 asked, 247 needed).
 * - **Connect** is `connectGatt(autoConnect = false, TRANSPORT_LE)`, as milos/o5. Android gives up after
 *   about 30 s (status 133); that comes as a [BleCentralEvent.Link] not connected, and the held
 *   connection asks again. Two connects to one pod start at least [MIN_CONNECT_SPACING_MS] apart, so a
 *   connect that fails at once cannot become a busy loop.
 * - **Cancel** of a link that is up is `disconnect()`, and its event comes as on iOS. Cancel of a
 *   connect that is not up yet closes it with no event, as iOS cancels a pending connect.
 * - **Ids** are the Bluetooth addresses (iOS: the peripheral UUID). Nothing is restored on Android:
 *   the death of the process closes every GATT, so [BleCentralEvent.Restored] never comes.
 * - **No permission** (Android 12+ `BLUETOOTH_CONNECT` / `BLUETOOTH_SCAN`) is the adapter state
 *   [BleAdapterState.Unauthorized]; a call then does nothing and says so with
 *   [BleCentralEvent.OperationFailed].
 *
 * Building it does not touch the radio. [open] registers the adapter state receiver and reports the
 * state. Set [events] before [open].
 */
@SuppressLint("MissingPermission") // Every Bluetooth call checks the permission first (hasPermissions) or catches SecurityException.
class AndroidBleCentral(
    private val context: Context,
    private val aapsLogger: AAPSLogger,
    name: String,
    /** The ATT MTU asked after each connect, before the link is reported up. Null: none is asked. */
    private val requestedMtu: Int? = null,
) : BleCentral {

    private val thread = HandlerThread(name).apply { start() }
    private val handler = Handler(thread.looper)

    /** Gets every event, on the radio thread. Set it before [open]. */
    @Volatile
    var events: ((BleCentralEvent) -> Unit)? = null

    // Everything below is touched on the radio thread only.
    private val links = mutableMapOf<String, Link>()
    private val pendingConnects = mutableMapOf<String, Runnable>()
    private val lastConnectStart = mutableMapOf<String, Long>()
    private var scanCallback: ScanCallback? = null
    private var stateReceiver: BroadcastReceiver? = null

    private val adapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    /** Starts watching the adapter state and reports it. A second call does nothing. */
    fun open() = onRadio {
        if (stateReceiver != null) return@onRadio
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                handler.post { onAdapterStateChanged() }
            }
        }
        context.registerReceiver(receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), null, handler, Context.RECEIVER_NOT_EXPORTED)
        stateReceiver = receiver
        emit(BleCentralEvent.AdapterState(currentAdapterState()))
    }

    /** Runs [block] on the radio thread after [millis], without blocking the caller. */
    fun postAfter(millis: Long, block: () -> Unit) {
        handler.postDelayed(block, millis)
    }

    /** True when the link to [id] is up (connected, and its MTU asked when [requestedMtu] is set). */
    fun isPeripheralConnected(id: String): Boolean = onRadio { links[id]?.up == true }

    override fun adapterState(): BleAdapterState = onRadio { currentAdapterState() }

    override fun startScan() = startScan(emptyList())

    override fun startScan(serviceUuids: List<String>) = onRadio {
        if (!ready("scan")) return@onRadio
        val scanner = adapter?.bluetoothLeScanner ?: return@onRadio failed("scan", "no LE scanner")
        // Never two scans: a callback that is not stopped scans for ever (the Medtrum leak).
        stopScanOnRadio()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post { if (scanCallback === this) emitScanResult(result) }
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                handler.post { if (scanCallback === this) results.forEach { emitScanResult(it) } }
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    if (scanCallback === this) scanCallback = null
                    emit(BleCentralEvent.ScanFailed("Android scan failed, error $errorCode"))
                }
            }
        }
        val filters = serviceUuids.map { ScanFilter.Builder().setServiceUuid(ParcelUuid(UUID.fromString(expand(it)))).build() }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(filters, settings, callback)
            scanCallback = callback
        } catch (e: SecurityException) {
            failed("scan", "no permission: ${e.message}")
        }
    }

    override fun stopScan() = onRadio { stopScanOnRadio() }

    override fun connect(id: String): Boolean = connect(id, startDelaySeconds = 0)

    override fun connect(id: String, startDelaySeconds: Int): Boolean = onRadio {
        if (!ready("connect")) return@onRadio false
        if (!BluetoothAdapter.checkBluetoothAddress(id)) return@onRadio failed("connect", "not a Bluetooth address: $id").let { false }
        // A connect already open or a link already up: nothing more to do, as CoreBluetooth keeps one.
        if (links.containsKey(id) || pendingConnects.containsKey(id)) return@onRadio true
        val sinceLast = SystemClock.elapsedRealtime() - (lastConnectStart[id] ?: 0L)
        val delayMs = maxOf(startDelaySeconds * 1_000L, MIN_CONNECT_SPACING_MS - sinceLast, 0L)
        if (delayMs == 0L) return@onRadio startConnect(id)
        val start = Runnable {
            pendingConnects.remove(id)
            startConnect(id)
        }
        pendingConnects[id] = start
        handler.postDelayed(start, delayMs)
        true
    }

    override fun cancel(id: String) = onRadio { cancelOnRadio(id, forget = false) }

    override fun release(id: String) = onRadio { cancelOnRadio(id, forget = true) }

    override fun discoverServices(id: String) = onRadio {
        val link = links[id]?.takeIf { it.up } ?: return@onRadio
        enqueue(link, Operation.DiscoverServices)
    }

    override fun discoverCharacteristics(id: String, serviceUuid: String) = onRadio {
        val link = links[id]?.takeIf { it.up } ?: return@onRadio
        // Android found the characteristics with the services. The event comes after this call
        // returns, as the CoreBluetooth delegate call does.
        val service = link.gatt.services.firstOrNull { sameUuid(it.uuid.toString(), serviceUuid) } ?: return@onRadio
        handler.post { emit(BleCentralEvent.Characteristics(id, serviceUuid, service.characteristics.map { it.toShared() }, status = 0)) }
    }

    override fun write(id: String, characteristicUuid: String, data: ByteArray, withResponse: Boolean): Boolean = onRadio {
        val link = links[id]?.takeIf { it.up } ?: return@onRadio false
        val characteristic = link.characteristic(characteristicUuid) ?: return@onRadio false
        enqueue(link, Operation.Write(characteristic, data.copyOf(), withResponse))
        true
    }

    override fun canSendWriteWithoutResponse(id: String): Boolean = onRadio {
        val link = links[id] ?: return@onRadio false
        link.up && link.running == null && link.queue.isEmpty()
    }

    override fun maximumWriteValueLength(id: String, withResponse: Boolean): Int? = onRadio {
        val link = links[id]?.takeIf { it.up } ?: return@onRadio null
        // With response Android splits a long value itself (a long write), as iOS answers 512.
        if (withResponse) MAX_ATTRIBUTE_LENGTH else link.mtu - ATT_HEADER
    }

    override fun enableNotify(id: String, characteristicUuid: String, indicate: Boolean): Boolean = onRadio {
        val link = links[id]?.takeIf { it.up } ?: return@onRadio false
        val characteristic = link.characteristic(characteristicUuid) ?: return@onRadio false
        val descriptor = characteristic.getDescriptor(CCC_DESCRIPTOR) ?: return@onRadio false
        val local = try {
            link.gatt.setCharacteristicNotification(characteristic, true)
        } catch (e: SecurityException) {
            false
        }
        if (!local) return@onRadio false
        val value = if (indicate) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        enqueue(link, Operation.WriteDescriptor(descriptor, value))
        true
    }

    override fun disableNotify(id: String, characteristicUuid: String): Boolean = onRadio {
        val link = links[id]?.takeIf { it.up } ?: return@onRadio false
        val characteristic = link.characteristic(characteristicUuid) ?: return@onRadio false
        val descriptor = characteristic.getDescriptor(CCC_DESCRIPTOR) ?: return@onRadio false
        val local = try {
            link.gatt.setCharacteristicNotification(characteristic, false)
        } catch (e: SecurityException) {
            false
        }
        if (!local) return@onRadio false
        enqueue(link, Operation.WriteDescriptor(descriptor, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE))
        true
    }

    override fun cachedName(id: String): String? = onRadio {
        if (!hasPermissions()) return@onRadio null
        try {
            links[id]?.gatt?.device?.name ?: adapter?.getRemoteDevice(id)?.name
        } catch (e: Exception) {
            null
        }
    }

    // ---- the radio thread ----

    private class Link(val gatt: BluetoothGatt) {

        /** Android reported the link connected. */
        var connected = false

        /** Reported up to the driver: connected, and the MTU asked when one is asked. */
        var up = false
        var mtu = DEFAULT_MTU
        val queue = ArrayDeque<Operation>()
        var running: Operation? = null
        var runningTimeout: Runnable? = null
        var mtuTimeout: Runnable? = null

        fun characteristic(uuid: String): BluetoothGattCharacteristic? =
            gatt.services.asSequence().flatMap { it.characteristics.asSequence() }.firstOrNull { sameUuid(it.uuid.toString(), uuid) }
    }

    private sealed class Operation {
        data object DiscoverServices : Operation()
        class Write(val characteristic: BluetoothGattCharacteristic, val data: ByteArray, val withResponse: Boolean) : Operation()
        class WriteDescriptor(val descriptor: BluetoothGattDescriptor, val value: ByteArray) : Operation()
        class RequestMtu(val mtu: Int) : Operation()

        val label: String
            get() = when (this) {
                DiscoverServices   -> "discover services"
                is Write           -> if (withResponse) "write" else "write without response"
                is WriteDescriptor -> "write descriptor"
                is RequestMtu      -> "request MTU"
            }
    }

    private fun startConnect(id: String): Boolean {
        val device: BluetoothDevice = try {
            adapter?.getRemoteDevice(id)
        } catch (e: IllegalArgumentException) {
            null
        } ?: return failed("connect", "unknown device $id").let { false }
        lastConnectStart[id] = SystemClock.elapsedRealtime()
        val gatt = try {
            device.connectGatt(context, false, GattCallback(id), BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            null
        } ?: return failed("connect", "connectGatt refused for $id").let { false }
        links[id] = Link(gatt)
        aapsLogger.debug(LTag.PUMPBTCOMM, "Android BLE: connect asked for $id")
        return true
    }

    private fun cancelOnRadio(id: String, forget: Boolean) {
        pendingConnects.remove(id)?.let { handler.removeCallbacks(it) }
        val link = links[id] ?: return
        if (link.connected) {
            // The event comes from onConnectionStateChange, as didDisconnect on iOS. Should Android
            // never answer, the link is closed and the event given after DISCONNECT_FALLBACK_MS.
            try {
                link.gatt.disconnect()
            } catch (e: SecurityException) {
                // closed below by the fallback
            }
            handler.postDelayed({ if (links[id] === link) closeLink(id, link, status = 0, report = true) }, DISCONNECT_FALLBACK_MS)
        } else {
            // A connect that is not up: cancelled with no event, as iOS cancels a pending connect.
            closeLink(id, link, status = 0, report = false)
        }
        if (forget) lastConnectStart.remove(id)
    }

    private fun closeLink(id: String, link: Link, status: Int, report: Boolean) {
        if (links[id] !== link) return
        links.remove(id)
        link.runningTimeout?.let { handler.removeCallbacks(it) }
        link.mtuTimeout?.let { handler.removeCallbacks(it) }
        link.queue.clear()
        link.running = null
        try {
            link.gatt.close()
        } catch (e: SecurityException) {
            // nothing more to do
        }
        if (report) emit(BleCentralEvent.Link(id, connected = false, status = status))
    }

    private fun enqueue(link: Link, operation: Operation) {
        link.queue.addLast(operation)
        if (link.running == null) startNext(link)
    }

    private fun startNext(link: Link) {
        val id = links.entries.firstOrNull { it.value === link }?.key ?: return
        val operation = link.queue.removeFirstOrNull() ?: return
        link.running = operation
        val started = try {
            when (operation) {
                Operation.DiscoverServices   -> link.gatt.discoverServices()
                is Operation.RequestMtu      -> link.gatt.requestMtu(operation.mtu)
                is Operation.Write           -> writeCharacteristic(link.gatt, operation)
                is Operation.WriteDescriptor -> writeDescriptor(link.gatt, operation)
            }
        } catch (e: SecurityException) {
            false
        }
        if (!started) {
            finish(id, link, operation, status = GATT_FAILURE)
            return
        }
        val timeout = Runnable {
            if (links[id] === link && link.running === operation) {
                emit(BleCentralEvent.OperationFailed(operation.label, "no answer from Android after $OPERATION_TIMEOUT_MS ms on $id: link cut"))
                cancelOnRadio(id, forget = false)
            }
        }
        link.runningTimeout = timeout
        handler.postDelayed(timeout, OPERATION_TIMEOUT_MS)
    }

    /** Ends [operation] with [status]: gives its event, then starts the next one. */
    private fun finish(id: String, link: Link, operation: Operation, status: Int) {
        if (link.running !== operation) return
        link.running = null
        link.runningTimeout?.let { handler.removeCallbacks(it) }
        link.runningTimeout = null
        when (operation) {
            Operation.DiscoverServices   ->
                emit(BleCentralEvent.Services(id, if (status == 0) link.gatt.services.map { it.toShared() } else emptyList(), status))

            is Operation.Write           ->
                // As iOS: only a write with response has an event. A failed write without response is
                // still said, so a lost packet is never silent.
                if (operation.withResponse) emit(BleCentralEvent.Written(id, operation.characteristic.uuid.toString(), status))
                else if (status != 0) emit(BleCentralEvent.OperationFailed(operation.label, "${operation.characteristic.uuid} status $status"))

            is Operation.WriteDescriptor -> emit(BleCentralEvent.DescriptorWritten(id, operation.descriptor.uuid.toString(), status))
            is Operation.RequestMtu      -> reportUp(id, link)
        }
        if (links[id] === link) startNext(link)
    }

    /** Reports the link up, once: after the MTU when one is asked. */
    private fun reportUp(id: String, link: Link) {
        if (link.up || links[id] !== link) return
        link.mtuTimeout?.let { handler.removeCallbacks(it) }
        link.mtuTimeout = null
        link.up = true
        aapsLogger.debug(LTag.PUMPBTCOMM, "Android BLE: link up to $id, MTU ${link.mtu}")
        emit(BleCentralEvent.Link(id, connected = true, status = 0))
    }

    @Suppress("DEPRECATION") // The value-in-the-call forms are Android 13+; minSdk is 31.
    private fun writeCharacteristic(gatt: BluetoothGatt, operation: Operation.Write): Boolean {
        val type = if (operation.withResponse) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(operation.characteristic, operation.data, type) == BluetoothStatusCodes.SUCCESS
        } else {
            operation.characteristic.writeType = type
            operation.characteristic.value = operation.data
            gatt.writeCharacteristic(operation.characteristic)
        }
    }

    @Suppress("DEPRECATION") // As writeCharacteristic.
    private fun writeDescriptor(gatt: BluetoothGatt, operation: Operation.WriteDescriptor): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(operation.descriptor, operation.value) == BluetoothStatusCodes.SUCCESS
        } else {
            operation.descriptor.value = operation.value
            gatt.writeDescriptor(operation.descriptor)
        }

    /** The GATT callbacks of one link. Each one is posted to the radio thread. */
    private inner class GattCallback(private val id: String) : BluetoothGattCallback() {

        private fun mine(gatt: BluetoothGatt, block: (Link) -> Unit) {
            handler.post { links[id]?.takeIf { it.gatt === gatt }?.let(block) }
        }

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) = mine(gatt) { link ->
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                link.connected = true
                val mtu = requestedMtu
                if (mtu == null) {
                    reportUp(id, link)
                } else {
                    // Up after the MTU answer, or after MTU_TIMEOUT_MS with the MTU Android has.
                    val timeout = Runnable {
                        aapsLogger.warn(LTag.PUMPBTCOMM, "Android BLE: no MTU answer from $id after $MTU_TIMEOUT_MS ms, MTU ${link.mtu}")
                        link.running?.let { if (it is Operation.RequestMtu) finish(id, link, it, status = 0) } ?: reportUp(id, link)
                    }
                    link.mtuTimeout = timeout
                    handler.postDelayed(timeout, MTU_TIMEOUT_MS)
                    enqueue(link, Operation.RequestMtu(mtu))
                }
            } else {
                // Down, or a connect that failed (133 after about 30 s). Reported when the driver knew
                // the link or asked for it; the driver asks again.
                aapsLogger.debug(LTag.PUMPBTCOMM, "Android BLE: link to $id down, status $status")
                closeLink(id, link, status = status, report = true)
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) = mine(gatt) { link ->
            if (status == BluetoothGatt.GATT_SUCCESS) link.mtu = mtu
            if (mtu < (requestedMtu ?: 0)) aapsLogger.warn(LTag.PUMPBTCOMM, "Android BLE: MTU $mtu from $id, $requestedMtu asked")
            link.running?.let { if (it is Operation.RequestMtu) finish(id, link, it, status) }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = mine(gatt) { link ->
            link.running?.let { if (it is Operation.DiscoverServices) finish(id, link, it, status) }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) = mine(gatt) { link ->
            link.running?.let { if (it is Operation.Write && it.characteristic === characteristic) finish(id, link, it, status) }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) = mine(gatt) { link ->
            link.running?.let { if (it is Operation.WriteDescriptor && it.descriptor === descriptor) finish(id, link, it, status) }
        }

        // Android 13+ calls this one only.
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            val copy = value.copyOf()
            mine(gatt) { emit(BleCentralEvent.Value(id, characteristic.uuid.toString(), copy)) }
        }

        @Deprecated("Android 12 and older")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            val copy = characteristic.value?.copyOf() ?: return
            mine(gatt) { emit(BleCentralEvent.Value(id, characteristic.uuid.toString(), copy)) }
        }
    }

    private fun onAdapterStateChanged() {
        val state = currentAdapterState()
        if (state != BleAdapterState.PoweredOn) {
            // Android does not always give the drop of each link when the radio goes off; the shared
            // code counts every link as lost on this state, as on iOS. Close them, with no event.
            links.toList().forEach { (id, link) -> closeLink(id, link, status = 0, report = false) }
            pendingConnects.values.forEach { handler.removeCallbacks(it) }
            pendingConnects.clear()
            scanCallback = null
        }
        emit(BleCentralEvent.AdapterState(state))
    }

    private fun stopScanOnRadio() {
        val callback = scanCallback ?: return
        scanCallback = null
        try {
            adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (e: Exception) {
            // Bluetooth went off: the scan is gone with it.
        }
    }

    private fun emitScanResult(result: ScanResult) {
        val record = result.scanRecord
        val name = try {
            record?.deviceName ?: result.device.name
        } catch (e: SecurityException) {
            null
        }
        // As CoreBluetooth gives the manufacturer data: the company id (little endian), then the data.
        val manufacturer = record?.manufacturerSpecificData?.takeIf { it.size() > 0 }?.let { data ->
            val company = data.keyAt(0)
            byteArrayOf((company and 0xFF).toByte(), (company shr 8 and 0xFF).toByte()) + data.valueAt(0)
        }
        emit(
            BleCentralEvent.ScanResult(
                name = name?.takeIf { it.isNotEmpty() },
                id = result.device.address,
                advertisementBytes = manufacturer,
                serviceUuids = record?.serviceUuids.orEmpty().map { it.uuid.toString() },
                rssi = result.rssi,
            )
        )
    }

    private fun currentAdapterState(): BleAdapterState {
        val adapter = adapter ?: return BleAdapterState.Unsupported
        if (!hasPermissions()) return BleAdapterState.Unauthorized
        return when (adapter.state) {
            BluetoothAdapter.STATE_ON                                -> BleAdapterState.PoweredOn
            BluetoothAdapter.STATE_TURNING_ON, BluetoothAdapter.STATE_TURNING_OFF -> BleAdapterState.Resetting
            else                                                     -> BleAdapterState.PoweredOff
        }
    }

    private fun hasPermissions(): Boolean =
        listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** True when the radio can be used now; otherwise says why with an event. */
    private fun ready(operation: String): Boolean {
        val state = currentAdapterState()
        if (state == BleAdapterState.PoweredOn) return true
        failed(operation, "Bluetooth is $state")
        return false
    }

    private fun failed(operation: String, message: String): Unit = emit(BleCentralEvent.OperationFailed(operation, message))

    private fun emit(event: BleCentralEvent) {
        try {
            events?.invoke(event)
        } catch (e: Exception) {
            aapsLogger.error(LTag.PUMPBTCOMM, "Android BLE: the listener failed on $event", e)
        }
    }

    /** Runs [block] on the radio thread and waits for it; at once when already there. Its exception is thrown here. */
    private fun <T> onRadio(block: () -> T): T {
        if (Looper.myLooper() == thread.looper) return block()
        val task = FutureTask(block)
        handler.post(task)
        return try {
            task.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    private fun BluetoothGattService.toShared() =
        BleGattService(uuid.toString(), characteristics.map { it.toShared() })

    private fun BluetoothGattCharacteristic.toShared(): BleGattCharacteristic {
        val p = properties
        val set = buildSet {
            if (p and BluetoothGattCharacteristic.PROPERTY_READ != 0) add(BleCharProperty.Read)
            if (p and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add(BleCharProperty.Write)
            if (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add(BleCharProperty.WriteNoResponse)
            if (p and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add(BleCharProperty.Notify)
            if (p and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add(BleCharProperty.Indicate)
        }
        return BleGattCharacteristic(uuid.toString(), set)
    }

    private fun expand(uuid: String): String {
        val hex = uuid.lowercase()
        return when (hex.length) {
            4    -> "0000$hex-0000-1000-8000-00805f9b34fb"
            8    -> "$hex-0000-1000-8000-00805f9b34fb"
            else -> hex
        }
    }

    companion object {

        /** The CCC descriptor the notifications and indications are switched on with. */
        val CCC_DESCRIPTOR: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** A GATT operation with no answer after this cuts the link. */
        const val OPERATION_TIMEOUT_MS = 10_000L

        /** milos/o5 `O5Connection.MTU_NEGOTIATION_TIMEOUT_MS`. */
        const val MTU_TIMEOUT_MS = 5_000L

        /** Two connects to one device start at least this far apart. */
        const val MIN_CONNECT_SPACING_MS = 2_000L

        /** After `disconnect()` with no answer, the link is closed and reported down after this. */
        const val DISCONNECT_FALLBACK_MS = 3_000L

        /** The ATT MTU before any request. */
        const val DEFAULT_MTU = 23

        /** The ATT header of a write: MTU minus this is the value length. */
        const val ATT_HEADER = 3

        /** The longest attribute value (a long write), as iOS answers for a write with response. */
        const val MAX_ATTRIBUTE_LENGTH = 512

        /** `BluetoothGatt.GATT_FAILURE`. */
        const val GATT_FAILURE = 257
    }
}
