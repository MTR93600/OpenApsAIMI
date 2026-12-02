package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.pump.omnipod.dashctl.comm.exceptions.PairingException
import app.aaps.pump.omnipod.o5ctl.crypto.P256Codec
import app.aaps.pump.omnipod.o5ctl.crypto.platformP256Crypto
import app.aaps.pump.omnipod.o5ctl.util.JavaBase64
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import app.aaps.pump.omnipod.o5ctl.util.WarningRecorder
import app.aaps.pump.omnipod.o5ctl.util.hexBytes
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [O5CertificateStore]: pure crypto and DER logic, no BLE. Port of the upstream (milos/o5)
 * `O5CertificateStoreTest`, same cases, plus checks on synthetic X.509 certificates built by
 * [TestDer]. Keys are made at run time; no real credential is used.
 *
 * [O5RegistrationData] is a process-wide registry keyed by controllerId, so every test uses its own
 * controllerId and removes it afterwards.
 */
class O5CertificateStoreTest {

    private val p256 = platformP256Crypto()
    private val usedControllerIds = mutableListOf<Long>()

    @AfterTest
    fun tearDown() {
        usedControllerIds.forEach { O5RegistrationData.remove(it) }
        usedControllerIds.clear()
    }

    private fun installValidRegistration(controllerId: Long, tlsCertificateBase64: String = ""): O5RegistrationData {
        usedControllerIds.add(controllerId)
        val privateKey = p256.generatePrivateKey()
        val publicKey = p256.publicFromPrivate(privateKey)
        val data = O5RegistrationData(
            controllerId = controllerId,
            privateKeyHex = privateKey.toO5Hex(),
            publicKeyHex = publicKey.toO5Hex(),
            intermediateCABase64 = "",
            tlsCertificateBase64 = tlsCertificateBase64
        )
        O5RegistrationData.install(data, O5RegistrationData.O5RegistrationSource.DOWNLOADED)
        return data
    }

    @Test
    fun constructorThrowsWhenNoRegistrationDataIsInstalled() {
        val e = assertFailsWith<PairingException> { O5CertificateStore(NoLogger, p256, 0x11223344L) }
        assertEquals("No O5 registration data found for controller id 0x11223344", e.message)
    }

    @Test
    fun constructorSucceedsAndExposesRegistrationFieldsWhenAMatchingKeyPairIsInstalled() {
        val controllerId = 0xAABBCCDDL
        val data = installValidRegistration(controllerId)

        val store = O5CertificateStore(NoLogger, p256, controllerId)

        assertEquals(controllerId, store.controllerId)
        assertContentEquals(data.publicKey, store.signingPublicKeyRaw)
    }

    @Test
    fun controllerIdDataIsTheBigEndian4ByteRepresentation() {
        val controllerId = 0x01020304L
        installValidRegistration(controllerId)

        val store = O5CertificateStore(NoLogger, p256, controllerId)

        assertContentEquals(byteArrayOf(0x01, 0x02, 0x03, 0x04), store.controllerIdData)
    }

    @Test
    fun constructorThrowsWhenTheStoredPublicKeyDoesNotMatchThePrivateKey() {
        val controllerId = 0x99887766L
        usedControllerIds.add(controllerId)
        val privateKey = p256.generatePrivateKey()
        val unrelatedPublicKey = p256.publicFromPrivate(p256.generatePrivateKey())
        O5RegistrationData.install(
            O5RegistrationData(
                controllerId = controllerId,
                privateKeyHex = privateKey.toO5Hex(),
                publicKeyHex = unrelatedPublicKey.toO5Hex(),
                intermediateCABase64 = "",
                tlsCertificateBase64 = ""
            ),
            source = O5RegistrationData.O5RegistrationSource.DOWNLOADED,
        )

        val e = assertFailsWith<PairingException> { O5CertificateStore(NoLogger, p256, controllerId) }
        assertEquals("O5 signing public key mismatch for controller id 0x99887766", e.message)
    }

    @Test
    fun constructorThrowsForAPrivateKeyThatIsNot32Bytes() {
        val controllerId = 0x99887767L
        usedControllerIds.add(controllerId)
        O5RegistrationData.install(
            O5RegistrationData(controllerId, "0102", "0304", "", ""),
            source = O5RegistrationData.O5RegistrationSource.IMPORTED,
        )
        assertFailsWith<IllegalArgumentException> { O5CertificateStore(NoLogger, p256, controllerId) }
    }

