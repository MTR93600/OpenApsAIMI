package app.aaps.plugins.libre3.gatt

/**
 * How the iOS first connect decides that an advertisement is the stored sensor.
 *
 * Android already knows the sensor by its Bluetooth address, and it filters the scan on that
 * address. iOS does not give the address out. The only public handle is the glucose service
 * [Libre3BluetoothUuids.SERVICE] (`089810CC-EF89-11E9-81B4-2A2AE2DBCCE4`).
 *
 * This object is the match rule for that first connect, before a peripheral id has been stored.
 * It is a heuristic for the hardware spike: nothing here has been checked against a real Libre 3.
 * A later advertisement is not waited for. The first advertisement that offers the service wins,
 * and a stored address found inside the manufacturer bytes is only a stronger log line, not a
 * second filter.
 */
object Libre3AdvertisementMatch {

    /** True when [serviceUuids] lists the Libre 3 glucose service. */
    fun offersGlucoseService(serviceUuids: List<String>): Boolean =
        serviceUuids.any { it.equals(Libre3BluetoothUuids.SERVICE, ignoreCase = true) }

    /**
     * True when [advertisementBytes] contain the six bytes of [mac], forwards or reversed.
     *
     * [mac] is the address the NFC step stored, for example `AA:BB:CC:DD:EE:FF`. A string that is
     * not six address bytes answers false. This does not prove the peripheral is that sensor.
     */
    fun mentionsStoredAddress(advertisementBytes: ByteArray?, mac: String): Boolean {
        val bytes = advertisementBytes ?: return false
        val address = macBytes(mac) ?: return false
        val reversed = ByteArray(address.size) { index -> address[address.size - 1 - index] }
        return containsBytes(bytes, address) || containsBytes(bytes, reversed)
    }

    private fun macBytes(mac: String): ByteArray? {
        val hex = mac.trim().replace(":", "").replace("-", "")
        if (hex.length != 12) return null
        if (hex.any { it !in HEX }) return null
        return ByteArray(6) { index -> hex.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
    }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        val last = haystack.size - needle.size
        for (start in 0..last) {
            var same = true
            for (offset in needle.indices) {
                if (haystack[start + offset] != needle[offset]) {
                    same = false
                    break
                }
            }
            if (same) return true
        }
        return false
    }

    private const val HEX = "0123456789abcdefABCDEF"
}
