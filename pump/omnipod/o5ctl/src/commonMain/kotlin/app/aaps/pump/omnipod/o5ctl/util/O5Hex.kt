package app.aaps.pump.omnipod.o5ctl.util

/**
 * Hex text for logs and exception messages. Upstream (milos/o5) uses `toHex()` from `:core:utils`
 * and `String.format`. `toHex()` is in the commonMain of `:core:utils`, but this module does not
 * depend on `:core:utils`, and the port plan adds no new module dependency for it. `String.format`
 * is JVM only. These helpers give the same text.
 */

/** Lower case hex, two characters per byte, no separator: upstream `toHex()` and `"%02x"`. */
internal fun ByteArray.toO5Hex(): String =
    joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

/** Upstream `"%08X".format(value)` for a Long: upper case, at least 8 digits. */
internal fun hex08Upper(value: Long): String =
    value.toULong().toString(16).uppercase().padStart(8, '0')

/** Upstream `"%08x".format(value)` for a Long: lower case, at least 8 digits. */
internal fun hex08Lower(value: Long): String =
    value.toULong().toString(16).padStart(8, '0')

/** Upstream `"%04x".format(value)` for an Int: lower case, at least 4 digits. */
internal fun hex04Lower(value: Int): String =
    value.toUInt().toString(16).padStart(4, '0')

/**
 * Upstream `hexToBytes`: two characters per byte, `toInt(16)` on each pair. Throws for an odd
 * length (IllegalArgumentException) or a pair that is not a number (NumberFormatException).
 */
internal fun hexToBytes(hex: String): ByteArray {
    val clean = hex.trim()
    require(clean.length % 2 == 0) { "Hex string must have an even length" }
    return ByteArray(clean.length / 2) { i ->
        clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
    }
}
