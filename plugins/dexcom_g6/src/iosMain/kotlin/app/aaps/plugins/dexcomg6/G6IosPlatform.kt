package app.aaps.plugins.dexcomg6

import app.aaps.core.interfaces.pump.ble.session.BleRestoreIdentifier
import app.aaps.core.interfaces.pump.ble.session.CoreBluetoothCentral
import app.aaps.plugins.dexcomg6.gatt.G6GattClientIos
import app.aaps.plugins.dexcomg6.scan.G6BleScannerIos
import app.aaps.plugins.dexcomg6.store.G6PrefsIos
import app.aaps.plugins.dexcomg6.store.G6SessionStore
import kotlin.time.Clock
import platform.posix.usleep

/**
 * iOS pieces of the G6 driver.
 *
 * Building this object asks iOS for Bluetooth, because a `CBCentralManager` is what raises
 * the permission prompt. It is built when the plugin starts, which is during the app launch when
 * the plugin is on, the same as the Dexcom ONE+ driver: after iOS relaunches the app for a
 * Bluetooth event, the plugin start opens this central with the same restore identifier and iOS
 * hands back the kept peripheral.
 *
 * The central uses [BleRestoreIdentifier.DEXCOM_G6]. Log lines from this platform are written
 * into [G6CommLog.shared], which is the buffer the iOS log screen reads.
 *
 * [driver] blocks inside [G6CgmDriver.run]. Call it off the main thread. The central delivers
 * events on its own queue, and the driver waits for those events. Between windows the driver
 * waits inside a pending connection, which iOS keeps open while the app is suspended.
 */
class G6IosPlatform {

    private val central = CoreBluetoothCentral(BleRestoreIdentifier.DEXCOM_G6)
    private val scanner = G6BleScannerIos(central)
    private val gatt = G6GattClientIos(central)
    private val radio = G6IosRadio(scanner, gatt)

    init {
        central.events = radio::onEvent
        central.open()
    }

    fun store(): G6SessionStore = G6SessionStore(G6PrefsIos())

    fun driver(
        store: G6SessionStore = store(),
        listenOnly: () -> Boolean = { false },
    ): G6CgmDriver = G6CgmDriver(
        scanner = scanner,
        gatt = gatt,
        store = store,
        nowMs = { Clock.System.now().toEpochMilliseconds() },
        sleep = ::sleepMillis,
        echoToPlatform = true,
        listenOnly = listenOnly,
    )
}

private fun sleepMillis(millis: Long) {
    var left = millis
    while (left > 0L) {
        val slice = if (left > 1_000L) 1_000L else left
        usleep((slice * 1_000L).toUInt())
        left -= slice
    }
}
