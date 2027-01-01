package app.aaps.plugins.source.libre3.identity

/**
 * The store of the earlier version of the driver, before it moved into the AAPS preferences: the Android
 * SharedPreferences "libre3_sensor_store". Read once, to import it, and deleted after. Empty where it never existed
 * (iOS, a new install).
 */
interface Libre3LegacyStore {

    fun read(): Map<String, Any?>

    /** Removes it. After the import it is only a second copy of the PIN and the pairing key. Harmless when there is none. */
    fun delete()
}
