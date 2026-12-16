package app.aaps.plugins.libre3

import app.aaps.plugins.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.libre3.identity.Libre3SensorPrefsIos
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
 * The store of one slot, without opening Bluetooth.
 *
 * Same files as [libre3IosLoadIdentity]. The plugin writes the life-counter mark and the sensor
 * change serial here. Building [Libre3IosPlatform] would ask for Bluetooth, and these writes do
 * not need a radio.
 */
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
