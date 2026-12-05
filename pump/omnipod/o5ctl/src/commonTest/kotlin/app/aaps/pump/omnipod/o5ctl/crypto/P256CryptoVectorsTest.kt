package app.aaps.pump.omnipod.o5ctl.crypto

import app.aaps.pump.omnipod.o5ctl.util.hexBytes
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * [platformP256Crypto] against public vectors. Runs on the JVM (java.security) and on the iOS
 * simulator (the default cryptography-kotlin provider), so both platforms must give the same bytes.
 * The expected values were also checked with an independent pure Python P-256 implementation.
 */
class P256CryptoVectorsTest {

    private val p256 = platformP256Crypto()

    // RFC 6979, A.2.5: the P-256 key pair.
    private val rfcPrivate = "c9afa9d845ba75166b5c215767b1d6934e50c3db36e89b127b8a622b120f6721".hexBytes()
    private val rfcPublic = ("60fed4ba255a9d31c961eb74c6356d68c049b8923b61fa6ce669622e60f29fb6" +
        "7903fe1008b8bc99a41ae9e95628bc64f2f1b20c2d7e9f5177a3c294d4462299").hexBytes()

    // RFC 6979, A.2.5: the deterministic SHA-256 signature of "sample".
    private val rfcSampleSignature = ("efd48b2aacb6a8fd1140dd9cd45e81d69d2c877b56aaf991c34d0ea84eaf3716" +
        "f7cb1c942d657c41d436c7a1b6e29f65f3e900dbb9aff4064dc4ab2f843acda8").hexBytes()

    // NIST CAVS 14.1, KAS ECC CDH primitive, P-256, COUNT = 0.
    private val cavsPeerPublic = ("700c48f77f56584c5cc632ca65640db91b6bacce3a4df6b42ce7cc838833d287" +
        "db71e509e3fd9b060ddb20ba5c51dcc5948d46fbf640dfe0441782cab85fa4ac").hexBytes()
    private val cavsPrivate = "7d7dc5f71eb29ddaf80d6214632eeae03d9058af1fb6d22ed80badb62bc1a534".hexBytes()
    private val cavsPublic = ("ead218590119e8876b29146ff89ca61770c4edbbf97d38ce385ed281d8a6b230" +
        "28af61281fd35e2fa7002523acc85a429cb06ee6648325389f59edfce1405141").hexBytes()
    private val cavsShared = "46fc62106420ff012e54a434fbdd2d25ccc5852060561e68040dd7778997bd7b".hexBytes()

    // A synthetic key and a signature made with a fixed k (k = 866) by the Python reference, so the
    // same bytes are checked on both platforms. r has its top bit set and s starts with a zero byte,
    // the two cases where DER and raw differ in length.
    private val testPrivate = "b80d2fc9d2136f9f22dbee5cbac7994c66649934fae32480ec79ad9f59213d2e".hexBytes()
    private val testPublic = ("eb931c520b8f4b66357fe188126b531d327e48e6ce3bbfaf870d59056a76c024" +
        "29cc417ba787aaa6bbc96e5e3e2b913b02cb59a64f6e23458723cc22e5fb1d62").hexBytes()
    private val testMessage = "o5ctl cross platform signature".encodeToByteArray()
    private val testSignature = ("c0bd139c988dbdccc4b272ba62281430a9d855ae1315f29665de9520d6220344" +
        "00cfc92522f2d0b57283593c095048ce6a58c5541c97df2bbcce2acd10c99ebc").hexBytes()

    @Test
    fun publicFromPrivateGivesTheRfc6979PublicKey() {
        assertEquals(rfcPublic.toO5Hex(), p256.publicFromPrivate(rfcPrivate).toO5Hex())
    }

    @Test
    fun publicFromPrivateGivesTheCavsPublicKey() {
        assertEquals(cavsPublic.toO5Hex(), p256.publicFromPrivate(cavsPrivate).toO5Hex())
        assertEquals(testPublic.toO5Hex(), p256.publicFromPrivate(testPrivate).toO5Hex())
    }

    @Test
    fun theRfc6979SignatureOfSampleVerifies() {
        assertTrue(p256.verifyRaw(rfcPublic, "sample".encodeToByteArray(), rfcSampleSignature))
        assertFalse(p256.verifyRaw(rfcPublic, "samplf".encodeToByteArray(), rfcSampleSignature))
        assertFalse(p256.verifyRaw(cavsPublic, "sample".encodeToByteArray(), rfcSampleSignature))
    }

    @Test
    fun theFixedSignatureVerifiesOnThisPlatform() {
        assertTrue(p256.verifyRaw(testPublic, testMessage, testSignature))
        val flipped = testSignature.copyOf().also { it[10] = (it[10].toInt() xor 0x40).toByte() }
        assertFalse(p256.verifyRaw(testPublic, testMessage, flipped))
    }

    @Test
    fun ecdhGivesTheCavsSharedSecret() {
        assertContentEquals(cavsShared, p256.computeSharedSecret(cavsPrivate, cavsPeerPublic))
    }

    @Test
    fun ecdhIsTheSameFromBothSides() {
        val a = p256.generatePrivateKey()
        val b = p256.generatePrivateKey()
        val ab = p256.computeSharedSecret(a, p256.publicFromPrivate(b))
        val ba = p256.computeSharedSecret(b, p256.publicFromPrivate(a))
        assertEquals(32, ab.size)
        assertContentEquals(ab, ba)
    }

    @Test
    fun sizesAre32And64And64() {
        val privateKey = p256.generatePrivateKey()
        assertEquals(32, privateKey.size)
        val publicKey = p256.publicFromPrivate(privateKey)
        assertEquals(64, publicKey.size, "a public key is X || Y, without the 04 prefix")
        val signature = p256.signRaw(privateKey, "data".encodeToByteArray())
        assertEquals(64, signature.size)
        assertTrue(p256.verifyRaw(publicKey, "data".encodeToByteArray(), signature))
    }

    @Test
    fun generatedKeysDiffer() {
        assertNotEquals(p256.generatePrivateKey().toO5Hex(), p256.generatePrivateKey().toO5Hex())
    }

    @Test
    fun signThenVerifyAndRefuseOtherData() {
        val signature = p256.signRaw(rfcPrivate, "message".encodeToByteArray())
        assertTrue(p256.verifyRaw(rfcPublic, "message".encodeToByteArray(), signature))
        assertFalse(p256.verifyRaw(rfcPublic, "massage".encodeToByteArray(), signature))
    }

    @Test
    fun verifyRawIsFalseAndDoesNotThrowForBadInput() {
        val data = "data".encodeToByteArray()
        assertFalse(p256.verifyRaw(ByteArray(64) { 0x42 }, data, ByteArray(64) { 0x01 }), "point not on the curve")
        assertFalse(p256.verifyRaw(rfcPublic.copyOf(63), data, rfcSampleSignature), "short public key")
        assertFalse(p256.verifyRaw(rfcPublic, data, rfcSampleSignature.copyOf(63)), "short signature")
        assertFalse(p256.verifyRaw(rfcPublic, data, ByteArray(64)), "r and s zero")
        assertFalse(p256.verifyRaw(rfcPublic, data, ByteArray(64) { 0xff.toByte() }), "r and s above the order")
    }

    @Test
    fun uncompressedConversionAddsAndRemovesThe04Prefix() {
        val uncompressed = P256Codec.uncompressedFromRaw(rfcPublic)
        assertEquals(65, uncompressed.size)
        assertEquals(0x04, uncompressed[0].toInt())
        assertContentEquals(rfcPublic, P256Codec.rawFromUncompressed(uncompressed))
    }
}
