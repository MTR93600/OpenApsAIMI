package app.aaps.pump.omnipod.dashctl.comm.session

import app.aaps.pump.omnipod.dashctl.comm.exceptions.CouldNotParseResponseException
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendErrorSending
import app.aaps.pump.omnipod.dashctl.comm.pair.CommandSigner
import app.aaps.pump.omnipod.dashctl.comm.session.SessionTestKit.envelope
import app.aaps.pump.omnipod.dashctl.comm.session.SessionTestKit.hex
import app.aaps.pump.omnipod.dashctl.comm.session.SessionTestKit.podAnswer
import app.aaps.pump.omnipod.dashctl.pod.command.GetStatusCommand
import app.aaps.pump.omnipod.dashctl.pod.definition.AlarmType
import app.aaps.pump.omnipod.dashctl.pod.definition.DeliveryStatus
import app.aaps.pump.omnipod.dashctl.pod.definition.PodStatus
import app.aaps.pump.omnipod.dashctl.pod.response.AlarmStatusResponse
import app.aaps.pump.omnipod.dashctl.pod.response.DefaultStatusResponse
import app.aaps.pump.omnipod.dashctl.pod.response.NakResponse
import app.aaps.pump.omnipod.dashctl.pod.response.ResponseType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [Session.readAndAckResponse] with an alarm, a NAK or a broken answer, on Dash (no signer) and on
 * Omnipod 5 (with a signer).
 *
 * The first four tests are the port of the milos/o5 `SessionAlarmResponseTest`, with the same two
 * envelopes. Difference from upstream, from `dashctl`: before reading, the session must have sent a
 * command with the unique id of the answer and its sequence minus one (dashctl checks that on Dash
 * too). The other tests cover the O5 checks before the ACK and the Dash NAK (open question Q5).
 */
class SessionAlarmResponseTest {

    private val channel = ScriptedSessionChannel()

    /** The reported Dash fault answer, with a test pod id: unique id 2, sequence 5. */
    private val dashAlarm = "0000000214180216020d0000000e003e10000403ff0004000008000000000000"

    /** A real O5 fault answer: unique id 002a1c6e, sequence 12, valid CRC. */
    private val o5Alarm = "002a1c6e301802160209020000010c92000000030d0cc8000000000070410258"

    private fun sessionAfterCommand(uniqueId: Int, commandSequence: Short, signer: CommandSigner? = null): Session {
        val session = SessionTestKit.session(channel, signer)
        val command = GetStatusCommand.Builder()
            .setUniqueId(uniqueId)
            .setSequenceNumber(commandSequence)
            .setStatusResponseType(ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE)
            .build()
        session.sendCommand(command)
        return session
    }

    /** The ACK is the message sent after the command: ack set, ack number = answer sequence + 1. */
    private fun assertAckSent() {
        assertEquals(2, channel.sent.size)
        val ack = channel.sent[1]
        assertTrue(ack.ack)
        assertEquals(3, ack.ackNumber.toInt())
    }

    @Test
    fun aDashAlarmIsAReceivedAnswerSoTheStatusCanReachTheNotification() {
        val session = sessionAfterCommand(uniqueId = 2, commandSequence = 4)
        channel.replies.addLast(podAnswer(hex(dashAlarm)))

        val result = session.readAndAckResponse()

        val response = assertIs<AlarmStatusResponse>(assertIs<CommandReceiveSuccess>(result).result)
        assertEquals(AlarmType.ALARM_SAWCOP_RESET, response.alarmType)
        assertEquals(PodStatus.ALARM, response.podStatus)
        assertEquals(DeliveryStatus.SUSPENDED, response.deliveryStatus)
        assertAckSent()
    }

    @Test
    fun anOmnipod5AlarmFailsTheCommandAndCarriesTheFaultAnswer() {
        val session = sessionAfterCommand(uniqueId = 0x002a1c6e, commandSequence = 11, signer = RecordingSigner())
        channel.replies.addLast(podAnswer(hex(o5Alarm)))

        val result = session.readAndAckResponse()

        assertIs<AlarmStatusResponse>(assertIs<CommandReceiveError>(result).result)
        assertAckSent()
    }

