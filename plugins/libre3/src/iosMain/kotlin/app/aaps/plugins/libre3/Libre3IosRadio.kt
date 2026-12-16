package app.aaps.plugins.libre3

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.interfaces.pump.ble.session.BleCentralEvent
import app.aaps.core.interfaces.pump.ble.session.BleRestoreIdentifier
import app.aaps.plugins.libre3.gatt.Libre3GattClientIos

/**
 * Sends one central's events to every Libre 3 GATT client.
 *
 * `CoreBluetoothCentral` has a single `events` slot. A pre-soak sensor means two clients, and both
 * have to hear the same central. Wiring only one of them compiles and then shows up later as a
 * connection that never becomes ready. A second client that replaced the first would take the
 * production link's events away.
 *
 * The owner builds the central with [BleRestoreIdentifier.LIBRE_3], points it here with
 * `central.events = radio::onEvent` before calling `open()`, and then hands the same central to
 * each GATT client. [attachGatt] keeps every client that still has a link, and drops clients that
 * have already disconnected.
 *
 * ## A restored peripheral is kept
 *
 * iOS hands back peripherals that were connected or still trying to connect. This driver does not
 * release them: that would cancel a pending connection. The client drops frames already queued.
 * The next connect uses the stored id. Whether the app shell starts this plugin on that launch
 * is not decided here.
 *
 * ⚠️ ASYNC IMPACT: [onEvent] runs on the central's serial queue. Listeners only record what they
 * heard and wake whoever is waiting. The client list is copied under [lock] and walked outside it.
 */
class Libre3IosRadio {

    private val lock = AapsLock()
    private val gatts = mutableListOf<Libre3GattClientIos>()

    /**
     * Adds [client] and drops clients that have already finished their link.
     *
     * A client that is connecting or connected is kept. That is what lets the production sensor
     * and the pre-soak sensor each hold a link on the one central.
     */
    fun attachGatt(client: Libre3GattClientIos) {
        lock.withLock {
            gatts.removeAll { it !== client && it.isRetired() }
            if (client !in gatts) gatts.add(client)
        }
    }

    fun onEvent(event: BleCentralEvent) {
        val targets = lock.withLock { gatts.toList() }
        targets.forEach { it.onEvent(event) }
        if (event is BleCentralEvent.Restored) {
            Libre3Log.i(
                "${Libre3LogMarkers.SESSION}: iOS started the app again and handed back ${event.ids.size} " +
                    "peripheral(s). The Libre 3 driver keeps them.",
            )
        }
    }
}
