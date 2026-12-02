package app.aaps.pump.omnipod.o5ctl.crypto

/**
 * Byte formats of P-256 keys and ECDSA signatures, in pure Kotlin.
 *
 * Raw formats are those of CryptoKit's `rawRepresentation`, and so of the Omnipod 5 protocol:
 * - private key: the 32-byte big-endian scalar;
 * - public key: 64 bytes, X || Y, **without** the 0x04 prefix. The 65-byte form with the prefix
 *   (SEC 1 "uncompressed", CryptoKit `x963Representation`) is what cryptography-kotlin calls RAW.
 *   [rawFromUncompressed] and [uncompressedFromRaw] convert between the two.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../pod/util/P256Codec.kt` (sizes) and the DER
 * helpers of `comm/pair/O5CertificateStore.kt` (`derSignatureToRaw`, `rawSignatureToDer`, the DER
 * length and integer helpers). Upstream does them with `java.math.BigInteger`, which does not exist
 * in common code. Here the same rules are written on bytes, and give the same bytes:
 * - reading a DER INTEGER keeps the value `BigInteger(bytes).toByteArray()` gives: the shortest
 *   two's complement form ([minimalTwosComplement]);
 * - writing one uses the bytes of `BigInteger(1, value).toByteArray()`: leading zero bytes removed,
 *   one 0x00 added when the top bit is set, and zero is the single byte 0x00 ([derPositiveInteger]);
 * - `toFixedLengthBytes` keeps the upstream rules, including its zero padding of a short negative
 *   value ([toFixedLength]).
 * The JVM test `JvmP256OracleTest` checks these rules against `BigInteger` on many random values.
 *
 * The java.security parts of upstream `P256Codec` (`decodePrivateKey`, `decodePublicKey`,
 * `ecParameterSpec`) stay on the platform, in `JvmP256Crypto`.
 */
object P256Codec {

    const val SCALAR_LENGTH_BYTES = 32

    /** Raw public key length: 64 bytes (X || Y), no 0x04 prefix. */
    const val RAW_POINT_LENGTH_BYTES = 64

    /** SEC 1 uncompressed public key length: 0x04 || X || Y. */
    const val UNCOMPRESSED_POINT_LENGTH_BYTES = 65

    /** Raw signature length: r || s. */
    const val RAW_SIGNATURE_LENGTH_BYTES = 64

    private const val UNCOMPRESSED_PREFIX: Byte = 0x04
    private const val DER_SEQUENCE: Byte = 0x30
    private const val DER_INTEGER: Byte = 0x02

    /** The 64-byte X || Y form of a 65-byte 0x04 || X || Y public key. */
    fun rawFromUncompressed(point: ByteArray): ByteArray {
        require(point.size == UNCOMPRESSED_POINT_LENGTH_BYTES && point[0] == UNCOMPRESSED_PREFIX) {
            "P-256 uncompressed public key must be $UNCOMPRESSED_POINT_LENGTH_BYTES bytes starting with 04, got ${point.size}"
        }
        return point.copyOfRange(1, UNCOMPRESSED_POINT_LENGTH_BYTES)
    }

    /** The 65-byte 0x04 || X || Y form of a 64-byte X || Y public key. */
    fun uncompressedFromRaw(rawPoint: ByteArray): ByteArray {
        require(rawPoint.size == RAW_POINT_LENGTH_BYTES) {
            "P-256 public key must be $RAW_POINT_LENGTH_BYTES raw bytes (X || Y, no prefix), got ${rawPoint.size}"
        }
        return byteArrayOf(UNCOMPRESSED_PREFIX) + rawPoint
    }

    /**
     * DER `SEQUENCE { INTEGER r, INTEGER s }` to raw r || s (64 bytes), with the upstream rules.
     *
     * As upstream, this is lenient: it does not check what follows the two integers, nor that the
     * lengths are minimal. It throws for input it cannot read (IllegalArgumentException,
     * IndexOutOfBoundsException, NumberFormatException for an empty integer, IllegalStateException
     * for a value longer than 32 bytes), as upstream does.
     */
    fun derSignatureToRaw(der: ByteArray): ByteArray {
        require(der.isNotEmpty() && der[0] == DER_SEQUENCE) { "Expected DER SEQUENCE tag" }
        val (_, seqContentStart) = readDerLength(der, 1)

        val (r, afterR) = readDerInteger(der, seqContentStart)
        val (s, _) = readDerInteger(der, afterR)

        return toFixedLength(r, SCALAR_LENGTH_BYTES) + toFixedLength(s, SCALAR_LENGTH_BYTES)
    }

    /** Raw r || s (64 bytes) to DER `SEQUENCE { INTEGER r, INTEGER s }`, as upstream. */
    fun rawSignatureToDer(raw: ByteArray): ByteArray {
        require(raw.size == RAW_SIGNATURE_LENGTH_BYTES) { "Raw ECDSA signature must be 64 bytes (r || s), got ${raw.size}" }
        val body = encodeDerInteger(derPositiveInteger(raw.copyOfRange(0, 32))) +
            encodeDerInteger(derPositiveInteger(raw.copyOfRange(32, 64)))
        return byteArrayOf(DER_SEQUENCE) + encodeDerLength(body.size) + body
    }

