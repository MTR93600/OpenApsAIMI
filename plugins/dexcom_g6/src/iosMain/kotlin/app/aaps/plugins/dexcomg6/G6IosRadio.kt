package app.aaps.plugins.dexcomg6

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
 * A restored peripheral is kept, not released. The driver keeps a connection request open on
 * the known transmitter between windows ([G6GattClientIos.connectPending]); that open request is
 * what makes iOS start the app again when the transmitter comes. Releasing the restored
 * peripheral would cancel the very link iOS woke the app for. The driver connects to it again
 * from the stored peripheral id and starts the session from the authentication, so nothing from
 * before the relaunch is read: the GATT client drops every packet that arrives before that.
 *
 * ⚠️ ASYNC IMPACT: [onEvent] runs on the central queue. It does not block.
 */
class G6IosRadio(
    private val scanner: G6BleScannerIos,
    private val gatt: G6GattClientIos,
) {

    fun onEvent(event: BleCentralEvent) {
        scanner.onEvent(event)
        gatt.onEvent(event)
        if (event is BleCentralEvent.Restored) {
            G6Log.i(
                "${G6LogMarkers.SESSION}: iOS started the app again and handed back ${event.ids.size} peripheral(s). " +
                    "They are kept; the session starts again from the authentication.",
            )
        }
    }
}
