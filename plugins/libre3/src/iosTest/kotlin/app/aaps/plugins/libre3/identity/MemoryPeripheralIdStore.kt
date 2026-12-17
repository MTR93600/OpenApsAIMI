package app.aaps.plugins.libre3.identity

/** In-memory [Libre3PeripheralIdStore] for the GATT tests. No `NSUserDefaults`. */
internal class MemoryPeripheralIdStore : Libre3PeripheralIdStore {

    val saved = mutableMapOf<String, String>()

    override fun load(mac: String): String? = saved[mac.trim().uppercase()]

    override fun saveAndWait(mac: String, peripheralId: String): Boolean {
        val key = mac.trim().uppercase()
        if (key.isEmpty() || peripheralId.isBlank()) return false
        saved[key] = peripheralId
        return true
    }

    override fun forget(mac: String) {
        saved.remove(mac.trim().uppercase())
    }
}