    /**
     * Raw r || s of a DER signature that is exactly in canonical DER form, or null.
     *
     * Canonical means: the bytes are what [rawSignatureToDer] writes for the same r and s. So
     * minimal lengths, no extra leading zero, no negative integer, nothing after the sequence, and
     * r and s of at most 32 bytes.
     *
     * Not in upstream. Upstream gives the DER signature to java.security, which reads it with its
     * own strict DER rules (BoringSSL on Android) and throws for anything else. Common code has no
     * such parser, and CryptoKit's may differ, so the O5 code uses this one on every platform.
     */
    fun canonicalDerSignatureToRawOrNull(der: ByteArray): ByteArray? {
        val raw = try {
            derSignatureToRaw(der)
        } catch (_: Exception) {
            return null
        }
        return if (rawSignatureToDer(raw).contentEquals(der)) raw else null
    }

    /**
     * Reads a DER length at [offset]. Returns (length, offset of the content).
     * Short form (one byte) and long form (0x8n and n bytes). Same as upstream.
     */
    internal fun readDerLength(data: ByteArray, offset: Int): Pair<Int, Int> {
        val firstByte = data[offset].toInt() and 0xFF
        return if (firstByte and 0x80 == 0) {
            Pair(firstByte, offset + 1)
        } else {
            val numLenBytes = firstByte and 0x7f
            require(numLenBytes > 0 && offset + 1 + numLenBytes <= data.size) { "Malformed DER length" }
            var len = 0
            for (i in 0 until numLenBytes) {
                len = (len shl 8) or (data[offset + 1 + i].toInt() and 0xFF)
            }
            Pair(len, offset + 1 + numLenBytes)
        }
    }

    /** A DER length, short form below 0x80, else the shortest long form. Same as upstream. */
    internal fun encodeDerLength(length: Int): ByteArray {
        if (length < 0x80) return byteArrayOf(length.toByte())
        var remaining = length
        val bytes = ArrayDeque<Byte>()
        while (remaining > 0) {
            bytes.addFirst((remaining and 0xFF).toByte())
            remaining = remaining shr 8
        }
        return byteArrayOf((0x80 or bytes.size).toByte()) + bytes.toByteArray()
    }

    /**
     * Reads a DER INTEGER (tag 0x02) at [offset]. Returns (value, offset after the integer), the
     * value being what upstream `BigInteger(bytes).toByteArray()` gives.
     */
    private fun readDerInteger(data: ByteArray, offset: Int): Pair<ByteArray, Int> {
        require(data[offset] == DER_INTEGER) { "Expected DER INTEGER tag" }
        val (len, contentStart) = readDerLength(data, offset + 1)
        val bytes = data.copyOfRange(contentStart, contentStart + len)
        return Pair(minimalTwosComplement(bytes), contentStart + len)
    }

    private fun encodeDerInteger(content: ByteArray): ByteArray =
        byteArrayOf(DER_INTEGER) + encodeDerLength(content.size) + content

    /**
     * The bytes of `BigInteger(bytes).toByteArray()`: the same signed value in its shortest two's
     * complement form. Throws NumberFormatException for no bytes, as `BigInteger` does.
     */
    internal fun minimalTwosComplement(bytes: ByteArray): ByteArray {
        if (bytes.isEmpty()) throw NumberFormatException("Zero length BigInteger")
        var start = 0
        if (bytes[0] >= 0) {
            while (start < bytes.size - 1 && bytes[start] == 0.toByte() && bytes[start + 1] >= 0) start++
        } else {
            while (start < bytes.size - 1 && bytes[start] == (-1).toByte() && bytes[start + 1] < 0) start++
        }
        return bytes.copyOfRange(start, bytes.size)
    }

    /**
     * The bytes of `BigInteger(1, magnitude).toByteArray()`: leading zero bytes removed, a 0x00 put
     * in front when the top bit is set, and the single byte 0x00 for zero.
     */
    internal fun derPositiveInteger(magnitude: ByteArray): ByteArray {
        var start = 0
        while (start < magnitude.size && magnitude[start] == 0.toByte()) start++
        if (start == magnitude.size) return byteArrayOf(0)
        val value = magnitude.copyOfRange(start, magnitude.size)
        return if (value[0] < 0) byteArrayOf(0) + value else value
    }

    /**
     * Upstream `BigInteger.toFixedLengthBytes(length)` on the bytes of `BigInteger.toByteArray()`:
     * keep exactly [length] bytes, drop one leading 0x00, or pad with zero bytes in front.
     */
    internal fun toFixedLength(raw: ByteArray, length: Int): ByteArray =
        when {
            raw.size == length                             -> raw
            raw.size == length + 1 && raw[0] == 0.toByte() -> raw.copyOfRange(1, raw.size)
            raw.size < length                              -> ByteArray(length - raw.size) + raw
            else                                           -> throw IllegalStateException(
                "Value does not fit in $length bytes (got ${raw.size})"
            )
        }
}
