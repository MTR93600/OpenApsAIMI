package app.aaps.plugins.source.libre3.identity

/**
 * The stores of the earlier version of the driver, before it moved into the AAPS preferences: the Android
 * SharedPreferences files `libre3_sensor_store` (the sensor in use) and `libre3_sensor_store_staging` (the pre-soak
 * sensor). Each is read once, to import it, and deleted after. Empty where they never existed (iOS, a new install).
 */
interface Libre3LegacyStore {

    fun read(fileName: String): Map<String, Any?>

    /** Removes it. After the import it is only a second copy of the PIN and the pairing key. Harmless when there is none. */
    fun delete(fileName: String)
}

/** The two stores of the sensors: the one in use, and the second one in its pre-soak. */
class Libre3Stores(val production: Libre3SensorStore, val staging: Libre3SensorStore)
