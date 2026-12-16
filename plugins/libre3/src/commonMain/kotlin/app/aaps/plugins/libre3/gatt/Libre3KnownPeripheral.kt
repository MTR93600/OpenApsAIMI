package app.aaps.plugins.libre3.gatt

/**
 * Which already-connected peripheral to open when the stored id was not retrieved.
 *
 * Android connects by the stored address, so it does not need this. On iOS the stored id is tried
 * first with `retrievePeripheralsWithIdentifiers`. When that id is unknown, the peripherals the
 * system already has on the glucose service are the next place to look. A scan is only for when
 * this returns null.
 */
internal object Libre3KnownPeripheral {

    /**
     * The stored id when it is already connected. Otherwise the connected peripheral whose name is
     * [mac]. Any other peripheral is left alone.
     *
     * Null means there is nothing here to connect, and the caller may scan.
     */
    fun pickConnected(
        storedId: String,
        mac: String,
        connectedIds: List<String>,
        nameOf: (String) -> String?,
    ): String? {
        if (storedId in connectedIds) return storedId
        return connectedIds.firstOrNull { id ->
            Libre3AdvertisementMatch.nameIsStoredAddress(nameOf(id), mac)
        }
    }
}
