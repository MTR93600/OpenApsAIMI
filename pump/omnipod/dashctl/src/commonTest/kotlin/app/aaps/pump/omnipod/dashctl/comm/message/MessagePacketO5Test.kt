package app.aaps.pump.omnipod.dashctl.comm.message

import app.aaps.pump.omnipod.dashctl.comm.Id
import app.aaps.pump.omnipod.dashctl.parity.parityHex
import app.aaps.pump.omnipod.dashctl.parity.toParityHex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The Omnipod 5 changes of [MessagePacket] (milos/o5), and the type byte fix of Q4.
 *
 * The first three tests are the port of the upstream `MessagePacketTest`: [MessagePacket.signatureData]
 * goes after the payload on the wire but is NOT counted in the size field of the 16-byte header.
 * Otherwise the pod would rebuild a different AES-CCM header and refuse every signed command.
 */
class MessagePacketO5Test {

    private fun packet(payload: ByteArray, signatureData: ByteArray? = null) = MessagePacket(
        type = MessageType.ENCRYPTED_SIGNED,
        source = Id.fromInt(1),
        destination = Id.fromInt(2),
        payload = payload,
        sequenceNumber = 1,
        signatureData = signatureData
    )

    @Test
    fun signatureDataIsAppendedAfterThePayloadOnTheWire() {
        val payload = byteArrayOf(0x01, 0x02, 0x03)
        val signature = ByteArray(64) { 0x7F }

        val bytes = packet(payload, signature).asByteArray()

        assertEquals(16 + payload.size + signature.size, bytes.size)
        assertContentEquals(payload, bytes.copyOfRange(16, 16 + payload.size))
        assertContentEquals(signature, bytes.copyOfRange(16 + payload.size, bytes.size))
    }

    @Test
    fun theHeaderSizeFieldIsTheSameWithOrWithoutASignature() {
        val payload = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)
        val signature = ByteArray(64) { 0x11 }

        val unsigned = packet(payload, signatureData = null).asByteArray()
        val signed = packet(payload, signatureData = signature).asByteArray()

        assertContentEquals(unsigned.copyOfRange(6, 8), signed.copyOfRange(6, 8))
        assertContentEquals(unsigned.copyOfRange(0, 16), signed.copyOfRange(0, 16))
    }

    @Test
    fun noSignatureDataMeansNothingExtraIsAppended() {
        val payload = byteArrayOf(0x0A, 0x0B)

        val bytes = packet(payload, signatureData = null).asByteArray()

        assertEquals(16 + payload.size, bytes.size)
    }

    @Test
    fun aSignedMessageDoesNotCountItsTagInTheSizeFieldLikeAnEncryptedOne() {
        // 10 bytes of ciphertext + 8 bytes of tag: the size field says 10 for both types.
        val payload = ByteArray(18) { it.toByte() }
        val signed = packet(payload).asByteArray()
        val encrypted = packet(payload).copy(type = MessageType.ENCRYPTED).asByteArray()

        assertEquals("0140", signed.copyOfRange(6, 8).toParityHex())
        assertEquals("0140", encrypted.copyOfRange(6, 8).toParityHex())
    }

    @Test
    fun aSignedMessageParsesWithItsTagAndWithoutTheSignature() {
        val payload = ByteArray(18) { it.toByte() }
        val bytes = packet(payload, ByteArray(64) { 0x33 }).asByteArray()

        val parsed = MessagePacket.parse(bytes)

        assertEquals(MessageType.ENCRYPTED_SIGNED, parsed.type)
        assertContentEquals(payload, parsed.payload)
        assertNull(parsed.signatureData)
    }

    // ---------------------------------------------------------------- Q4: type from flag byte 2

    /**
     * Q4: the type is read from the second flag byte, where [MessagePacket.asByteArray] writes it.
     * An encrypted message with eqos 0 (the phone ACK) now reads as ENCRYPTED and keeps its 8-byte
     * tag. The old Dash code read the eqos bits of the first flag byte and got CLEAR, without tag.
     */
    @Test
    fun anEncryptedMessageWithEqosZeroReadsAsEncryptedWithItsTag() {
        val payload = ByteArray(8) { 0x55 } // an ACK: no plaintext, only the tag
        val bytes = MessagePacket(
            type = MessageType.ENCRYPTED,
            source = Id.fromInt(1),
            destination = Id.fromInt(2),
            payload = payload,
            sequenceNumber = 9,
            ack = true,
            ackNumber = 3,
            eqos = 0
        ).asByteArray()

        val parsed = MessagePacket.parse(bytes)

        assertEquals(MessageType.ENCRYPTED, parsed.type)
        assertContentEquals(payload, parsed.payload)
    }

    /**
     * Q4: a pairing message with eqos 1 reads as PAIRING, without a tag. The old code read the eqos
     * bit as type 1 (ENCRYPTED) and looked for 8 bytes that are not there.
     */
    @Test
    fun aPairingMessageWithEqosOneReadsAsPairing() {
        val payload = ByteArray(20) { (it + 1).toByte() }
        val bytes = MessagePacket(
            type = MessageType.PAIRING,
            source = Id.fromInt(1),
            destination = Id.fromInt(2),
            payload = payload,
            sequenceNumber = 1,
            eqos = 1
        ).asByteArray()

        val parsed = MessagePacket.parse(bytes)

        assertEquals(MessageType.PAIRING, parsed.type)
        assertContentEquals(payload, parsed.payload)
    }

    /** Every type and eqos the encoder can write reads back as the same type and payload. */
    @Test
    fun everyTypeAndEqosReadsBackTheSame() {
        for (type in MessageType.entries) {
            for (eqos in 0..7) {
                val tag = if (type == MessageType.ENCRYPTED || type == MessageType.ENCRYPTED_SIGNED) 8 else 0
                val payload = ByteArray(12 + tag) { (it * 3).toByte() }
                val msg = MessagePacket(
                    type = type,
                    source = Id.fromInt(7),
                    destination = Id.fromInt(8),
                    payload = payload,
                    sequenceNumber = 4,
                    eqos = eqos.toShort()
                )

                val parsed = MessagePacket.parse(msg.asByteArray())

                assertEquals(type, parsed.type, "type $type eqos $eqos")
                assertEquals(eqos.toShort(), parsed.eqos, "type $type eqos $eqos")
                assertContentEquals(payload, parsed.payload, "type $type eqos $eqos")
            }
        }
    }

    /**
     * A Dash command recorded on Android (flags 11 01: eqos 1, type ENCRYPTED) reads the same with
     * the new rule: both flag bytes give ENCRYPTED.
     */
    @Test
    fun theRecordedDashCommandStillReadsAsEncrypted() {
        val wire = "545711010700034008202ea808202ea9ab35d831609bb8fe3a3bde5b1837249a16dbf8e4d305e975dc817c3707cc415faf8a"
        val parsed = MessagePacket.parse(parityHex(wire))

        assertEquals(MessageType.ENCRYPTED, parsed.type)
        assertEquals(wire, parsed.asByteArray().toParityHex())
    }
}
