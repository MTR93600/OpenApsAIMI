package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.pump.omnipod.dashctl.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.dashctl.comm.exceptions.PairingException
import app.aaps.pump.omnipod.dashctl.crypto.SecureRandomBytes
import app.aaps.pump.omnipod.o5ctl.crypto.P256Crypto
import app.aaps.pump.omnipod.o5ctl.crypto.platformP256Crypto
import app.aaps.pump.omnipod.o5ctl.crypto.platformSecureRandomBytes
import app.aaps.pump.omnipod.o5ctl.util.FixedKeyP256
import app.aaps.pump.omnipod.o5ctl.util.FixedRandomBytes
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import app.aaps.pump.omnipod.o5ctl.util.hexBytes
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/**
 * [O5KeyExchange]. Port of the upstream (milos/o5) `O5KeyExchangeTest`, same cases, with fakes in
 * place of the Mockito spies. Upstream found no published vector for this key derivation, so it
 * checks sizes and layout only. Here a fixed-key known-answer test is added: fixed private keys and
 * nonces, and the expected conf and LTK computed by an independent pure Python implementation. It
 * runs on the JVM and on iOS, so a change on one platform shows up on the other.
 */
class O5KeyExchangeTest {

    private val controllerIdData = byteArrayOf(0x01, 0x02, 0x03, 0x04)

    private fun newExchange(
        keyGenerator: P256Crypto = platformP256Crypto(),
        randomBytes: SecureRandomBytes = platformSecureRandomBytes()
    ) = O5KeyExchange(NoLogger, keyGenerator, randomBytes, controllerIdData)

    /** ECDH needs a real point on the curve, standing in for the pod's public key. */
    private fun realPublicKey(): ByteArray {
        val kg = platformP256Crypto()
        return kg.publicFromPrivate(kg.generatePrivateKey())
    }

    @Test
    fun constructorGeneratesACorrectlySizedNonceAndPublicKey() {
        val ke = newExchange()

        assertEquals(O5KeyExchange.NONCE_SIZE, ke.pdmNonce.size)
        assertEquals(O5KeyExchange.PUBLIC_KEY_SIZE, ke.pdmPublic.size)
    }

    @Test
    fun constructorThrowsWhenTheRandomNonceGeneratorReturnsTheWrongSize() {
        val shortRandom = object : SecureRandomBytes {
            override fun nextBytes(length: Int): ByteArray = ByteArray(4)
        }

        assertFailsWith<PairingException> { newExchange(randomBytes = shortRandom) }
    }

    @Test
    fun constructorThrowsWhenTheKeyGeneratorReturnsAWrongSizePublicKey() {
        val p256 = platformP256Crypto()
        val badKeys = FixedKeyP256(p256, p256.generatePrivateKey(), publicKeyOverride = ByteArray(10))

        assertFailsWith<PairingException> { newExchange(keyGenerator = badKeys) }
    }

    @Test
    fun o5UpdatePodPublicDataThrowsForAWrongSizePayload() {
        val ke = newExchange()

        assertFailsWith<MessageIOException> { ke.o5UpdatePodPublicData(ByteArray(10)) }
    }

    @Test
    fun o5UpdatePodPublicDataSplitsThePayloadAndDerives16ByteConfAndLtk() {
        val ke = newExchange()
        val podPublic = realPublicKey()
        val podNonce = ByteArray(O5KeyExchange.NONCE_SIZE) { (it + 100).toByte() }

        ke.o5UpdatePodPublicData(podPublic + podNonce)

        assertContentEquals(podPublic, ke.podPublic)
        assertContentEquals(podNonce, ke.podNonce)
        assertEquals(O5KeyExchange.CMAC_SIZE, ke.conf.size)
        assertEquals(O5KeyExchange.CMAC_SIZE, ke.ltk.size)
        assertNotEquals(ke.conf.toO5Hex(), ke.ltk.toO5Hex())
    }

    @Test
    fun getSpsNonceBuildsTheDirectionPrefixed13ByteNonceFromBothPartiesFirst6Bytes() {
        val ke = newExchange()
        ke.o5UpdatePodPublicData(realPublicKey() + ByteArray(O5KeyExchange.NONCE_SIZE) { (it + 1).toByte() })

        val writeNonce = ke.getSPSNonce(O5KeyExchange.Direction.WRITE)
        val readNonce = ke.getSPSNonce(O5KeyExchange.Direction.READ)

        assertEquals(13, writeNonce.size)
        assertEquals(0x01.toByte(), writeNonce[0])
        assertContentEquals(ke.pdmNonce.copyOfRange(0, 6), writeNonce.copyOfRange(1, 7))
        assertContentEquals(ke.podNonce.copyOfRange(0, 6), writeNonce.copyOfRange(7, 13))

        assertEquals(13, readNonce.size)
        assertEquals(0x02.toByte(), readNonce[0])
        assertContentEquals(ke.podNonce.copyOfRange(0, 6), readNonce.copyOfRange(1, 7))
        assertContentEquals(ke.pdmNonce.copyOfRange(0, 6), readNonce.copyOfRange(7, 13))
    }