    @Test
    fun signRawProducesASignatureVerifySignatureAcceptsAgainstTheMatchingPublicKey() {
        val controllerId = 0x12345678L
        val data = installValidRegistration(controllerId)
        val store = O5CertificateStore(NoLogger, p256, controllerId)
        val message = "the quick brown fox".encodeToByteArray()

        val signature = store.signRaw(message)

        assertEquals(64, signature.size)
        assertTrue(O5CertificateStore.verifySignature(signature, message, data.publicKey))
    }

    @Test
    fun verifySignatureRejectsASignatureCheckedAgainstTheWrongPublicKey() {
        val controllerId = 0x22334455L
        installValidRegistration(controllerId)
        val store = O5CertificateStore(NoLogger, p256, controllerId)
        val message = "the quick brown fox".encodeToByteArray()
        val signature = store.signRaw(message)
        val wrongPublicKey = p256.publicFromPrivate(p256.generatePrivateKey())

        assertFalse(O5CertificateStore.verifySignature(signature, message, wrongPublicKey))
    }

    @Test
    fun verifySignatureRejectsASignatureOverDifferentData() {
        val controllerId = 0x33445566L
        val data = installValidRegistration(controllerId)
        val store = O5CertificateStore(NoLogger, p256, controllerId)
        val signature = store.signRaw("original message".encodeToByteArray())

        assertFalse(O5CertificateStore.verifySignature(signature, "tampered message".encodeToByteArray(), data.publicKey))
    }

    @Test
    fun derSignatureToRawAndRawSignatureToDerRoundTripARealEcdsaSignature() {
        // Upstream starts from a JCA signature. Here the DER is written by hand from the published
        // RFC 6979 A.2.5 SHA-256 signature of "sample", so it does not come from our own encoder.
        // r and s both have the top bit set, so each INTEGER gets a leading zero byte (length 0x21).
        val r = "efd48b2aacb6a8fd1140dd9cd45e81d69d2c877b56aaf991c34d0ea84eaf3716"
        val s = "f7cb1c942d657c41d436c7a1b6e29f65f3e900dbb9aff4064dc4ab2f843acda8"
        val der = ("3046" + "022100" + r + "022100" + s).hexBytes()
        val publicKey = ("60fed4ba255a9d31c961eb74c6356d68c049b8923b61fa6ce669622e60f29fb6" +
            "7903fe1008b8bc99a41ae9e95628bc64f2f1b20c2d7e9f5177a3c294d4462299").hexBytes()
        val message = "sample".encodeToByteArray()

        val raw = O5CertificateStore.derSignatureToRaw(der)
        assertContentEquals((r + s).hexBytes(), raw)

        val reDer = O5CertificateStore.rawSignatureToDer(raw)
        assertContentEquals(der, reDer)
        assertTrue(O5CertificateStore.verifySignature(der, message, publicKey))
        assertTrue(O5CertificateStore.verifySignature(raw, message, publicKey))
    }

    @Test
    fun verifySignatureAcceptsARaw64ByteSignatureDirectlyNotJustDer() {
        val controllerId = 0x44556677L
        val data = installValidRegistration(controllerId)
        val store = O5CertificateStore(NoLogger, p256, controllerId)
        val message = "raw format check".encodeToByteArray()

        val rawSignature = store.signRaw(message)

        assertEquals(64, rawSignature.size)
        assertTrue(O5CertificateStore.verifySignature(rawSignature, message, data.publicKey))
        assertTrue(O5CertificateStore.verifySignature(P256Codec.rawSignatureToDer(rawSignature), message, data.publicKey))
    }

    @Test
    fun verifySignatureReturnsFalseForAGarbagePublicKeyRatherThanThrowing() {
        val garbagePublicKey = ByteArray(64) { 0x42 }
        val garbageSignature = ByteArray(64) { 0x01 }

        assertFalse(O5CertificateStore.verifySignature(garbageSignature, "data".encodeToByteArray(), garbagePublicKey))
        assertFalse(O5CertificateStore.verifySignature(garbageSignature, "data".encodeToByteArray(), ByteArray(65)))
        assertFalse(O5CertificateStore.verifySignature(ByteArray(10), "data".encodeToByteArray(), garbagePublicKey))
    }

    private val p256SpkiHeader = byteArrayOf(
        0x30, 0x59.toByte(),
        0x30, 0x13,
        0x06, 0x07, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x02, 0x01,
        0x06, 0x08, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x03, 0x01, 0x07,
        0x03, 0x42,
        0x00,
        0x04
    )

