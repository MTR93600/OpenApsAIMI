package app.aaps.plugins.libre3.identity

/**
 * Remembers which iOS peripheral belongs to a sensor address.
 *
 * The NFC step stores a Bluetooth address. iOS will not connect by that address. It connects by
 * the `CBPeripheral.identifier` it assigned, and [app.aaps.core.interfaces.pump.ble.session.CoreBluetoothCentral]
 * finds that peripheral again with `retrievePeripheralsWithIdentifiers`. This store keeps the
 * identifier, keyed by the stored address, so the next connect does not scan.
 *
 * The suite is its own `NSUserDefaults` file, not the sensor slot file. The GATT client is built
 * without the slot, and the address is already unique per sensor. The identifier is not a secret.
 * It only has a meaning on this phone.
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

    /**
     * True when [peripheralId] is already stored for a sensor address other than [mac].
     *
     * The two slots share this file. An identifier the other slot holds must not be written
     * again under [mac].
     */
    fun isBoundToOther(mac: String, peripheralId: String): Boolean

    /** Forgets [mac], so the next connect scans again. */
    fun forget(mac: String)
}

internal class Libre3IosPeripheralIdStore(
    private val prefs: Libre3SensorPrefsIos = Libre3SensorPrefsIos(SUITE),
) : Libre3PeripheralIdStore {

    override fun load(mac: String): String? {
        val key = keyOf(mac) ?: return null
        return prefs.getString(key)?.takeIf { it.isNotBlank() }
    }

    override fun saveAndWait(mac: String, peripheralId: String): Boolean {
        val key = keyOf(mac) ?: return false
        if (peripheralId.isBlank()) return false
        if (isBoundToOther(mac, peripheralId)) return false
        return prefs.editAndWait { putString(key, peripheralId) }
    }

    override fun isBoundToOther(mac: String, peripheralId: String): Boolean {
        val self = keyOf(mac) ?: return false
        val wanted = peripheralId.trim()
        if (wanted.isEmpty()) return false
        return prefs.stringEntries().any { (key, value) ->
            !key.equals(self, ignoreCase = true) && value.equals(wanted, ignoreCase = true)
        }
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
