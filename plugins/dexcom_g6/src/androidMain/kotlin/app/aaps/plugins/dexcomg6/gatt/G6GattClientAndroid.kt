package app.aaps.plugins.dexcomg6.gatt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import app.aaps.plugins.dexcomg6.G6Characteristic
import app.aaps.plugins.dexcomg6.G6Log
import app.aaps.plugins.dexcomg6.G6LogMarkers
import app.aaps.plugins.dexcomg6.radio.G6GattClient
import app.aaps.plugins.dexcomg6.radio.G6Packet
import app.aaps.plugins.dexcomg6.radio.G6RadioUuids
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.Volatile

/**
 * Android GATT client for a G6-family transmitter.
 *
 * Callbacks run on a private handler thread, not on the thread that calls [connect].
 * Calling [connect] from the main thread would otherwise deadlock: the main looper cannot
 * deliver the callback while it is blocked on the connect latch.
 *
 * Writes use the default write type (write with response). A write without response is
 * easy for this transmitter to ignore.
 *
 * [connect] subscribes to authentication only. Control and backfill come in [openControl], after
 * the authentication and the bond, as CGMBLEKit does: the control characteristic needs an
 * encrypted link, and subscribing to it before the bond can fail on a first pairing.
 *
 * Bonding uses `createBond(TRANSPORT_LE)`. On some phones a bond fails while notifications
 * are enabled, so the subscriptions are taken down before the bond and put back after it.
 *
 * ⚠️ ASYNC IMPACT: [connect], [write], [awaitPacket] and [awaitBondComplete] block the caller.
 * The callback thread must not call them.
 */
@SuppressLint("MissingPermission")
class G6GattClientAndroid(context: Context) : G6GattClient {

    private val appContext = context.applicationContext
    private val bluetoothManager =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    private val callbackThread = HandlerThread("G6Gatt").apply { start() }
    private val callbackHandler = Handler(callbackThread.looper)

    private val opLock = Any()
    private val opLatch = OpLatch()
    private val readyLatch = OpLatch()
    private val inbound = LinkedBlockingQueue<Inbound>()

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var device: BluetoothDevice? = null
    @Volatile private var connected = false
    @Volatile private var lastStatus: Int? = null
    @Volatile private var setup = Setup.NONE
    @Volatile private var discoverStarted = false
    @Volatile private var controlOpen = false

    private var authChar: BluetoothGattCharacteristic? = null
    private var controlChar: BluetoothGattCharacteristic? = null
    private var backfillChar: BluetoothGattCharacteristic? = null
    private var authIndicate = true
    private var controlIndicate = true

    private var bondLatch: CountDownLatch? = null
    private var bondReceiver: BroadcastReceiver? = null

    private enum class Setup { NONE, AUTH, DONE }

    private sealed class Inbound {
        class Packet(val packet: G6Packet) : Inbound()
        data object Closed : Inbound()
    }

    override fun connect(deviceAddress: String) {
        disconnectInternal(poison = false)
        settleAfterClose()
        val adapter = bluetoothManager.adapter
        if (adapter == null || !adapter.isEnabled) error("G6_GATT: Bluetooth is off")
        val remote = try {
            adapter.getRemoteDevice(deviceAddress)
        } catch (_: IllegalArgumentException) {
            error("G6_GATT: bad address")
        }
        device = remote
        discoverStarted = false
        controlOpen = false
        setup = Setup.NONE
        inbound.clear()
        readyLatch.reset()
        val opened = remote.connectGatt(
            appContext,
            false,
            callback,
            BluetoothDevice.TRANSPORT_LE,
            BluetoothDevice.PHY_LE_1M,
            callbackHandler,
        )
        gatt = opened ?: error("G6_GATT: connectGatt returned null")
        if (!readyLatch.await(CONNECT_TIMEOUT_MS)) {
            disconnectInternal(poison = true)
            error("G6_GATT: connect timeout ${CONNECT_TIMEOUT_MS}ms")
        }
        readyLatch.error?.let {
            disconnectInternal(poison = true)
            error("G6_GATT: $it")
        }
        inbound.clear()
        G6Log.i("${G6LogMarkers.SESSION}: GATT ready")
    }

