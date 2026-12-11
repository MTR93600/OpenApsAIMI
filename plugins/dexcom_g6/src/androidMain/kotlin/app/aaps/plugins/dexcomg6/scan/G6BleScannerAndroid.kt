package app.aaps.plugins.dexcomg6.scan

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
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
 * ⚠️ ASYNC IMPACT: [awaitMatch] blocks the caller. Scan results arrive on the binder thread.
 */
@SuppressLint("MissingPermission")
class G6BleScannerAndroid(context: Context) : G6BleScanner {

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
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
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

    private fun toHit(result: ScanResult): G6ScanHit? {
        val remote = result.device ?: return null
        val id = remote.address ?: return null
        val name = remote.name ?: result.scanRecord?.deviceName
        val services = result.scanRecord?.serviceUuids?.map { it.uuid.toString() }.orEmpty()
        return G6ScanHit(id = id, name = name, rssi = result.rssi, serviceUuids = services)
    }
}
