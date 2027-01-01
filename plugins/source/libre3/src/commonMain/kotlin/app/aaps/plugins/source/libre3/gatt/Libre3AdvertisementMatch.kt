package app.aaps.plugins.source.libre3.gatt

/**
 * How a sensor is known by its advertisement. Android finds it by its Bluetooth address. iOS does
 * not give that address out, but a Libre 3 sensor puts it in its local name as twelve hex digits
 * with no separators, and [nameIsStoredAddress] is that match.
 */
object Libre3AdvertisementMatch {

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
