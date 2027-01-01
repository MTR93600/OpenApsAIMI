package app.aaps.plugins.source.libre3.identity

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The name of the settings file of the earlier version of the driver. The driver imports it once into the AAPS
 * preferences, so a sensor that runs stays paired over an update. A new name here would lose the PIN and the pairing
 * key of that sensor.
 */
class Libre3SensorStoreFileTest {

    @Test
    fun theFileOfTheEarlierDriverKeepsItsName() {
        assertEquals("libre3_sensor_store", Libre3SensorStore.prefsFileName())
    }
}
