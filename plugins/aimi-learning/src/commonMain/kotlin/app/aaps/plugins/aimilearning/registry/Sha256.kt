// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

/**
 * SHA-256 (FIPS 180-4) in plain Kotlin, so the registry can check a model file on every target
 * without a platform call and without a new module dependency. Pure, no I/O.
 *
 * The registry writes a fingerprint as `sha256:` followed by 64 lower-case hex digits
 * (spec 4 section 2.2, field `artifactSha256`). [fingerprint] gives that form.
 */
object Sha256 {

    /** The prefix of every fingerprint in the registry. */
    const val PREFIX = "sha256:"

    private val K: IntArray = longArrayOf(
        0x428a2f98L, 0x71374491L, 0xb5c0fbcfL, 0xe9b5dba5L, 0x3956c25bL, 0x59f111f1L, 0x923f82a4L, 0xab1c5ed5L,
        0xd807aa98L, 0x12835b01L, 0x243185beL, 0x550c7dc3L, 0x72be5d74L, 0x80deb1feL, 0x9bdc06a7L, 0xc19bf174L,
        0xe49b69c1L, 0xefbe4786L, 0x0fc19dc6L, 0x240ca1ccL, 0x2de92c6fL, 0x4a7484aaL, 0x5cb0a9dcL, 0x76f988daL,
        0x983e5152L, 0xa831c66dL, 0xb00327c8L, 0xbf597fc7L, 0xc6e00bf3L, 0xd5a79147L, 0x06ca6351L, 0x14292967L,
        0x27b70a85L, 0x2e1b2138L, 0x4d2c6dfcL, 0x53380d13L, 0x650a7354L, 0x766a0abbL, 0x81c2c92eL, 0x92722c85L,
        0xa2bfe8a1L, 0xa81a664bL, 0xc24b8b70L, 0xc76c51a3L, 0xd192e819L, 0xd6990624L, 0xf40e3585L, 0x106aa070L,
        0x19a4c116L, 0x1e376c08L, 0x2748774cL, 0x34b0bcb5L, 0x391c0cb3L, 0x4ed8aa4aL, 0x5b9cca4fL, 0x682e6ff3L,
        0x748f82eeL, 0x78a5636fL, 0x84c87814L, 0x8cc70208L, 0x90befffaL, 0xa4506cebL, 0xbef9a3f7L, 0xc67178f2L,
    ).let { raw -> IntArray(raw.size) { raw[it].toInt() } }

    /** The 32-byte digest of [data]. */
    fun digest(data: ByteArray): ByteArray {
        val h = longArrayOf(
            0x6a09e667L, 0xbb67ae85L, 0x3c6ef372L, 0xa54ff53aL, 0x510e527fL, 0x9b05688cL, 0x1f83d9abL, 0x5be0cd19L,
        ).let { raw -> IntArray(raw.size) { raw[it].toInt() } }
        val bitLength = data.size.toLong() * 8L
        // Message + 0x80 + zero padding + 8 length bytes, rounded up to a multiple of 64.
        val paddedSize = ((data.size + 9 + 63) / 64) * 64
        val padded = ByteArray(paddedSize)
        data.copyInto(padded)
        padded[data.size] = 0x80.toByte()
        for (i in 0 until 8) {
            padded[paddedSize - 1 - i] = (bitLength ushr (8 * i)).toByte()
        }
        val w = IntArray(64)
        var block = 0
        while (block < paddedSize) {
            for (t in 0 until 16) {
                val o = block + t * 4
                w[t] = ((padded[o].toInt() and 0xff) shl 24) or
                    ((padded[o + 1].toInt() and 0xff) shl 16) or
                    ((padded[o + 2].toInt() and 0xff) shl 8) or
                    (padded[o + 3].toInt() and 0xff)
            }
            for (t in 16 until 64) {
                val s0 = w[t - 15].rotateRight(7) xor w[t - 15].rotateRight(18) xor (w[t - 15] ushr 3)
                val s1 = w[t - 2].rotateRight(17) xor w[t - 2].rotateRight(19) xor (w[t - 2] ushr 10)
                w[t] = w[t - 16] + s0 + w[t - 7] + s1
            }
            var a = h[0]
            var b = h[1]
            var c = h[2]
            var d = h[3]
            var e = h[4]
            var f = h[5]
            var g = h[6]
            var hh = h[7]
            for (t in 0 until 64) {
                val sum1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val ch = (e and f) xor (e.inv() and g)
                val temp1 = hh + sum1 + ch + K[t] + w[t]
                val sum0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val temp2 = sum0 + maj
                hh = g
                g = f
                f = e
                e = d + temp1
                d = c
                c = b
                b = a
                a = temp1 + temp2
            }
            h[0] += a
            h[1] += b
            h[2] += c
            h[3] += d
            h[4] += e
            h[5] += f
            h[6] += g
            h[7] += hh
            block += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            out[i * 4] = (h[i] ushr 24).toByte()
            out[i * 4 + 1] = (h[i] ushr 16).toByte()
            out[i * 4 + 2] = (h[i] ushr 8).toByte()
            out[i * 4 + 3] = h[i].toByte()
        }
        return out
    }

    /** The digest of [data] as 64 lower-case hex digits. */
    fun hex(data: ByteArray): String {
        val digits = "0123456789abcdef"
        val sb = StringBuilder(64)
        for (b in digest(data)) {
            val v = b.toInt() and 0xff
            sb.append(digits[v ushr 4])
            sb.append(digits[v and 0x0f])
        }
        return sb.toString()
    }

    /** The registry form of the fingerprint of [data]: `sha256:` + 64 lower-case hex digits. */
    fun fingerprint(data: ByteArray): String = PREFIX + hex(data)

    /** True when [value] has the exact registry form: `sha256:` + 64 lower-case hex digits. */
    fun isFingerprint(value: String): Boolean =
        value.length == PREFIX.length + 64 &&
            value.startsWith(PREFIX) &&
            value.substring(PREFIX.length).all { it in '0'..'9' || it in 'a'..'f' }
}
