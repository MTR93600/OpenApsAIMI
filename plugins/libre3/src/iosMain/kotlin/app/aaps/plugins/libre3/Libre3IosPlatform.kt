package app.aaps.plugins.libre3

import app.aaps.core.interfaces.pump.ble.session.BleRestoreIdentifier
import app.aaps.core.interfaces.pump.ble.session.CoreBluetoothCentral
import app.aaps.plugins.libre3.gatt.Libre3GattClient
import app.aaps.plugins.libre3.gatt.Libre3GattClientIos
import app.aaps.plugins.libre3.identity.Libre3SensorPrefs
import app.aaps.plugins.libre3.identity.Libre3SensorPrefsIos

/**
 * [Libre3Platform] on iPhone: the two favours, over CoreBluetooth and `NSUserDefaults`.
 *
 * ## One central, built here, opened here
 *
 * [Libre3IosRadio] needs the central's events before the central is opened, because iOS delivers
 * `willRestoreState` while the manager is still being built. So this class builds the central,
 * wires the radio to it and opens it, in that order, and does it once.
 *
 * It is built with [BleRestoreIdentifier.LIBRE_3]. The default identifier belongs to the shared
 * pump transport, and two centrals on one identifier are offered the same kept state, so one of
 * them silently loses restoration.
 *
 * ⚠️ Building this object **asks iOS for Bluetooth**: a `CBCentralManager` is what raises the
 * permission prompt. Build it when the plugin starts. Never build it while a dependency graph is
 * being assembled, and do not register it in that graph. Nothing in this lot starts the plugin,
 * and nothing here has met a real sensor.
 *
 * Two peripheral connections are allowed. Each call to [gattClient] returns a new client, both
 * stay registered on [Libre3IosRadio], and each client ignores events for the other client's
 * identifier.
 */
class Libre3IosPlatform : Libre3Platform {

    private val central = CoreBluetoothCentral(BleRestoreIdentifier.LIBRE_3)

    private val radio = Libre3IosRadio(central)

    init {
        central.events = radio::onEvent
        central.open()
    }

    override fun sensorPrefs(fileName: String): Libre3SensorPrefs = Libre3SensorPrefsIos(fileName)

    /**
     * A fresh client for one connection attempt, registered beside any client that still has a link.
     *
     * The client a finished attempt left behind is dropped here, once it has disconnected.
     */
    override fun gattClient(): Libre3GattClient {
        lateinit var created: Libre3GattClientIos
        created = Libre3GattClientIos(central, onConnectAttempt = { radio.attachGatt(created) })
        radio.attachGatt(created)
        return created
    }
}
