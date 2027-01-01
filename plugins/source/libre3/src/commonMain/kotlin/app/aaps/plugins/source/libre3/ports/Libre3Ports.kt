package app.aaps.plugins.source.libre3.ports

import app.aaps.plugins.source.libre3.ble.Libre3LinkListener
import app.aaps.plugins.source.libre3.ble.Libre3LinkState
import app.aaps.plugins.source.libre3.identity.Libre3SessionStore
import kotlinx.coroutines.flow.StateFlow

/**
 * The Bluetooth link to one sensor, as `Libre3Manager` sees it. The real one is `Libre3SensorLink`, over the shared
 * `BleCentral`. The emulator replaces the Bluetooth of the phone below it, so the driver cannot tell a test from a real
 * sensor (`_docs/CGM_DRIVER_ACCEPTANCE.md`, D3).
 */
interface Libre3Link {

    val state: StateFlow<Libre3LinkState>

    /** Starts (or starts again) the link to the sensor in the store. */
    fun connect()

    /**
     * Ends the link for good, and returns when it is closed. A closed link does not call its listener any more. Call it
     * before a new link to the same sensor is made: two links at the same time disturb each other.
     */
    suspend fun close()
}

/** Makes a new link for the sensor in [store]. */
fun interface Libre3LinkFactory {

    fun create(store: Libre3SessionStore, listener: Libre3LinkListener): Libre3Link
}