    override fun openControl() {
        if (controlOpen) return
        val current = gatt ?: error("G6_GATT: not connected")
        if (controlChar == null) error("G6_GATT: missing CONTROL")
        blockingSubscribe(current, controlChar, controlIndicate)
        blockingSubscribe(current, backfillChar, indicate = false)
        controlOpen = true
        G6Log.i("${G6LogMarkers.SESSION}: control and backfill subscribed")
    }

    override fun disconnect() {
        disconnectInternal(poison = true)
    }

    override fun isConnected(): Boolean = connected && gatt != null

    override fun lastLinkDownStatus(): Int? = lastStatus

    override fun write(characteristic: G6Characteristic, bytes: ByteArray) {
        val current = gatt ?: error("G6_GATT: not connected")
        val target = when (characteristic) {
            G6Characteristic.AUTHENTICATION -> authChar
            G6Characteristic.CONTROL -> controlChar
            G6Characteristic.BACKFILL -> backfillChar
            G6Characteristic.COMMUNICATION -> null
        } ?: error("G6_GATT: missing ${characteristic.name}")
        synchronized(opLock) {
            opLatch.reset()
            val submitted = writeCharacteristic(current, target, bytes)
            if (!submitted) error("G6_GATT: write ${characteristic.name} was not submitted")
            if (!opLatch.await(OP_TIMEOUT_MS)) error("G6_GATT: write ${characteristic.name} timeout")
            opLatch.error?.let { error("G6_GATT: write ${characteristic.name} $it") }
        }
        G6Log.d("${G6LogMarkers.SESSION}: wrote ${characteristic.name} ${bytes.size}b")
    }

    override fun awaitPacket(timeoutMs: Long): G6Packet? {
        val item = inbound.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: return null
        return when (item) {
            is Inbound.Packet -> item.packet
            Inbound.Closed -> null
        }
    }

    override fun isBonded(): Boolean = device?.bondState == BluetoothDevice.BOND_BONDED

    override fun createBond(): Boolean {
        val remote = device ?: error("G6_GATT: no device to bond")
        ensureBondReceiver()
        if (bondLatch == null) bondLatch = CountDownLatch(1)
        if (remote.bondState == BluetoothDevice.BOND_BONDED) {
            bondLatch?.countDown()
            return true
        }
        tearDownSubscriptions()
        G6Log.i("${G6LogMarkers.SESSION}: createBond TRANSPORT_LE")
        return createBondLe(remote)
    }

    override fun awaitBondComplete(timeoutMs: Long): Boolean {
        ensureBondReceiver()
        val latch = bondLatch ?: CountDownLatch(1).also { bondLatch = it }
        if (isBonded()) {
            restoreSubscriptions()
            return true
        }
        val finished = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        val bonded = isBonded()
        if (bonded) restoreSubscriptions()
        if (!finished) G6Log.w("${G6LogMarkers.SESSION}: bond timed out after ${timeoutMs}ms")
        return bonded
    }

