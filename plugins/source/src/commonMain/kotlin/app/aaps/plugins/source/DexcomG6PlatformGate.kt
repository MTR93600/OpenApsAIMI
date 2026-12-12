package app.aaps.plugins.source

import app.aaps.plugins.dexcomg6.G6CgmDriver

/**
 * Opens the phone's Bluetooth pieces the first time the plugin asks, and not before.
 *
 * Building the gate does not call [openPlatform]. On iPhone that call is what creates
 * `G6IosPlatform`, and that is what creates `CBCentralManager`. The app graph can build the
 * host while this gate stays closed.
 */
class DexcomG6PlatformGate(
    private val openPlatform: () -> G6CgmDriver,
) {
    private var driver: G6CgmDriver? = null

    val opened: Boolean get() = driver != null

    fun open(): G6CgmDriver = driver ?: openPlatform().also { driver = it }
}