    @Test
    fun incrementNonceIncrementsTheFirst8BytesAsALittleEndianCounterAndLeavesTheRestUntouched() {
        val ke = newExchange()
        val originalPdmNonce = ke.pdmNonce.copyOf()

        ke.incrementNonce(O5KeyExchange.Direction.WRITE)

        assertContentEquals(originalPdmNonce.copyOfRange(8, 16), ke.pdmNonce.copyOfRange(8, 16))
        assertNotEquals(originalPdmNonce.toO5Hex(), ke.pdmNonce.toO5Hex())

        val afterFirstIncrement = ke.pdmNonce.copyOf()
        ke.incrementNonce(O5KeyExchange.Direction.WRITE)
        assertNotEquals(afterFirstIncrement.toO5Hex(), ke.pdmNonce.toO5Hex())
    }

    @Test
    fun incrementNonceWrapsALittleEndianCounterOfAll0xFFBytesToZero() {
        val allFF = ByteArray(O5KeyExchange.NONCE_SIZE) { 0xFF.toByte() }
        val ke = newExchange(randomBytes = FixedRandomBytes(allFF))

        ke.incrementNonce(O5KeyExchange.Direction.WRITE)

        assertContentEquals(ByteArray(8), ke.pdmNonce.copyOfRange(0, 8))
        assertContentEquals(ByteArray(8) { 0xFF.toByte() }, ke.pdmNonce.copyOfRange(8, 16))
    }

    @Test
    fun theCounterIsLittleEndianAndCarries() {
        val nonce = "ff00000000000000aabbccddeeff0011".hexBytes()
        assertEquals("0001000000000000aabbccddeeff0011", O5KeyExchange.addToCounter(nonce, 1).toO5Hex())
        assertEquals("fe00000000000000aabbccddeeff0011", O5KeyExchange.addToCounter(nonce, -1).toO5Hex())
        assertEquals("ffffffffffffffff0000000000000000", O5KeyExchange.addToCounter(ByteArray(16), -1).toO5Hex())
    }

    @Test
    fun buildChannelBindingTranscriptIs171BytesComposedOfTheDocumentedFieldsInOrder() {
        val ke = newExchange()
        ke.o5UpdatePodPublicData(realPublicKey() + ByteArray(O5KeyExchange.NONCE_SIZE) { (it + 1).toByte() })

        val transcript = ke.buildChannelBindingTranscript()

        assertEquals(171, transcript.size)
        assertEquals(0x01.toByte(), transcript[0])
        assertContentEquals(O5KeyExchange.FIRMWARE_ID, transcript.copyOfRange(1, 7))
        assertContentEquals(ByteArray(4), transcript.copyOfRange(7, 11))
        assertContentEquals(ke.pdmPublic, transcript.copyOfRange(11, 75))
        assertContentEquals(ke.podPublic, transcript.copyOfRange(75, 139))
        assertContentEquals(ke.pdmNonce, transcript.copyOfRange(139, 155))
        assertContentEquals(ke.podNonce, transcript.copyOfRange(155, 171))
    }

    @Test
    fun buildPodChannelBindingTranscriptUsesAPodNonceDecrementedByOneRelativeToTheCurrentValue() {
        val ke = newExchange()
        ke.o5UpdatePodPublicData(realPublicKey() + ByteArray(O5KeyExchange.NONCE_SIZE) { (it + 1).toByte() })
        val originalPodNonce = ke.podNonce.copyOf()

        ke.incrementNonce(O5KeyExchange.Direction.READ)
        val transcript = ke.buildPodChannelBindingTranscript()

        assertEquals(171, transcript.size)
        assertEquals(0x02.toByte(), transcript[0])
        assertContentEquals(originalPodNonce, transcript.copyOfRange(139, 155))
    }

    @Test
    fun fixedKeysGiveTheKnownConfAndLtk() {
        val pdmPrivate = "b80d2fc9d2136f9f22dbee5cbac7994c66649934fae32480ec79ad9f59213d2e".hexBytes()
        val pdmNonce = "000102030405060708090a0b0c0d0e0f".hexBytes()
        val podPublic = ("bd6f5018c22c5e2fd0710f228b63c7479261cfc7dc8adedc21b7c4e679555e94" +
            "b93a8fbd038483f0085765089b3ccb5c0728c391fcaeddbebbc4f5dcee99e584").hexBytes()
        val podNonce = "f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff".hexBytes()
        val ke = newExchange(FixedKeyP256(platformP256Crypto(), pdmPrivate), FixedRandomBytes(pdmNonce))

        ke.o5UpdatePodPublicData(podPublic + podNonce)

        assertEquals(
            "eb931c520b8f4b66357fe188126b531d327e48e6ce3bbfaf870d59056a76c024" +
                "29cc417ba787aaa6bbc96e5e3e2b913b02cb59a64f6e23458723cc22e5fb1d62",
            ke.pdmPublic.toO5Hex()
        )
        assertEquals("659cd5fa8f4693b24a8df8bae42c8ca6", ke.conf.toO5Hex())
        assertEquals("ad3389cf90f0cc9028af68a84e25c4c0", ke.ltk.toO5Hex())
        assertEquals("01000102030405f0f1f2f3f4f5", ke.getSPSNonce(O5KeyExchange.Direction.WRITE).toO5Hex())
        assertEquals("02f0f1f2f3f4f5000102030405", ke.getSPSNonce(O5KeyExchange.Direction.READ).toO5Hex())
    }
}
