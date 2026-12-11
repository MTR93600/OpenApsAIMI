package app.aaps.plugins.dexcomg6

import android.content.Context
import app.aaps.plugins.dexcomg6.gatt.G6GattClientAndroid
import app.aaps.plugins.dexcomg6.scan.G6BleScannerAndroid
import app.aaps.plugins.dexcomg6.store.G6PrefsAndroid
import app.aaps.plugins.dexcomg6.store.G6SessionStore

/**
 * Android pieces of the G6 driver: scanner, GATT client, and the private preference file.
 *
 * Build this when the plugin starts, and call [driver] once. [G6CgmDriver.run] blocks, so it
 * needs its own thread. Do not call it on the main thread.
 *
 * Log lines go through slf4j with the logger name [G6LogMarkers.TAG]. Lot 3 adds that name to
 * `DriverLogFilter` so the Android log screen can show them.
 */
class G6AndroidPlatform(context: Context) {

    private val appContext = context.applicationContext
    private val scanner by lazy { G6BleScannerAndroid(appContext) }
    private val gatt by lazy { G6GattClientAndroid(appContext) }

    fun store(): G6SessionStore = G6SessionStore(G6PrefsAndroid(appContext))

    fun driver(store: G6SessionStore = store()): G6CgmDriver = G6CgmDriver(
        scanner = scanner,
        gatt = gatt,
        store = store,
        log = G6CommLog.shared,
        nowMs = { System.currentTimeMillis() },
        sleep = { millis ->
            try {
                Thread.sleep(millis)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        },
    )
}
