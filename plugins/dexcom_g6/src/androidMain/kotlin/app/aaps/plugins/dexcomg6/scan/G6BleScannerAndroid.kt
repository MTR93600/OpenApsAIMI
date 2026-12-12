package app.aaps.plugins.dexcomg6.scan

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import android.os.SystemClock
import app.aaps.plugins.dexcomg6.G6Log
import app.aaps.plugins.dexcomg6.G6LogMarkers
import app.aaps.plugins.dexcomg6.gatt.G6GattUuids
import app.aaps.plugins.dexcomg6.radio.G6BleScanner
import app.aaps.plugins.dexcomg6.radio.G6ScanHit
import app.aaps.plugins.dexcomg6.radio.G6ScanListener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.Volatile

/**
 * Android LE scanner for a G6-family transmitter.
 *
 * The scan is filtered on the FEBC advertisement service. That is the same filter iOS needs
 * in the background, and it is what still delivers results on Android while the screen is off.
 *
 * [awaitMatch] uses its own callback. A later [stopScan] ends that wait.
 *
 * Android silently stops delivering results to an app that starts more than five scans in
 * thirty seconds. Every [awaitMatch] start therefore books a slot through [reserveScanStart]
 * first, which returns 0 when the start is booked, or how long to wait. The plugin passes the
 * budget it shares with the Dexcom ONE+ driver, so the two cannot burn the quota together.
 *
 * Before scanning, [awaitMatch] looks at the devices the phone already holds connected. A
 * transmitter connected by the official Dexcom app does not advertise, but this app can share
 * that link (Trio does the same with `retrieveConnectedPeripherals`).
 *
 * ⚠️ ASYNC IMPACT: [awaitMatch] blocks the caller. Scan results arrive on the binder thread.
 */
@SuppressLint("MissingPermission")
class G6BleScannerAndroid(
    context: Context,
    private val reserveScanStart: () -> Long = { 0L },
) : G6BleScanner {

    private val appContext = context.applicationContext
    private val bluetoothManager =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    @Volatile private var listener: G6ScanListener? = null
    @Volatile private var scanning = false
    @Volatile private var activeCallback: ScanCallback? = null
    @Volatile private var waitLatch: CountDownLatch? = null

    private val uiCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val hit = toHit(result) ?: return
            listener?.onDevice(hit)
        }

        override fun onScanFailed(errorCode: Int) {
            G6Log.e("${G6LogMarkers.SCAN}: failed errorCode=$errorCode")
            scanning = false
        }
    }

    override fun startScan(listener: G6ScanListener) {
        this.listener = listener
        val started = start(uiCallback)
        scanning = started
        if (started) G6Log.i("${G6LogMarkers.SCAN}: started")
    }

    override fun stopScan() {
        stop(uiCallback)
        stop(activeCallback)
        activeCallback = null
        scanning = false
        listener = null
        waitLatch?.countDown()
        G6Log.i("${G6LogMarkers.SCAN}: stopped")
    }

    override fun isScanning(): Boolean = scanning

    override fun awaitMatch(timeoutMs: Long, accept: (G6ScanHit) -> Boolean): G6ScanHit? {
        val found = AtomicReference<G6ScanHit?>(null)
        val latch = CountDownLatch(1)
        waitLatch = latch
        connectedMatch(accept)?.let { hit ->
            waitLatch = null
            G6Log.i("${G6LogMarkers.SCAN}: transmitter already connected to this phone, sharing the link")
            return hit
        }
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            val wait = reserveScanStart()
            if (wait <= 0L) break
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0L) {
                G6Log.w("${G6LogMarkers.SCAN}: no scan slot before the timeout")
                waitLatch = null
                return null
            }
            val slice = minOf(wait, left, SCAN_BUDGET_SLICE_MS)
            // stopScan counts the latch down: then stop waiting at once.
            if (latch.await(slice, TimeUnit.MILLISECONDS)) {
                waitLatch = null
                return null
            }
        }
        val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val hit = toHit(result) ?: return
                if (accept(hit) && found.compareAndSet(null, hit)) latch.countDown()
            }

            override fun onScanFailed(errorCode: Int) {
                G6Log.e("${G6LogMarkers.SCAN}: await failed errorCode=$errorCode")
                latch.countDown()
            }
        }
        activeCallback = callback
        if (!start(callback)) {
            activeCallback = null
            waitLatch = null
            return null
        }
        latch.await(remaining, TimeUnit.MILLISECONDS)
        stop(callback)
        if (activeCallback === callback) activeCallback = null
        waitLatch = null
        return found.get()
    }

    private fun start(callback: ScanCallback): Boolean {
        val adapter = bluetoothManager.adapter
        val scanner = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || scanner == null) {
            G6Log.e("${G6LogMarkers.SCAN}: adapter unavailable")
            return false
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(G6GattUuids.Advertisement)).build(),
        )
        return try {
            scanner.startScan(filters, settings, callback)
            true
        } catch (error: SecurityException) {
            G6Log.e("${G6LogMarkers.SCAN}: start denied ${error.message}")
            false
        }
    }

    private fun stop(callback: ScanCallback?) {
        if (callback == null) return
        try {
            bluetoothManager.adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (_: Throwable) {
        }
    }

    /** A G6 the phone already holds connected (for example by the Dexcom app), or null. */
    private fun connectedMatch(accept: (G6ScanHit) -> Boolean): G6ScanHit? =
        try {
            bluetoothManager.getConnectedDevices(BluetoothProfile.GATT)
                .asSequence()
                .mapNotNull { device ->
                    val id = device.address ?: return@mapNotNull null
                    val name = device.name ?: return@mapNotNull null
                    G6ScanHit(id = id, name = name, rssi = 0)
                }
                .firstOrNull(accept)
        } catch (error: SecurityException) {
            G6Log.e("${G6LogMarkers.SCAN}: connected devices denied ${error.message}")
            null
        }

    private fun toHit(result: ScanResult): G6ScanHit? {
        val remote = result.device ?: return null
        val id = remote.address ?: return null
        val name = remote.name ?: result.scanRecord?.deviceName
        val services = result.scanRecord?.serviceUuids?.map { it.uuid.toString() }.orEmpty()
        return G6ScanHit(id = id, name = name, rssi = result.rssi, serviceUuids = services)
    }

    private companion object {

        /** Longest single wait for a scan slot, so [stopScan] stays quick. */
        const val SCAN_BUDGET_SLICE_MS = 500L
    }
}
