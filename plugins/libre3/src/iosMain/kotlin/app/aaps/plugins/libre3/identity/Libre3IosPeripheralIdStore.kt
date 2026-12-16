package app.aaps.plugins.libre3.identity

/**
 * Remembers which iOS peripheral belongs to a sensor address.
 *
 * The NFC step stores a Bluetooth address. iOS will not connect by that address. It connects by
 * the `CBPeripheral.identifier` it assigned, and [app.aaps.core.interfaces.pump.ble.session.CoreBluetoothCentral]
 * finds that peripheral again with `retrievePeripheralsWithIdentifiers`. This store keeps the
 * identifier, keyed by the stored address, so the next connect does not scan.
 *
 * The account is its own Keychain item, not the sensor slot. The GATT client is built without the
 * slot, and the address is already unique per sensor. The identifier is not a pairing secret. It
 * only has a meaning on this phone, so it is kept on this phone too.
 */
internal interface Libre3PeripheralIdStore {

    /** The stored peripheral id for [mac], or null when this phone has not matched it yet. */
    fun load(mac: String): String?

    /**
     * Writes [peripheralId] for [mac] and waits for the write.
     *
     * @return true only when the write finished.
     */
    fun saveAndWait(mac: String, peripheralId: String): Boolean

    /** Forgets [mac], so the next connect scans again. */
    fun forget(mac: String)
}

internal class Libre3IosPeripheralIdStore(
    private val prefs: Libre3SensorPrefs = Libre3SensorPrefsIos(SUITE),
) : Libre3PeripheralIdStore {

    override fun load(mac: String): String? {
        val key = keyOf(mac) ?: return null
        return prefs.getString(key)?.takeIf { it.isNotBlank() }
    }

    override fun saveAndWait(mac: String, peripheralId: String): Boolean {
        val key = keyOf(mac) ?: return false
        if (peripheralId.isBlank()) return false
        return prefs.editAndWait { putString(key, peripheralId) }
    }

    override fun forget(mac: String) {
        val key = keyOf(mac) ?: return
        prefs.editAndWait { remove(key) }
    }

    private fun keyOf(mac: String): String? = mac.trim().uppercase().takeIf { it.isNotEmpty() }

    companion object {

        /** Not a sensor slot file. See [Libre3SensorStore.prefsFileName]. */
        const val SUITE = "libre3_ios_peripherals"
    }
}
