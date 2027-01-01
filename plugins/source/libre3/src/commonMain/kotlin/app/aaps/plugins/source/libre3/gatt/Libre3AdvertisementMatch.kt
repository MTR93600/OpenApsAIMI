package app.aaps.plugins.source.libre3.gatt

/**
 * How the iOS first connect decides that an advertisement is the stored sensor.
 *
 * Android filters the scan on the Bluetooth address. iOS does not give that address out. A Libre 3
 * sensor puts it in the local name as twelve hex digits with no separators. [nameIsStoredAddress]
 * is that match, and the glucose service still has to be listed. A missing name is not a match.
 */
object Libre3AdvertisementMatch {

    /** True when [serviceUuids] lists the Libre 3 glucose service. */
    fun offersGlucoseService(serviceUuids: List<String>): Boolean =
        serviceUuids.any { it.equals(Libre3BluetoothUuids.SERVICE, ignoreCase = true) }

    /**
     * True when [name] is [mac] written as twelve hex digits and nothing else.
     *
     * `AA:BB:CC:DD:EE:FF` matches `AABBCCDDEEFF`. Case is ignored. A missing or separated [name]
     * is false.
     */
    fun nameIsStoredAddress(name: String?, mac: String): Boolean {
        val advertised = name?.trim()?.uppercase() ?: return false
        if (!twelveHexDigits(advertised)) return false
        val expected = mac.trim().replace(":", "").replace("-", "").uppercase()
        if (!twelveHexDigits(expected)) return false
        return advertised == expected
    }

    private fun twelveHexDigits(value: String): Boolean =
        value.length == 12 && value.all { it in HEX }

    private const val HEX = "0123456789abcdefABCDEF"
}
