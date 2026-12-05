package app.aaps.pump.omnipod.o5ctl.crypto

import app.aaps.pump.omnipod.o5ctl.comm.pair.O5CertificateStore
import app.aaps.pump.omnipod.o5ctl.comm.pair.TestDer
import app.aaps.pump.omnipod.o5ctl.util.JavaBase64
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Cross-checks on the JVM against java.security and `java.math.BigInteger`, which upstream (milos/o5)
 * uses directly. These make sure the pure Kotlin byte rules in common code give what upstream gives.
 */
class JvmP256OracleTest {

    private val p256 = JvmP256Crypto()
    private val random = Random(20261202)

    private fun BigInteger.upstreamFixed(length: Int): ByteArray {
        val raw = toByteArray()
        return when {
            raw.size == length                             -> raw
            raw.size == length + 1 && raw[0] == 0.toByte() -> raw.copyOfRange(1, raw.size)
            raw.size < length                              -> ByteArray(length - raw.size) + raw
            else                                           -> throw IllegalStateException("too long")
        }
    }

    @Test
    fun publicFromPrivateMatchesTheJcaKeyPair() {
        val generator = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        repeat(20) {
            val pair = generator.generateKeyPair()
            val s = (pair.private as ECPrivateKey).s.upstreamFixed(32)
            val w = (pair.public as ECPublicKey).w
            assertContentEquals(w.affineX.upstreamFixed(32) + w.affineY.upstreamFixed(32), p256.publicFromPrivate(s))
        }
    }

    @Test
    fun signaturesCrossBetweenTheSeamAndJca() {
        val generator = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        repeat(20) { i ->
            val pair = generator.generateKeyPair()
            val s = (pair.private as ECPrivateKey).s.upstreamFixed(32)
            val publicRaw = p256.publicFromPrivate(s)
            val message = "message $i".encodeToByteArray()

            val fromSeam = P256Codec.rawSignatureToDer(p256.signRaw(s, message))
            val jcaVerify = Signature.getInstance("SHA256withECDSA").apply { initVerify(pair.public); update(message) }
            assertTrue(jcaVerify.verify(fromSeam))

            val jcaDer = Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private); update(message) }.sign()
            assertContentEquals(jcaDer, P256Codec.canonicalDerSignatureToRawOrNull(jcaDer)?.let(P256Codec::rawSignatureToDer), "JCA signatures are canonical DER")
            assertTrue(O5CertificateStore.verifySignature(jcaDer, message, publicRaw, p256))
            assertTrue(p256.verifyRaw(publicRaw, message, P256Codec.derSignatureToRaw(jcaDer)))
        }
    }

    @Test
    fun rawToDerMatchesBigInteger() {
        repeat(2000) {
            val r = randomScalar()
            val s = randomScalar()
            val expected = run {
                fun int(v: ByteArray): ByteArray {
                    val content = BigInteger(1, v).toByteArray()
                    return byteArrayOf(0x02, content.size.toByte()) + content
                }
                val body = int(r) + int(s)
                byteArrayOf(0x30, body.size.toByte()) + body
            }
            assertContentEquals(expected, P256Codec.rawSignatureToDer(r + s))
        }
    }

    @Test
    fun derIntegerReadingMatchesBigInteger() {
        repeat(5000) {
            val length = 1 + random.nextInt(33)
            val content = random.nextBytes(length).also {
                // Many leading 00 and ff bytes, to hit the redundant-sign-byte cases.
                if (random.nextBoolean()) for (i in 0 until random.nextInt(length)) it[i] = if (random.nextBoolean()) 0 else -1
            }
            val value = BigInteger(content)
            assertContentEquals(value.toByteArray(), P256Codec.minimalTwosComplement(content))
            val upstream = runCatching { value.upstreamFixed(32) }.getOrNull()
            val ours = runCatching { P256Codec.toFixedLength(P256Codec.minimalTwosComplement(content), 32) }.getOrNull()
            assertEquals(upstream?.toList(), ours?.toList())
        }
    }

    private fun randomScalar(): ByteArray {
        val bytes = random.nextBytes(32)
        when (random.nextInt(4)) {
            0 -> for (i in 0 until random.nextInt(32)) bytes[i] = 0
            1 -> bytes[0] = (bytes[0].toInt() or 0x80).toByte()
            2 -> bytes[0] = (bytes[0].toInt() and 0x7f).toByte()
        }
        return bytes
    }

    @Test
    fun base64MatchesJavaUtilBase64() {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val extra = "==-_ \n!é"
        repeat(20000) {
            val length = random.nextInt(10)
            val text = buildString {
                repeat(length) {
                    append(if (random.nextInt(6) == 0) extra[random.nextInt(extra.length)] else alphabet[random.nextInt(alphabet.length)])
                }
            }
            val java = runCatching { Base64.getDecoder().decode(text) }
            val ours = runCatching { JavaBase64.decode(text) }
            assertEquals(java.isSuccess, ours.isSuccess, "\"$text\": java=${java.exceptionOrNull()} ours=${ours.exceptionOrNull()}")
            if (java.isSuccess) assertContentEquals(java.getOrThrow(), ours.getOrThrow(), "\"$text\"")
            if (java.isFailure) assertTrue(ours.exceptionOrNull() is IllegalArgumentException)
        }
        repeat(500) {
            val bytes = random.nextBytes(random.nextInt(40))
            assertEquals(Base64.getEncoder().encodeToString(bytes), JavaBase64.encode(bytes))
        }
    }

    @Test
    fun testCertificatesAreRealX509AndTheExtractorsAgreeWithJava() {
        val privateKey = p256.generatePrivateKey()
        val publicKey = p256.publicFromPrivate(privateKey)
        val serial = byteArrayOf(0x12, 0x34, 0x56)
        for (version3 in listOf(true, false)) {
            val der = TestDer.certificate(p256, privateKey, publicKey, serial, version3, commonName = "o5ctl test ".repeat(30))
            val cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
            cert.verify(cert.publicKey)
            assertEquals(if (version3) 3 else 1, cert.version)
            assertContentEquals(serial, O5CertificateStore.extractSerialNumber(der))
            assertEquals(BigInteger(1, serial), cert.serialNumber)
            val w = (cert.publicKey as ECPublicKey).w
            assertContentEquals(w.affineX.upstreamFixed(32) + w.affineY.upstreamFixed(32), O5CertificateStore.extractP256PublicKey(der))
        }
    }
}