    @Test
    fun extractP256PublicKeyFindsThe64ByteKeyFollowingTheSpkiHeader() {
        val expectedKey = ByteArray(64) { (it + 1).toByte() }
        val certDER = byteArrayOf(0x11, 0x22, 0x33) + p256SpkiHeader + expectedKey + byteArrayOf(0x44, 0x55)

        assertContentEquals(expectedKey, O5CertificateStore.extractP256PublicKey(certDER))
    }

    @Test
    fun extractP256PublicKeyReturnsNullWhenTheSpkiHeaderIsAbsent() {
        val certDER = ByteArray(100) { it.toByte() }

        assertNull(O5CertificateStore.extractP256PublicKey(certDER))
    }

    @Test
    fun extractP256PublicKeyReturnsNullWhenThereIsNotEnoughTrailingDataForAFullKey() {
        val certDER = p256SpkiHeader + ByteArray(10)

        assertNull(O5CertificateStore.extractP256PublicKey(certDER))
    }

    @Test
    fun extractP256PublicKeyBase64OverloadDecodesThenExtracts() {
        val expectedKey = ByteArray(64) { (it * 3).toByte() }
        val certDER = p256SpkiHeader + expectedKey
        val certDERBase64 = JavaBase64.encode(certDER)

        assertContentEquals(expectedKey, O5CertificateStore.extractP256PublicKey(certDERBase64))
    }

    @Test
    fun extractP256PublicKeyBase64OverloadReturnsNullForInvalidBase64() {
        assertNull(O5CertificateStore.extractP256PublicKey("not valid base64!!"))
    }

    @Test
    fun extractSerialNumberHandlesTheV3ExplicitVersionTagPattern() {
        val serial = byteArrayOf(0x01, 0x02, 0x03)
        val v3Pattern = byteArrayOf(0xa0.toByte(), 0x03, 0x02, 0x01, 0x02, 0x02)
        val certDER = byteArrayOf(0x30, 0x10) + v3Pattern + byteArrayOf(serial.size.toByte()) + serial + byteArrayOf(0x00, 0x00)

        assertContentEquals(serial, O5CertificateStore.extractSerialNumber(certDER))
    }

    @Test
    fun extractSerialNumberFallsBackToV1ParsingWhenThereIsNoVersionTag() {
        val serial = byteArrayOf(0x0A, 0x0B)
        val certDER = byteArrayOf(0x30, 0x06, 0x30, 0x04, 0x02, 0x02) + serial

        assertContentEquals(serial, O5CertificateStore.extractSerialNumber(certDER))
    }

    @Test
    fun extractSerialNumberReturnsNullForMalformedInput() {
        assertNull(O5CertificateStore.extractSerialNumber(byteArrayOf(0x01, 0x02)))
    }

    @Test
    fun extractSerialNumberThrowsForABrokenLongFormLengthAsUpstream() {
        assertFailsWith<IllegalArgumentException> { O5CertificateStore.extractSerialNumber(byteArrayOf(0x30, 0x84.toByte(), 0x01, 0x02, 0x03)) }
    }

    @Test
    fun syntheticV3AndV1CertificatesGiveTheirKeyAndSerial() {
        val privateKey = p256.generatePrivateKey()
        val publicKey = p256.publicFromPrivate(privateKey)
        val serial = byteArrayOf(0x12, 0x34, 0x56)
        // A long name makes the outer lengths long form (0x82), for the v1 path.
        for (version3 in listOf(true, false)) {
            val cert = TestDer.certificate(p256, privateKey, publicKey, serial, version3, commonName = "o5ctl test ".repeat(30))
            assertContentEquals(publicKey, O5CertificateStore.extractP256PublicKey(cert), "version3=$version3")
            assertContentEquals(serial, O5CertificateStore.extractSerialNumber(cert), "version3=$version3")
        }
    }

    @Test
    fun aTlsCertificateWithoutAP256KeyOnlyLogsAWarning() {
        val controllerId = 0x55667788L
        installValidRegistration(controllerId, tlsCertificateBase64 = JavaBase64.encode(byteArrayOf(0x30, 0x03, 0x02, 0x01, 0x01)))
        val logger = WarningRecorder()

        assertEquals(controllerId, O5CertificateStore(logger, p256, controllerId).controllerId)
        assertEquals(
            listOf("O5CertificateStore: could not extract P-256 public key from TLS certificate for controller 0x55667788"),
            logger.warnings
        )
    }
}
