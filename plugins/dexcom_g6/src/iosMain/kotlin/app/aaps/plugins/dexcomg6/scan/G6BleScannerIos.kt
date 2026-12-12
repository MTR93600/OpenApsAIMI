package app.aaps.plugins.dexcomg6.scan

import app.aaps.core.interfaces.pump.ble.session.BleAdapterState
import app.aaps.core.interfaces.pump.ble.session.BleCentral
import app.aaps.core.interfaces.pump.ble.session.BleCentralEvent
import app.aaps.plugins.dexcomg6.G6Log
import app.aaps.plugins.dexcomg6.G6LogMarkers
import app.aaps.plugins.dexcomg6.radio.G6BleScanner
import app.aaps.plugins.dexcomg6.radio.G6RadioUuids
import app.aaps.plugins.dexcomg6.radio.G6ScanHit
import app.aaps.plugins.dexcomg6.radio.G6ScanListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile

/**
 * iOS scanner for a G6-family transmitter, through [BleCentral].
 *
 * There is no MAC address. [G6ScanHit.id] is the peripheral identifier CoreBluetooth assigns
 * for this app on this phone. A filtered scan on [G6RadioUuids.ADVERTISEMENT] is the only
 * scan that still reports while the app is in the background.
 *
 * ⚠️ ASYNC IMPACT: [awaitMatch] blocks the caller. [onEvent] runs on the central queue and
 * must not block.
 */
class G6BleScannerIos(private val central: BleCentral) : G6BleScanner {

    @Volatile private var listener: G6ScanListener? = null
    @Volatile private var scanning = false
    @Volatile private var pending: CompletableDeferred<G6ScanHit?>? = null
    @Volatile private var accept: ((G6ScanHit) -> Boolean)? = null

    override fun startScan(listener: G6ScanListener) {
        if (central.adapterState() != BleAdapterState.PoweredOn) {
            G6Log.e("${G6LogMarkers.SCAN}: adapter unavailable")
            return
        }
        this.listener = listener
        scanning = true
        central.startScan(listOf(G6RadioUuids.ADVERTISEMENT))
        G6Log.i("${G6LogMarkers.SCAN}: started")
    }

    override fun stopScan() {
        scanning = false
        listener = null
        accept = null
        val wait = pending
        pending = null
        if (wait != null && !wait.isCompleted) wait.complete(null)
        central.stopScan()
        G6Log.i("${G6LogMarkers.SCAN}: stopped")
    }

    override fun isScanning(): Boolean = scanning

    override fun awaitMatch(timeoutMs: Long, accept: (G6ScanHit) -> Boolean): G6ScanHit? {
        if (central.adapterState() != BleAdapterState.PoweredOn) {
            G6Log.e("${G6LogMarkers.SCAN}: adapter unavailable")
            return null
        }
        val wait = CompletableDeferred<G6ScanHit?>()
        this.accept = accept
        pending = wait
        scanning = true
        central.startScan(listOf(G6RadioUuids.ADVERTISEMENT))
        val hit = runBlocking { withTimeoutOrNull(timeoutMs) { wait.await() } }
        stopScan()
        return hit
    }

    fun onEvent(event: BleCentralEvent) {
        if (event !is BleCentralEvent.ScanResult) return
        val hit = G6ScanHit(
            id = event.id,
            name = event.name ?: central.cachedName(event.id),
            rssi = event.rssi ?: 0,
            serviceUuids = event.serviceUuids,
        )
        listener?.onDevice(hit)
        val wanted = accept
        val wait = pending
        if (wanted != null && wait != null && !wait.isCompleted && wanted(hit)) {
            wait.complete(hit)
        }
    }
}
