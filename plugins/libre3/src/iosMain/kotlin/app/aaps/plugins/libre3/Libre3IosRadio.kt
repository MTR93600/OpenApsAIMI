package app.aaps.plugins.libre3

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.interfaces.pump.ble.session.BleCentral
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
 * iOS can start the app again for a Bluetooth event and hand back the peripherals it kept,
 * including one that was still trying to connect. This driver keeps every one of them. Releasing
 * a peripheral would cancel that request, and iOS would then have nothing to wake the app with.
 * The client drops frames already queued, so a frame from before the app ended is not read as
 * current glucose. The next connect uses the stored id on the peripheral that was handed back.
 *
 * The restore identifier is what makes iOS start the app again. Whether the app shell starts this
 * plugin on that launch is not decided here, and nothing here has met a real sensor.
 *
 * ⚠️ ASYNC IMPACT: [onEvent] runs on the central's serial queue. Listeners only record what they
 * heard and wake whoever is waiting. The client list is copied under [lock] and walked outside it.
 */
class Libre3IosRadio(
    /** Kept so this radio is the one for that central. It is not called: [BleCentral.release] would cancel a pending connection. */
    @Suppress("unused") private val central: BleCentral,
) {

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
        if (event is BleCentralEvent.Restored) logRestored(event.ids)
    }

    /**
     * Records that iOS handed peripherals back, and leaves them in the central.
     *
     * An empty list is normal and is still logged: it means the relaunch happened. The peripherals
     * stay in the central's map, so the next connect can use them without a scan.
     */
    private fun logRestored(ids: List<String>) {
        Libre3Log.i(
            "${Libre3LogMarkers.SESSION}: iOS started the app again and handed back ${ids.size} " +
                "peripheral(s). The Libre 3 driver keeps them.",
        )
        ids.forEach { id ->
            Libre3Log.i(
                "${Libre3LogMarkers.SESSION}: keeping restored peripheral ${Libre3LogMask.mac(id)}",
            )
        }
    }
}
