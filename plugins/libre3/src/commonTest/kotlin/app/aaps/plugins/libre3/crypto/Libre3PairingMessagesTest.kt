package app.aaps.plugins.libre3.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Shapes and checks of the two pairing messages.
 *
 * The block maker used here is the ordinary AES of the phone, because these tests only prove the
 * shapes and the echo checks. On a real sensor the pairing messages use the sensor's own block
 * maker, which lot A5 still has to port.
 */
class Libre3PairingMessagesTest {

    private val blockMaker = Libre3AesCcm.standardAes(ByteArray(16) { it.toByte() })
    private val phoneR2 = ByteArray(16) { (it + 0x40).toByte() }
    private val sensorR1 = ByteArray(16) { (it + 0x80).toByte() }
    private val blePin = byteArrayOf(0x32, 0x25, 0xEC.toByte(), 0x72)
    private val nonce = ByteArray(7) { (it + 0x10).toByte() }

    @Test
    fun thePhase5PlainTextIsTheSensorPartThePhonePartAndThePin() {
        val plaintext = Libre3Phase5Challenge.plaintext(sensorR1, phoneR2, blePin)

        assertEquals(36, plaintext.size)
        assertContentEquals(blePin, plaintext.copyOfRange(32, 36))
    }

    @Test
    fun thePhase5MessageIs36Plus4BytesPaddedTo54OnTheWire() {
        val plaintext = Libre3Phase5Challenge.plaintext(sensorR1, phoneR2, blePin)

        val message = Libre3Phase5Challenge.encrypt(plaintext, nonce, blockMaker)

        assertEquals(36, message.ciphertext.size)
        assertEquals(4, message.tag.size)
        assertEquals(40, message.logicalBytes.size)
        assertEquals(54, message.wireBytes.size)
        assertContentEquals(ByteArray(14), message.wireBytes.copyOfRange(40, 54))
    }

    @Test
    fun `a Phase 5 message survives being written and read again`() {
        val plaintext = Libre3Phase5Challenge.plaintext(sensorR1, phoneR2, blePin)
        val message = Libre3Phase5Challenge.encrypt(plaintext, nonce, blockMaker)

        assertEquals(message, Libre3Phase5Challenge.decode(message.wireBytes))
        assertEquals(message, Libre3Phase5Challenge.decode(message.logicalBytes))
    }

    @Test
    fun `a Phase 5 message of the wrong length is refused`() {
        assertFailsWith<Libre3CryptoException> { Libre3Phase5Challenge.decode(ByteArray(53)) }
    }

    @Test
    fun `Phase 6 gives back the session keys when both echoes match`() {
        val response = buildPhase6(phoneR2, sensorR1)

        val material = response.decrypt(blockMaker, expectedPhoneR2 = phoneR2, expectedSensorR1 = sensorR1)

        assertEquals(16, material.kEnc.size)
        assertEquals(8, material.ivEnc.size)
    }

    @Test
    fun `Phase 6 is refused when the sensor does not echo what this phone sent`() {
        val response = buildPhase6(ByteArray(16) { 0x55 }, sensorR1)

        assertFailsWith<Libre3CryptoException> {
            response.decrypt(blockMaker, expectedPhoneR2 = phoneR2, expectedSensorR1 = sensorR1)
        }
    }

    @Test
    fun `Phase 6 is refused when the sensor does not echo its own random part`() {
        val response = buildPhase6(phoneR2, ByteArray(16) { 0x66 })

        assertFailsWith<Libre3CryptoException> {
            response.decrypt(blockMaker, expectedPhoneR2 = phoneR2, expectedSensorR1 = sensorR1)
        }
    }

    @Test
    fun `a Phase 6 message is 67 bytes on the wire`() {
        val response = buildPhase6(phoneR2, sensorR1)
        val wire = response.ciphertext + response.tag + response.nonce

        assertEquals(67, wire.size)
        assertEquals(response, Libre3Phase6Response.decode(wire))
        assertFailsWith<Libre3CryptoException> { Libre3Phase6Response.decode(ByteArray(66)) }
    }

    /** Builds what a sensor would send, so the reading side can be checked on its own. */
    private fun buildPhase6(echoedR2: ByteArray, echoedR1: ByteArray): Libre3Phase6Response {
        val kEnc = ByteArray(16) { (it + 0x20).toByte() }
        val ivEnc = ByteArray(8) { (it + 0x30).toByte() }
        val plaintext = echoedR2 + echoedR1 + kEnc + ivEnc
        val sealed = Libre3AesCcm.encrypt(nonce, plaintext, tagLength = 4, aes = blockMaker)
        return Libre3Phase6Response(sealed.ciphertext, sealed.tag, nonce)
    }
}
