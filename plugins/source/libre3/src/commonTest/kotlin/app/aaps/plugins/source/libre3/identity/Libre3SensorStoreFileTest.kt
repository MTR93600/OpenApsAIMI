package app.aaps.plugins.source.libre3.identity

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The name of the settings file of the sensor. It is the file of the earlier version of the driver: a sensor that runs
 * stays paired over an update of AAPS. A new name would lose the PIN and the pairing key, and the sensor in use could
 * only be taken back with a new NFC scan. So the name is fixed here.
 */
class Libre3SensorStoreFileTest {

    @Test
    fun theFileOfTheSensorKeepsItsName() {
        assertEquals("libre3_sensor_store", Libre3SensorStore.prefsFileName())
    }
}
