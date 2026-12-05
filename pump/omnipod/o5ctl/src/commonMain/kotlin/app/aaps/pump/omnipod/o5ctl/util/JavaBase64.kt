package app.aaps.pump.omnipod.o5ctl.util

/**
 * Base64 with exactly the rules of `java.util.Base64.getEncoder()` and `getDecoder()` (RFC 4648
 * basic alphabet), which upstream (milos/o5) uses for keys and certificates.
 *
 * Common code has `kotlin.io.encoding.Base64`, but its decoder refuses input that Java takes (for
 * example non-zero bits after the last byte). A credential string pasted by the user must be taken
 * or refused the same way on every phone, so the Java decoder is written out here. The JVM test
 * `JvmP256OracleTest` compares it with `java.util.Base64` on many random inputs.
 *
 * Decoder rules (from the JDK `Base64.Decoder.decode0`):
 * - only the 64 alphabet characters and '=' are allowed; anything else throws;
 * - padding is optional, but when present it must be complete ("xx==" or "xxx="), and nothing may
 *   follow it;
 * - a last group of one single character throws;
 * - bits after the last byte are ignored.
 * Every error is an IllegalArgumentException, as in Java.
 */
internal object JavaBase64 {

    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val PAD = '='

    /** The value of each character code below 256, -1 for not in the alphabet, -2 for '='. */
    private val fromBase64 = IntArray(256) { -1 }.also { table ->
        ALPHABET.forEachIndexed { index, c -> table[c.code] = index }
        table[PAD.code] = -2
    }

    /** Same output as `java.util.Base64.getEncoder().encodeToString(bytes)`. */
    fun encode(bytes: ByteArray): String {
        val sb = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i + 3 <= bytes.size) {
            val bits = ((bytes[i].toInt() and 0xff) shl 16) or ((bytes[i + 1].toInt() and 0xff) shl 8) or (bytes[i + 2].toInt() and 0xff)
            sb.append(ALPHABET[(bits ushr 18) and 0x3f]).append(ALPHABET[(bits ushr 12) and 0x3f])
                .append(ALPHABET[(bits ushr 6) and 0x3f]).append(ALPHABET[bits and 0x3f])
            i += 3
        }
        when (bytes.size - i) {
            1 -> {
                val b0 = bytes[i].toInt() and 0xff
                sb.append(ALPHABET[b0 shr 2]).append(ALPHABET[(b0 shl 4) and 0x3f]).append(PAD).append(PAD)
            }

            2 -> {
                val b0 = bytes[i].toInt() and 0xff
                val b1 = bytes[i + 1].toInt() and 0xff
                sb.append(ALPHABET[b0 shr 2]).append(ALPHABET[((b0 shl 4) or (b1 shr 4)) and 0x3f])
                    .append(ALPHABET[(b1 shl 2) and 0x3f]).append(PAD)
            }
        }
        return sb.toString()
    }

    /** Same result as `java.util.Base64.getDecoder().decode(text)`, including when it throws. */
    fun decode(text: String): ByteArray {
        // Java first turns the text into ISO-8859-1 bytes: a character above 255 becomes '?', which
        // is not in the alphabet. Its length check comes before decoding: one single byte throws.
        if (text.length == 1) throw IllegalArgumentException("Input byte[] should at least have 2 bytes for base64 bytes")
        val out = ArrayList<Byte>(text.length / 4 * 3 + 2)
        var bits = 0
        var shiftTo = 18
        var sp = 0
        val sl = text.length
        while (sp < sl) {
            val code = text[sp++].code
            val b = if (code < 256) fromBase64[code] else -1
            if (b < 0) {
                if (b == -2) {
                    // "="    shiftTo == 18: padding with no data before it
                    // "xx="  shiftTo == 6: the second '=' is missing, or something else follows
                    if (shiftTo == 6 && (sp == sl || text[sp++] != PAD) || shiftTo == 18) {
                        throw IllegalArgumentException("Input byte array has wrong 4-byte ending unit")
                    }
                    break
                }
                throw IllegalArgumentException("Illegal base64 character ${code.toString(16)}")
            }
            bits = bits or (b shl shiftTo)
            shiftTo -= 6
            if (shiftTo < 0) {
                out.add((bits shr 16).toByte())
                out.add((bits shr 8).toByte())
                out.add(bits.toByte())
                shiftTo = 18
                bits = 0
            }
        }
        when (shiftTo) {
            6  -> out.add((bits shr 16).toByte())

            0  -> {
                out.add((bits shr 16).toByte())
                out.add((bits shr 8).toByte())
            }

            12 -> throw IllegalArgumentException("Last unit does not have enough valid bits")
        }
        if (sp < sl) throw IllegalArgumentException("Input byte array has incorrect ending byte at $sp")
        return out.toByteArray()
    }
}
