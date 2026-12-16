package app.aaps.plugins.libre3.gatt

/**
 * How the iOS first connect decides that an advertisement is the stored sensor.
 *
 * Android already knows the sensor by its Bluetooth address, and it filters the scan on that
 * address. iOS does not give the address out. A Libre 3 sensor puts that address in its local
 * name, as twelve hex digits with no separators. [nameIsStoredAddress] is the match. The glucose
 * service [Libre3BluetoothUuids.SERVICE] still has to be advertised, because that is the filter a
 * background scan is allowed to use. A missing name is not a match, and the first advertiser of
 * the service is not accepted in its place.
 *
 * The name form is the one published for this sensor. It has not been checked against a sensor in
 * this project.
 *
 * [mentionsStoredAddress] only notices the address bytes inside a manufacturer field. It does not
 * accept a peripheral.
 */
object Libre3AdvertisementMatch {

    /** True when [serviceUuids] lists the Libre 3 glucose service. */
    fun offersGlucoseService(serviceUuids: List<String>): Boolean =
        serviceUuids.any { it.equals(Libre3BluetoothUuids.SERVICE, ignoreCase = true) }

    /**
     * True when [name] is the stored sensor address written as twelve hex digits and nothing else.
     *
     * Separators in [mac] are ignored, so `AA:BB:CC:DD:EE:FF` matches `AABBCCDDEEFF`. The
     * comparison is case-insensitive. A null, blank, or separated [name] is false: a scan that
     * saw no name does not fall back to accepting the advertisement.
     */
    fun nameIsStoredAddress(name: String?, mac: String): Boolean {
        val advertised = name?.trim()?.uppercase() ?: return false
        if (!twelveHexDigits(advertised)) return false
        val expected = mac.trim().replace(":", "").replace("-", "").uppercase()
        if (!twelveHexDigits(expected)) return false
        return advertised == expected
    }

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

    private fun twelveHexDigits(value: String): Boolean =
        value.length == 12 && value.all { it in HEX }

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