    @Test
    fun aDashAlarmIsKeptWhenItsAckCannotBeSent() {
        val session = sessionAfterCommand(uniqueId = 2, commandSequence = 4)
        channel.replies.addLast(podAnswer(hex(dashAlarm)))
        channel.sendResults.addLast(MessageSendErrorSending("Test ACK failure"))

        val result = session.readAndAckResponse()

        val response = assertIs<AlarmStatusResponse>(assertIs<CommandAckError>(result).result)
        assertEquals(AlarmType.ALARM_SAWCOP_RESET, response.alarmType)
        assertAckSent()
    }

    @Test
    fun aMissingAnswerStillFailsWithoutAFaultAnswer() {
        val session = sessionAfterCommand(uniqueId = 2, commandSequence = 4)

        val result = assertIs<CommandReceiveError>(session.readAndAckResponse())

        assertNull(result.result)
        assertEquals(5, channel.receiveCalls) // MAX_TRIES + 1, as before
    }

    // ---------------------------------------------------------------- NAK

    private val nakBody = byteArrayOf(0x06, 0x03, 0x07, 0x00, 0x08)

    @Test
    fun anOmnipod5NakFailsTheCommandAndCarriesTheNak() {
        val session = sessionAfterCommand(uniqueId = 0x11223344, commandSequence = 6, signer = RecordingSigner())
        channel.replies.addLast(podAnswer(envelope(0x11223344, 7, nakBody)))

        val result = assertIs<CommandReceiveError>(session.readAndAckResponse())

        assertIs<NakResponse>(result.result)
        assertAckSent()
    }

    /** Q5 is open: a Dash NAK stays a received answer, as before (upstream makes it an error). */
    @Test
    fun aDashNakIsStillAReceivedAnswer() {
        val session = sessionAfterCommand(uniqueId = 0x11223344, commandSequence = 6)
        channel.replies.addLast(podAnswer(envelope(0x11223344, 7, nakBody)))

        val result = assertIs<CommandReceiveSuccess>(session.readAndAckResponse())

        assertIs<NakResponse>(result.result)
        assertAckSent()
    }

    // ---------------------------------------------------------------- O5 checks before the ACK

    private val statusBody = hex("1d2803f04000001d83ff")

    @Test
    fun anOmnipod5AnswerWithAWrongCrcThrowsAndIsNotAcked() {
        val session = sessionAfterCommand(uniqueId = 0x11223344, commandSequence = 6, signer = RecordingSigner())
        val broken = envelope(0x11223344, 7, statusBody).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x01).toByte() }
        channel.replies.addLast(podAnswer(broken))

        assertFailsWith<CouldNotParseResponseException> { session.readAndAckResponse() }

        assertEquals(1, channel.sent.size) // only the command, no ACK
    }

    @Test
    fun anOmnipod5AnswerWithAWrongSequenceThrowsAndIsNotAcked() {
        val session = sessionAfterCommand(uniqueId = 0x11223344, commandSequence = 6, signer = RecordingSigner())
        channel.replies.addLast(podAnswer(envelope(0x11223344, 6, statusBody)))

        assertFailsWith<CouldNotParseResponseException> { session.readAndAckResponse() }

        assertEquals(1, channel.sent.size)
    }

    @Test
    fun anOmnipod5StatusWithAValidCrcAndSequenceIsAReceivedAnswer() {
        val session = sessionAfterCommand(uniqueId = 0x11223344, commandSequence = 15, signer = RecordingSigner())
        channel.replies.addLast(podAnswer(envelope(0x11223344, 0, statusBody)))

        val result = assertIs<CommandReceiveSuccess>(session.readAndAckResponse())

        assertIs<DefaultStatusResponse>(result.result)
        assertAckSent()
    }

    /** Dash: the CRC is not checked (a Dash pod answer never matches it), as before. */
    @Test
    fun aDashAnswerWithAnyCrcIsAReceivedAnswer() {
        val session = sessionAfterCommand(uniqueId = 0x11223344, commandSequence = 6)
        val otherCrc = envelope(0x11223344, 7, statusBody).also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x01).toByte() }
        channel.replies.addLast(podAnswer(otherCrc))

        val result = assertIs<CommandReceiveSuccess>(session.readAndAckResponse())

        assertIs<DefaultStatusResponse>(result.result)
        assertAckSent()
    }
}
