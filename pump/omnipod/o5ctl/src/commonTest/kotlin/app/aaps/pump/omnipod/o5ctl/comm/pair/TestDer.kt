package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.pump.omnipod.o5ctl.crypto.P256Codec
import app.aaps.pump.omnipod.o5ctl.crypto.P256Crypto
import app.aaps.pump.omnipod.o5ctl.util.hexBytes

/**
 * A tiny DER writer, to build synthetic X.509 certificates for the tests. These are never real
 * Omnipod 5 certificates: the subject is "o5ctl test", the key is made at run time and the
 * certificate is signed by its own key. The JVM test checks that java.security reads them as X.509.
 */
object TestDer {

    val OID_EC_PUBLIC_KEY = "2a8648ce3d0201".hexBytes()
    val OID_P256 = "2a8648ce3d030107".hexBytes()
    val OID_ECDSA_SHA256 = "2a8648ce3d040302".hexBytes()
    private val OID_COMMON_NAME = "550403".hexBytes()

    fun tlv(tag: Int, content: ByteArray): ByteArray =
        byteArrayOf(tag.toByte()) + P256Codec.encodeDerLength(content.size) + content

    fun seq(vararg parts: ByteArray): ByteArray = tlv(0x30, concat(parts))
    fun set(vararg parts: ByteArray): ByteArray = tlv(0x31, concat(parts))
    fun integer(value: ByteArray): ByteArray = tlv(0x02, value)
    fun oid(value: ByteArray): ByteArray = tlv(0x06, value)
    fun bitString(value: ByteArray): ByteArray = tlv(0x03, byteArrayOf(0) + value)
    fun utf8(text: String): ByteArray = tlv(0x0c, text.encodeToByteArray())
    fun utcTime(text: String): ByteArray = tlv(0x17, text.encodeToByteArray())

    /** SubjectPublicKeyInfo of a 64-byte (X || Y) P-256 public key. */
    fun spki(publicKey: ByteArray): ByteArray =
        seq(seq(oid(OID_EC_PUBLIC_KEY), oid(OID_P256)), bitString(byteArrayOf(0x04) + publicKey))

    /**
     * A self-signed X.509 certificate of [publicKey], signed by [privateKey] with ECDSA SHA-256.
     * [version3] false makes a v1 certificate (no version field). [commonName] sets the size.
     */
    fun certificate(
        p256: P256Crypto,
        privateKey: ByteArray,
        publicKey: ByteArray,
        serial: ByteArray,
        version3: Boolean = true,
        commonName: String = "o5ctl test"
    ): ByteArray {
        val name = seq(set(seq(oid(OID_COMMON_NAME), utf8(commonName))))
        val algorithm = seq(oid(OID_ECDSA_SHA256))
        val validity = seq(utcTime("260101000000Z"), utcTime("360101000000Z"))
        val version = if (version3) tlv(0xa0, integer(byteArrayOf(2))) else ByteArray(0)
        val tbs = seq(version, integer(serial), algorithm, name, validity, name, spki(publicKey))
        val signature = P256Codec.rawSignatureToDer(p256.signRaw(privateKey, tbs))
        return seq(tbs, algorithm, bitString(signature))
    }

    private fun concat(parts: Array<out ByteArray>): ByteArray =
        parts.fold(ByteArray(0)) { acc, part -> acc + part }
}