    override fun removeBond(): Boolean {
        val remote = device ?: return false
        if (remote.bondState == BluetoothDevice.BOND_NONE) return true
        return try {
            val method = remote.javaClass.getMethod("removeBond")
            val removed = method.invoke(remote) as Boolean
            G6Log.i("${G6LogMarkers.SESSION}: removeBond result=$removed")
            removed
        } catch (error: Throwable) {
            G6Log.e("${G6LogMarkers.ERROR}: removeBond failed: ${error.message}", error)
            false
        }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (!isCurrent(g)) return
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected = true
                G6Log.i("${G6LogMarkers.SESSION}: connected, requesting MTU ${G6RadioUuids.DEFAULT_MTU}")
                if (!g.requestMtu(G6RadioUuids.DEFAULT_MTU)) discover(g)
                return
            }
            if (newState != BluetoothProfile.STATE_DISCONNECTED && newState != BluetoothProfile.STATE_CONNECTED) {
                return
            }
            lastStatus = status
            connected = false
            G6Log.w("${G6LogMarkers.SESSION}: link down state=$newState status=$status")
            readyLatch.fail("disconnected status=$status")
            opLatch.fail("disconnected status=$status")
            poison()
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (!isCurrent(g)) return
            G6Log.i("${G6LogMarkers.SESSION}: mtu=$mtu status=$status")
            discover(g)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (!isCurrent(g)) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                readyLatch.fail("discover status=$status")
                return
            }
            val service = g.getService(G6GattUuids.CgmService)
            if (service == null) {
                readyLatch.fail("CGM service missing")
                return
            }
            authChar = service.getCharacteristic(G6GattUuids.Authentication)
            controlChar = service.getCharacteristic(G6GattUuids.Control)
            backfillChar = service.getCharacteristic(G6GattUuids.Backfill)
            if (authChar == null || controlChar == null) {
                readyLatch.fail("auth or control characteristic missing")
                return
            }
            authIndicate = indicates(authChar)
            controlIndicate = indicates(controlChar)
            setup = Setup.AUTH
            if (!submitSubscribe(g, authChar, authIndicate)) readyLatch.fail("auth subscribe failed")
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (!isCurrent(g)) return
            if (setup != Setup.DONE && setup != Setup.NONE) {
                advanceSetup(g, status)
            } else {
                if (status == BluetoothGatt.GATT_SUCCESS) opLatch.complete() else opLatch.fail("descriptor status=$status")
            }
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (!isCurrent(g)) return
            if (status == BluetoothGatt.GATT_SUCCESS) opLatch.complete() else opLatch.fail("status=$status")
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (!isCurrent(g)) return
            @Suppress("DEPRECATION")
            offer(characteristic.uuid, characteristic.value)
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (!isCurrent(g)) return
            offer(characteristic.uuid, value)
        }
    }

    private fun discover(g: BluetoothGatt) {
        if (discoverStarted) return
        discoverStarted = true
        g.discoverServices()
    }

    private fun advanceSetup(g: BluetoothGatt, status: Int) {
        if (status != BluetoothGatt.GATT_SUCCESS) {
            readyLatch.fail("subscribe status=$status phase=$setup")
            setup = Setup.DONE
            return
        }
        when (setup) {
            Setup.AUTH -> {
                setup = Setup.DONE
                readyLatch.complete()
            }
            Setup.NONE, Setup.DONE -> opLatch.complete()
        }
    }

    private fun submitSubscribe(
        g: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic?,
        indicate: Boolean,
    ): Boolean {
        val target = characteristic ?: return false
        g.setCharacteristicNotification(target, true)
        val value = if (indicate) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        return submitCccd(g, target, value)
    }

    private fun submitCccd(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray): Boolean {
        val descriptor = characteristic.getDescriptor(G6GattUuids.Cccd) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val status = g.writeDescriptor(descriptor, value)
            status == BluetoothStatusCodes.SUCCESS || status == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = value
            @Suppress("DEPRECATION")
            g.writeDescriptor(descriptor)
        }
    }

    private fun writeCharacteristic(
        g: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        bytes: ByteArray,
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val status = g.writeCharacteristic(characteristic, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
            status == BluetoothStatusCodes.SUCCESS || status == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = bytes
            @Suppress("DEPRECATION")
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            @Suppress("DEPRECATION")
            g.writeCharacteristic(characteristic)
        }
    }

    private fun offer(uuid: UUID, value: ByteArray?) {
        if (value == null) return
        val characteristic = when (uuid) {
            G6GattUuids.Authentication -> G6Characteristic.AUTHENTICATION
            G6GattUuids.Control -> G6Characteristic.CONTROL
            G6GattUuids.Backfill -> G6Characteristic.BACKFILL
            G6GattUuids.Communication -> G6Characteristic.COMMUNICATION
            else -> return
        }
        inbound.offer(Inbound.Packet(G6Packet(characteristic, value.copyOf())))
    }

    private fun indicates(characteristic: BluetoothGattCharacteristic?): Boolean {
        val properties = characteristic?.properties ?: return true
        return properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
    }

    private fun tearDownSubscriptions() {
        val current = gatt ?: return
        val subscribed = if (controlOpen) listOf(authChar, controlChar, backfillChar) else listOf(authChar)
        subscribed.forEach { characteristic ->
            if (characteristic == null) return@forEach
            try {
                current.setCharacteristicNotification(characteristic, false)
                blockingCccd(current, characteristic, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
            } catch (error: Exception) {
                G6Log.w("${G6LogMarkers.SESSION}: subscription teardown ${error.message}")
            }
        }
    }

    private fun restoreSubscriptions() {
        val current = gatt ?: return
        try {
            blockingSubscribe(current, authChar, authIndicate)
            if (controlOpen) {
                blockingSubscribe(current, controlChar, controlIndicate)
                blockingSubscribe(current, backfillChar, indicate = false)
            }
            G6Log.i("${G6LogMarkers.SESSION}: subscriptions restored after bond")
        } catch (error: Exception) {
            G6Log.e("${G6LogMarkers.ERROR}: restore subscriptions failed: ${error.message}", error)
        }
    }

    private fun blockingSubscribe(
        g: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic?,
        indicate: Boolean,
    ) {
        val target = characteristic ?: return
        val value = if (indicate) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        g.setCharacteristicNotification(target, true)
        blockingCccd(g, target, value)
    }

    private fun blockingCccd(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        synchronized(opLock) {
            opLatch.reset()
            if (!submitCccd(g, characteristic, value)) error("G6_GATT: CCCD submit failed")
            if (!opLatch.await(OP_TIMEOUT_MS)) error("G6_GATT: CCCD timeout")
            opLatch.error?.let { error("G6_GATT: CCCD $it") }
        }
    }

    private fun createBondLe(remote: BluetoothDevice): Boolean {
        return try {
            val method = remote.javaClass.getMethod("createBond", Int::class.javaPrimitiveType)
            val started = method.invoke(remote, BluetoothDevice.TRANSPORT_LE) as Boolean
            if (started) true else remote.createBond()
        } catch (error: Throwable) {
            G6Log.w("${G6LogMarkers.SESSION}: createBond(TRANSPORT_LE) unavailable: ${error.message}")
            remote.createBond()
        }
    }

    private fun ensureBondReceiver() {
        if (bondReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                val extra = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                } ?: return
                val ours = device ?: return
                if (extra.address != ours.address) return
                val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                if (state == BluetoothDevice.BOND_BONDED || state == BluetoothDevice.BOND_NONE) {
                    bondLatch?.countDown()
                }
            }
        }
        bondReceiver = receiver
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(receiver, filter)
        }
    }

    private fun unregisterBondReceiver() {
        val receiver = bondReceiver ?: return
        bondReceiver = null
        try {
            appContext.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun poison() {
        inbound.clear()
        inbound.offer(Inbound.Closed)
    }

    private fun disconnectInternal(poison: Boolean) {
        connected = false
        controlOpen = false
        setup = Setup.NONE
        bondLatch?.countDown()
        unregisterBondReceiver()
        if (poison) poison()
        opLatch.fail("disconnected")
        readyLatch.fail("disconnected")
        val closing = gatt
        gatt = null
        refresh(closing)
        try {
            closing?.disconnect()
        } catch (_: Throwable) {
        }
        try {
            closing?.close()
        } catch (_: Throwable) {
        }
        authChar = null
        controlChar = null
        backfillChar = null
        if (closing != null) lastCloseMs.set(SystemClock.elapsedRealtime())
    }

    private fun refresh(closing: BluetoothGatt?) {
        if (closing == null) return
        try {
            val method = closing.javaClass.getMethod("refresh")
            method.invoke(closing)
        } catch (_: Throwable) {
        }
    }

    private fun settleAfterClose() {
        val closedAt = lastCloseMs.get()
        if (closedAt == 0L) return
        val elapsed = SystemClock.elapsedRealtime() - closedAt
        val remaining = POST_CLOSE_SETTLE_MS - elapsed
        if (remaining > 0) Thread.sleep(remaining)
    }

    private fun isCurrent(g: BluetoothGatt): Boolean = g === gatt

    private class OpLatch {
        @Volatile var error: String? = null
            private set
        private var latch = CountDownLatch(1)

        fun reset() {
            error = null
            latch = CountDownLatch(1)
        }

        fun complete() {
            latch.countDown()
        }

        fun fail(message: String) {
            error = message
            latch.countDown()
        }

        fun await(timeoutMs: Long): Boolean = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val OP_TIMEOUT_MS = 8_000L
        private const val POST_CLOSE_SETTLE_MS = 250L
        private val lastCloseMs = AtomicLong(0L)
    }
}
