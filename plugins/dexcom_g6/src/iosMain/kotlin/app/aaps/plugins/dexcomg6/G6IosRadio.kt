package app.aaps.plugins.dexcomg6

import app.aaps.core.interfaces.pump.ble.session.BleCentral
import app.aaps.core.interfaces.pump.ble.session.BleCentralEvent
import app.aaps.core.interfaces.pump.ble.session.BleRestoreIdentifier
import app.aaps.plugins.dexcomg6.gatt.G6GattClientIos
import app.aaps.plugins.dexcomg6.scan.G6BleScannerIos

/**
 * Sends one central's events to the G6 scanner and the G6 GATT client.
 *
 * `CoreBluetoothCentral` has one `events` callback. The scanner and the client both need it.
 * The owner sets `central.events = radio::onEvent` before `open()`, and builds the central
 * with [BleRestoreIdentifier.DEXCOM_G6]. The default identifier belongs to the pump transport.
 * Two centrals on one identifier are offered the same kept state.
 *
 * A restored peripheral is released. A G6 session cannot continue in the middle of a link,
 * and a frame from before the app was killed would be stored as a new glucose value.
 * iOS still relaunches the app for the pending scan because the restore identifier matches.
 * The driver then connects again from the stored peripheral id.
 *
 * ⚠️ ASYNC IMPACT: [onEvent] runs on the central queue. It does not block.
 */
class G6IosRadio(
    private val central: BleCentral,
    private val scanner: G6BleScannerIos,
    private val gatt: G6GattClientIos,
) {

    fun onEvent(event: BleCentralEvent) {
        scanner.onEvent(event)
        gatt.onEvent(event)
        if (event is BleCentralEvent.Restored) releaseRestored(event.ids)
    }

    private fun releaseRestored(ids: List<String>) {
        G6Log.i(
            "${G6LogMarkers.SESSION}: iOS started the app again and handed back ${ids.size} peripheral(s). " +
                "None is kept.",
        )
        ids.forEach { id ->
            G6Log.i("${G6LogMarkers.SESSION}: releasing restored peripheral")
            central.release(id)
        }
    }
}
