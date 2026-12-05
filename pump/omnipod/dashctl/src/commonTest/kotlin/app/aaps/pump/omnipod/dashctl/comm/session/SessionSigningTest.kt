package app.aaps.pump.omnipod.dashctl.comm.session

import app.aaps.pump.omnipod.dashctl.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendErrorSending
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendSuccess
import app.aaps.pump.omnipod.dashctl.comm.message.MessageType
import app.aaps.pump.omnipod.dashctl.comm.session.SessionTestKit.podRawReply
import app.aaps.pump.omnipod.dashctl.parity.toParityHex
import app.aaps.pump.omnipod.dashctl.pod.command.DeactivateCommand
import app.aaps.pump.omnipod.dashctl.pod.command.GetStatusCommand
import app.aaps.pump.omnipod.dashctl.pod.command.StopDeliveryCommand
import app.aaps.pump.omnipod.dashctl.pod.definition.BeepType
import app.aaps.pump.omnipod.dashctl.pod.response.ResponseType
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The O5 command signing of [Session] (port of the milos/o5 `SessionSigningTest`, with a recording
 * signer instead of a real certificate store; `:pump:omnipod:o5ctl` has the test with the real P-256
 * signer), and [Session.sendAidSetupCommand].
 */
class SessionSigningTest {

    private val channel = ScriptedSessionChannel()

    private fun deactivate() = DeactivateCommand.Builder().setUniqueId(1).setSequenceNumber(1).setNonce(0).build()

    @Test
    fun deactivateIsSentSignedWhenASignerIsPresent() {
        val signer = RecordingSigner()
        SessionTestKit.session(channel, signer).sendCommand(deactivate())

        val sent = channel.sent.single()
        assertEquals(MessageType.ENCRYPTED_SIGNED, sent.type)
        assertContentEquals(ByteArray(64) { (0x40 + it).toByte() }, sent.signatureData)
        // The signed bytes: the 16-byte header (size without the tag), then ciphertext and tag.
        val aad = sent.asByteArray(forEncryption = false).copyOfRange(0, 16)
        assertContentEquals(aad + sent.payload, signer.signed.single())
        // On the wire the signature follows the tag and the size field does not count it.
        val wire = sent.asByteArray()
        assertEquals(16 + sent.payload.size + 64, wire.size)
        val size = ((wire[6].toInt() shl 3) or ((wire[7].toInt() and 0xff) ushr 5))
        assertEquals(sent.payload.size - 8, size)
    }

    @Test
    fun stopDeliveryIsSentSignedWhenASignerIsPresent() {
        val command = StopDeliveryCommand.Builder()
            .setUniqueId(1).setSequenceNumber(2).setNonce(0)
            .setDeliveryType(StopDeliveryCommand.DeliveryType.ALL)
            .setBeepType(BeepType.SILENT)
            .build()

        SessionTestKit.session(channel, RecordingSigner()).sendCommand(command)

        assertEquals(MessageType.ENCRYPTED_SIGNED, channel.sent.single().type)
    }

    @Test
    fun aCommandOutsideTheSignedListIsSentPlainEncryptedEvenWithASigner() {
        val signer = RecordingSigner()
        val command = GetStatusCommand.Builder()
            .setUniqueId(1).setSequenceNumber(1)
            .setStatusResponseType(ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE)
            .build()

        SessionTestKit.session(channel, signer).sendCommand(command)

        val sent = channel.sent.single()
        assertEquals(MessageType.ENCRYPTED, sent.type)
        assertNull(sent.signatureData)
        assertTrue(signer.signed.isEmpty())
    }

    /** Dash has no signer: the same deactivate is plain ENCRYPTED, the bytes as before. */
    @Test
    fun deactivateIsNeverSignedWithoutASigner() {
        SessionTestKit.session(channel).sendCommand(deactivate())

        val sent = channel.sent.single()
        assertEquals(MessageType.ENCRYPTED, sent.type)
        assertNull(sent.signatureData)
        assertEquals(16 + sent.payload.size, sent.asByteArray().size)
    }

    // ---------------------------------------------------------------- AID setup

    @Test
    fun aidSetupSendsThePayloadPlainEncryptedAndReturnsTheAnswerWithoutItsPrefix() {
        val signer = RecordingSigner()
        val session = SessionTestKit.session(channel, signer)
        channel.replies.addLast(podRawReply("AIDR=".encodeToByteArray() + byteArrayOf(0x01, 0x02, 0x03)))

        val answer = session.sendAidSetupCommand("AIDS=1,2".encodeToByteArray(), "AIDR=")

        assertContentEquals(byteArrayOf(0x01, 0x02, 0x03), answer)
        assertEquals(2, channel.sent.size)
        val command = channel.sent[0]
        assertEquals(MessageType.ENCRYPTED, command.type)
        assertNull(command.signatureData)
        assertTrue(signer.signed.isEmpty())
        // The pass-through cipher keeps the plaintext and adds a zero tag.
        assertEquals("AIDS=1,2".encodeToByteArray().toParityHex() + "00".repeat(8), command.payload.toParityHex())
        assertEquals(2.toByte(), command.sequenceNumber) // keys started at 1, one step for the command
        val ack = channel.sent[1]
        assertTrue(ack.ack)
        assertEquals(3.toByte(), ack.ackNumber)
        assertEquals(3.toByte(), ack.sequenceNumber)
    }

    @Test
    fun aidSetupThrowsWhenTheAnswerHasAnotherPrefix() {
        val session = SessionTestKit.session(channel, RecordingSigner())
        channel.replies.addLast(podRawReply("NOPE".encodeToByteArray()))

        val e = assertFailsWith<MessageIOException> { session.sendAidSetupCommand(byteArrayOf(0x41), "AIDR=") }
        assertTrue(e.message!!.contains("missing expected prefix 'AIDR='"), e.message)
    }

    @Test
    fun aidSetupThrowsWhenTheCommandCannotBeSentInFiveTries() {
        val session = SessionTestKit.session(channel, RecordingSigner())
        repeat(5) { channel.sendResults.addLast(MessageSendErrorSending("no link")) }

        assertFailsWith<MessageIOException> { session.sendAidSetupCommand(byteArrayOf(0x41), "AIDR=") }
        assertEquals(5, channel.sent.size)
    }

    @Test
    fun aidSetupThrowsWhenNoAnswerComes() {
        val session = SessionTestKit.session(channel, RecordingSigner())

        assertFailsWith<MessageIOException> { session.sendAidSetupCommand(byteArrayOf(0x41), "AIDR=") }
        assertEquals(5, channel.receiveCalls)
    }

    @Test
    fun aidSetupThrowsWhenTheAckCannotBeSent() {
        val session = SessionTestKit.session(channel, RecordingSigner())
        channel.replies.addLast(podRawReply("AIDR=".encodeToByteArray()))
        channel.sendResults.addLast(MessageSendSuccess) // the command
        channel.sendResults.addLast(MessageSendErrorSending("ACK lost"))

        assertFailsWith<MessageIOException> { session.sendAidSetupCommand(byteArrayOf(0x41), "AIDR=") }
    }
}
