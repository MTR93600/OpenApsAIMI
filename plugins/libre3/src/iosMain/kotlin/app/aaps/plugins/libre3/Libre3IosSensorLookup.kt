package app.aaps.plugins.libre3

import app.aaps.plugins.libre3.identity.Libre3IdentityStore
import app.aaps.plugins.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.libre3.identity.Libre3SensorPrefsIos
import app.aaps.plugins.libre3.identity.Libre3IosPeripheralIdStore
import app.aaps.plugins.libre3.identity.Libre3SensorStore

/**
 * The stored sensor of one slot, without opening Bluetooth.
 *
 * [Libre3IosPlatform] is the object that opens a `CBCentralManager`. The status screen has to show
 * a serial before that happens, and also while the plugin is switched off. This reads the same
 * files [Libre3Platform.sensorStore] would read.
 *
 * @param namespace null for the sensor that feeds the loop. [Libre3CgmDrivers.STAGING_NAMESPACE]
 *   for the pre-soak slot.
 */
fun libre3IosLoadIdentity(namespace: String?): Libre3SensorIdentity? =
    libre3IosSensorStore(namespace).loadIdentity()

/**
 * The store the NFC scan writes, without opening Bluetooth.
 *
 * The narrow view of [libre3IosSensorStore]. [Libre3IosPlatform] is what opens a
 * `CBCentralManager`, and a scan must be able to store a sensor while the plugin is off.
 */
fun libre3IosIdentityStore(namespace: String?): Libre3IdentityStore = libre3IosSensorStore(namespace)

/**
 * Forgets the CoreBluetooth peripheral this phone connects [mac] by, so the next connect scans again.
 *
 * Kept outside the sensor slot, so wiping the slot does not drop it. A forgotten sensor whose
 * peripheral id stayed behind would send the next pairing of the same address straight back to the
 * peripheral of the sensor that was just dropped.
 */
fun libre3IosForgetPeripheralId(mac: String) {
    Libre3IosPeripheralIdStore().forget(mac)
}

/** Same files as [libre3IosLoadIdentity]. Does not open Bluetooth. */
fun libre3IosSensorStore(namespace: String?): Libre3SensorStore {
    val fileName = Libre3SensorStore.prefsFileName(namespace)
    val slotPrefs = Libre3SensorPrefsIos(fileName)
    val identityPrefs = if (namespace.isNullOrBlank()) {
        slotPrefs
    } else {
        Libre3SensorPrefsIos(Libre3SensorStore.prefsFileName(null))
    }
    return Libre3SensorStore(
        prefs = slotPrefs,
        identityPrefs = identityPrefs,
        prefsName = fileName,
    )
}
