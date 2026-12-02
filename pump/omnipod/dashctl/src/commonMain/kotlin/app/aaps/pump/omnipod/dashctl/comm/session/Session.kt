package app.aaps.pump.omnipod.dashctl.comm.session

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.omnipod.dashctl.comm.Ids
import app.aaps.pump.omnipod.dashctl.comm.endecrypt.EnDecrypt
import app.aaps.pump.omnipod.dashctl.comm.exceptions.CouldNotParseResponseException
import app.aaps.pump.omnipod.dashctl.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.dashctl.comm.exceptions.PodAnswerMismatchException
import app.aaps.pump.omnipod.dashctl.comm.message.MessageChannel
import app.aaps.pump.omnipod.dashctl.comm.message.MessagePacket
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendErrorConfirming
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendErrorSending
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendResult
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendSuccess
import app.aaps.pump.omnipod.dashctl.comm.message.MessageType
import app.aaps.pump.omnipod.dashctl.comm.message.StringLengthPrefixEncoding
import app.aaps.pump.omnipod.dashctl.comm.message.StringLengthPrefixEncoding.Companion.parseKeys
import app.aaps.pump.omnipod.dashctl.comm.pair.CommandSigner
import app.aaps.pump.omnipod.dashctl.comm.toCommLogHex
import app.aaps.pump.omnipod.dashctl.pod.command.base.Command
import app.aaps.pump.omnipod.dashctl.pod.command.base.CommandType
import app.aaps.pump.omnipod.dashctl.pod.response.AlarmStatusResponse
import app.aaps.pump.omnipod.dashctl.pod.response.NakResponse
import app.aaps.pump.omnipod.dashctl.pod.response.Response
import app.aaps.pump.omnipod.dashctl.pod.util.MessageUtil

/*
 * Port of the Android `app.aaps.pump.omnipod.common.bledriver.comm.session.Session`, on the
 * ported MessageIO, MessagePacket and EnDecrypt, with the dashctl pod commands and responses.
 * The only change: `toHex()` is replaced by `toCommLogHex()` (same text, log only).
 *
 * Android behaviour kept as is:
 * - sendCommand tries MAX_TRIES + 1 = 5 times (`0..MAX_TRIES`), and only on MessageSendErrorSending.
 *   The same encrypted message is sent again each time, so the nonce does not move on a retry;
 * - readAndAckResponse also reads up to 5 times. A pod answer that cannot be decrypted or parsed
 *   throws to the caller (DashCryptoException, CouldNotParseResponseException,
 *   UnsupportedOperationException, MessageIOException), and then no ACK is sent;
 * - parseResponse does not check the length or the CRC of the pod answer (the Android TODOs are kept;
 *   OmnipodKit does not check the CRC of a Dash answer either, the pod CRC is not understood).
 *
 * Deliberate difference from Android (insulin counted wrong otherwise): readAndAckResponse checks the
 * 4-bit message sequence number and the unique id of the answer against the command just sent (see
 * [Session.readAndAckResponse]).
 *
 * Omnipod 5, ported from milos/o5 `pump/omnipod/common/.../comm/session/Session.kt`. Everything below
 * is on only when the session has a [CommandSigner], which only an O5 connection passes (as upstream):
 * - the six insulin and stop commands are sent as [MessageType.ENCRYPTED_SIGNED] (see `sign`);
 * - before the ACK, the answer CRC and the answer sequence number are checked (`validateCrc`,
 *   `validateSequenceNumber`); a wrong one throws [CouldNotParseResponseException] and no ACK is sent;
 * - a NAK or an alarm answer ends as [CommandReceiveError] that carries the answer.
 * [Session.sendAidSetupCommand] is new and O5 only. `msgIO` is a [MessageChannel] (the `MessageIO`
 * interface) instead of `MessageIO`, so common tests can give a scripted pod; `MessageIO` callers
 * pass it as before.
 *
 * Difference from upstream, kept from Dash: upstream also returns a Dash NAK as
 * [CommandReceiveError]. Here a Dash NAK is still a [CommandReceiveSuccess], as before: that Dash
 * change is open question Q5 of the O5 port plan.
 */

sealed class CommandSendResult
object CommandSendSuccess : CommandSendResult()
data class CommandSendErrorSending(val msg: String) : CommandSendResult()

// This error marks the undefined state
data class CommandSendErrorConfirming(val msg: String) : CommandSendResult()

sealed class CommandReceiveResult
data class CommandReceiveSuccess(val result: Response) : CommandReceiveResult()
/**
 * The command failed. [result] is not null when the pod still sent a well formed answer that says so:
 * a NAK, or an Omnipod 5 alarm answer that reports a fault (milos/o5). The caller still treats the
 * command as failed, but must first record the pod state that the answer carries, because a fault
 * comes as a failed command.
 */
data class CommandReceiveError(val msg: String, val result: Response? = null) : CommandReceiveResult()
data class CommandAckError(val result: Response, val msg: String) : CommandReceiveResult()

/**
 * An open, encrypted session with the pod: sends one pod command wrapped in `S0.0=...,G0.0`, and
 * reads the pod answer `0.0=...` and ACKs it.
 *
 * [sessionKeys] holds the outer message counter (`msgSequenceNumber`, a full byte). It goes up
 * by one for each command and by one for each ACK, as on Android.
 */
class Session(
    private val aapsLogger: AAPSLogger,
    private val msgIO: MessageChannel,
    private val ids: Ids,
    val sessionKeys: SessionKeys,
    val enDecrypt: EnDecrypt,
    /** Not null only for an Omnipod 5 connection. Dash never signs. See the file header. */
    private val commandSigner: CommandSigner? = null
) {

    /** The unique id and the 4-bit sequence of the last command given to [sendCommand]. Null before the first one. */
    private var lastCommandHeader: ByteArray? = null

    /**
     * The 4-bit header sequence number of the last command sent (milos/o5). The O5 answer must carry
     * this plus one, see [validateSequenceNumber]. Not the outer [SessionKeys.msgSequenceNumber].
     */
    private var lastSentCommandSequenceNumber: Short? = null

    fun sendCommand(cmd: Command): CommandSendResult {
        lastCommandHeader = cmd.encoded.copyOfRange(0, COMMAND_HEADER_SIZE)
        sessionKeys.msgSequenceNumber++
        lastSentCommandSequenceNumber = cmd.sequenceNumber
        aapsLogger.debug(LTag.PUMPBTCOMM, "Sending command: ${cmd.encoded.toCommLogHex()} in packet $cmd")

        val msg = getCmdMessage(cmd)
        for (i in 0..MAX_TRIES) {
            aapsLogger.debug(LTag.PUMPBTCOMM, "Sending command(wrapped): ${msg.payload.toCommLogHex()}")

            when (val sendResult = msgIO.sendMessage(msg)) {
                is MessageSendSuccess         ->
                    return CommandSendSuccess

                is MessageSendErrorConfirming -> {
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Error confirming command: $sendResult")
                    return CommandSendErrorConfirming(sendResult.msg)
                }

                is MessageSendErrorSending    ->
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Error sending command: $sendResult")
            }
        }

        val errMsg = "Maximum number of tries reached. Could not send command"
        return CommandSendErrorSending(errMsg)
    }

    /**
     * Reads the pod answer to the last command and ACKs it, as Android.
     *
     * Deliberate difference from Android: after the ACK, the answer must carry the 4-bit message
     * sequence number of the last command plus one, and the unique id of that command (not checked
     * for a command to the unique id ffffffff, the GetVersion and SetUniqueId of the activation).
     * Otherwise [PodAnswerMismatchException] is thrown, so the caller treats it as no answer. Why: a
     * late answer to an earlier command, read as the answer to this one, would decide this command
     * (a bolus counted as given, or as not given) from the wrong status, and insulin would be counted
     * wrong. Android leaves this as a TODO. OmnipodKit (Trio) `BleMessageTransport.readAndAckResponse`
     * checks the sequence the same way, after its ACK, and throws `MessageError.invalidSequence`.
     */
    @Suppress("ReturnCount")
    fun readAndAckResponse(): CommandReceiveResult {
        var responseMsgPacket: MessagePacket? = null
        for (i in 0..MAX_TRIES) {
            val responseMsg = msgIO.receiveMessage()
            if (responseMsg != null) {
                responseMsgPacket = responseMsg
                break
            }
            aapsLogger.debug(LTag.PUMPBTCOMM, "Error receiving response: $responseMsg")
        }

        responseMsgPacket
            ?: return CommandReceiveError("Could not read response")

        val decrypted = enDecrypt.decrypt(responseMsgPacket)
        aapsLogger.debug(LTag.PUMPBTCOMM, "Received response: $decrypted")

        val data = responseData(decrypted)
        val response = ResponseUtil.parseResponse(data.copyOfRange(COMMAND_HEADER_SIZE, data.size - 2))

        sessionKeys.msgSequenceNumber++
        val ack = getAck(responseMsgPacket)
        aapsLogger.debug(LTag.PUMPBTCOMM, "Sending ACK: ${ack.payload.toCommLogHex()} in packet $ack")
        val sendResult = msgIO.sendMessage(ack)
        checkAnswerBelongsToLastCommand(data)
        if (sendResult !is MessageSendSuccess) {
            return CommandAckError(response, "Could not ACK the response: $sendResult")
        }
        // milos/o5: on O5 a NAK or a fault fails the command, with the answer kept. Dash needs the
        // answer as a normal result to update its state and show its alarm (Dash NAK: see the file header).
        if (commandSigner != null && (response is NakResponse || response is AlarmStatusResponse)) {
            return CommandReceiveError("Pod rejected command or reported a fault: $response", response)
        }
        return CommandReceiveSuccess(response)
    }

    /**
     * The pod message inside `0.0=`: unique id, sequence and length, response, CRC.
     *
     * Dash: the CRC is not checked. Android leaves it as a TODO, and OmnipodKit says the Dash pod CRC
     * does not match the known CRC16, so the Dash PDM ignores it too. An answer too short to hold the
     * header and a response fails in the parse that follows, as on Android.
     *
     * Omnipod 5 (with a [commandSigner], milos/o5 `parseResponse`): the CRC and the sequence number
     * are checked here, before the ACK. An answer shorter than 8 bytes is only logged, as upstream,
     * and then fails in the parse.
     */
    @Throws(CouldNotParseResponseException::class)
    private fun responseData(decrypted: MessagePacket): ByteArray {
        val data = parseKeys(arrayOf(RESPONSE_PREFIX), decrypted.payload)[0]
        aapsLogger.info(LTag.PUMPBTCOMM, "Received decrypted response: ${data.toCommLogHex()} in packet: $decrypted")

        if (commandSigner != null) {
            if (data.size < RESPONSE_ENVELOPE_MIN_SIZE) {
                aapsLogger.warn(LTag.PUMPBTCOMM, "Response envelope shorter than expected (${data.size} bytes): ${data.toCommLogHex()}")
            } else {
                validateCrc(data)
                lastSentCommandSequenceNumber?.let { validateSequenceNumber(data.copyOfRange(UNIQUE_ID_SIZE, COMMAND_HEADER_SIZE), it) }
            }
        }
        return data
    }

    /**
     * Omnipod 5 only: checks the CRC at the end of the answer. An O5 pod computes it over everything
     * before it, with the same [MessageUtil.createCrc] this driver uses for its own messages. A
     * mismatch throws, so a slightly broken status (wrong insulin counters or reservoir) that still
     * parses never reaches the pod state.
     *
     * Never on Dash: a Dash pod answer does not match this CRC (see the captured vectors in the
     * test). Ported from milos/o5 `Session.validateCrc`, same check and same message text.
     */
    @Throws(CouldNotParseResponseException::class)
    internal fun validateCrc(data: ByteArray) {
        val actual = ((data[data.size - 2].toInt() and 0xff) shl 8) or (data[data.size - 1].toInt() and 0xff)
        val expected = MessageUtil.createCrc(data.copyOfRange(0, data.size - 2)).toInt() and 0xffff
        if (actual != expected) {
            throw CouldNotParseResponseException("Response CRC mismatch: expected ${hex04(expected)}, got ${hex04(actual)}")
        }
    }

    /**
     * Omnipod 5 only: the answer must carry the sequence number of the command PLUS ONE, on 4 bits.
     * [lengthAndSequenceNumber] is the big endian short after the unique id: bits 13 to 10 are the
     * sequence (bit 15 the multi-command flag, bits 9 to 0 the length), as `HeaderEnabledCommand`
     * writes it. Ported from milos/o5 `Session.validateSequenceNumber`, same check and same text.
     */
    @Throws(CouldNotParseResponseException::class)
    internal fun validateSequenceNumber(lengthAndSequenceNumber: ByteArray, sentSequenceNumber: Short) {
        val packed = ((lengthAndSequenceNumber[0].toInt() shl 8) or (lengthAndSequenceNumber[1].toInt() and 0xff)).toShort().toInt()
        val actual = (packed shr 10) and 0x0f
        val expected = (sentSequenceNumber.toInt() + 1) and 0x0f
        if (actual != expected) {
            throw CouldNotParseResponseException(
                "Response sequence number mismatch: expected $expected (sent ${sentSequenceNumber.toInt() and 0x0f} + 1), got $actual"
            )
        }
    }

    /** See [readAndAckResponse]. */
    @Throws(PodAnswerMismatchException::class)
    private fun checkAnswerBelongsToLastCommand(data: ByteArray) {
        val command = lastCommandHeader
            ?: throw PodAnswerMismatchException("Pod answer with no command sent: ${data.toCommLogHex()}")
        val expectedSequence = (sequenceOf(command) + 1) and 0x0f
        val sequence = sequenceOf(data)
        if (sequence != expectedSequence) {
            aapsLogger.error(LTag.PUMPBTCOMM, "Pod answer with message sequence $sequence, expected $expectedSequence: not used")
            throw PodAnswerMismatchException("Pod answer with message sequence $sequence, expected $expectedSequence")
        }
        val commandId = command.copyOfRange(0, UNIQUE_ID_SIZE)
        val answerId = data.copyOfRange(0, UNIQUE_ID_SIZE)
        val toAnyPod = commandId.all { it == 0xff.toByte() }
        if (!toAnyPod && !answerId.contentEquals(commandId)) {
            aapsLogger.error(LTag.PUMPBTCOMM, "Pod answer for unique id ${answerId.toCommLogHex()}, expected ${commandId.toCommLogHex()}: not used")
            throw PodAnswerMismatchException("Pod answer for unique id ${answerId.toCommLogHex()}, expected ${commandId.toCommLogHex()}")
        }
    }

    /** The 4-bit message sequence of a pod message header (byte 4, bits 2 to 5), as `HeaderEnabledCommand.encodeHeader`. */
    private fun sequenceOf(header: ByteArray): Int = (header[UNIQUE_ID_SIZE].toInt() and 0xff shr 2) and 0x0f

    private fun getAck(response: MessagePacket): MessagePacket {
        val msg = MessagePacket(
            type = MessageType.ENCRYPTED,
            sequenceNumber = sessionKeys.msgSequenceNumber,
            source = ids.myId,
            destination = ids.podId,
            payload = ByteArray(0),
            eqos = 0,
            ack = true,
            ackNumber = response.sequenceNumber.inc()
        )
        return enDecrypt.encrypt((msg))
    }

    private fun getCmdMessage(cmd: Command): MessagePacket {
        val wrapped = StringLengthPrefixEncoding.formatKeys(
            arrayOf(COMMAND_PREFIX, COMMAND_SUFFIX),
            arrayOf(cmd.encoded, ByteArray(0))
        )

        aapsLogger.debug(LTag.PUMPBTCOMM, "Sending command: ${wrapped.toCommLogHex()}")

        val needsSigning = commandSigner != null && cmd.commandType in SIGNED_COMMAND_TYPES
        val msg = MessagePacket(
            type = if (needsSigning) MessageType.ENCRYPTED_SIGNED else MessageType.ENCRYPTED,
            sequenceNumber = sessionKeys.msgSequenceNumber,
            source = ids.myId,
            destination = ids.podId,
            payload = wrapped,
            eqos = 1
        )

        val encrypted = enDecrypt.encrypt(msg)
        return if (needsSigning) sign(encrypted) else encrypted
    }

    /**
     * Omnipod 5: adds the raw P-256 signature (r || s, 64 bytes) to an encrypted command. The real O5
     * pod refuses the insulin, deactivate and stop commands without it (OmnipodKit
     * `BleMessageTransport.getCmdMessage`). The signed bytes are the 16-byte header (its size field
     * without the tag) followed by the ciphertext with its tag: the same header the pod rebuilds to
     * check the AES-CCM tag. Ported from milos/o5 `Session.sign`, unchanged.
     */
    private fun sign(encrypted: MessagePacket): MessagePacket {
        val aad = encrypted.asByteArray(forEncryption = false).copyOfRange(0, 16)
        val signature = requireNotNull(commandSigner) { "sign() called without a commandSigner" }
            .signRaw(aad + encrypted.payload)
        return encrypted.copy(signatureData = signature)
    }

    /**
     * Omnipod 5: sends one raw "AID setup" command and returns the decrypted answer without
     * [expectedResponsePrefix]. AID setup commands are plain ASCII `key=value` text, not the
     * `S0.0=...,G0.0` wrapper of a pod [Command], and the answer is an ASCII prefix then raw bytes.
     * Always plain [MessageType.ENCRYPTED], never signed (OmnipodKit `sendO5AidCommand`). Any failure
     * THROWS (a [MessageIOException]), so the pod activation stops instead of going on with a pod that
     * never got this data.
     *
     * Ported from milos/o5 `Session.sendAidSetupCommand`, same steps and texts. Only change: the
     * prefix is encoded with `encodeToByteArray` (UTF-8) instead of US-ASCII; the prefixes are ASCII,
     * so the bytes are the same.
     */
    @Suppress("ThrowsCount")
    fun sendAidSetupCommand(payload: ByteArray, expectedResponsePrefix: String): ByteArray {
        sessionKeys.msgSequenceNumber++
        val msg = MessagePacket(
            type = MessageType.ENCRYPTED,
            sequenceNumber = sessionKeys.msgSequenceNumber,
            source = ids.myId,
            destination = ids.podId,
            payload = payload,
            eqos = 1
        )
        val encrypted = enDecrypt.encrypt(msg)

        var sendResult: MessageSendResult = MessageSendErrorSending("AID setup command not sent")
        for (i in 0..MAX_TRIES) {
            sendResult = msgIO.sendMessage(encrypted)
            if (sendResult is MessageSendSuccess) break
        }
        if (sendResult !is MessageSendSuccess) {
            throw MessageIOException("Could not send AID setup command: $sendResult")
        }

        var responseMsgPacket: MessagePacket? = null
        for (i in 0..MAX_TRIES) {
            responseMsgPacket = msgIO.receiveMessage()
            if (responseMsgPacket != null) break
        }
        val received = responseMsgPacket ?: throw MessageIOException("Could not read AID setup response")

        val decrypted = enDecrypt.decrypt(received)
        sessionKeys.msgSequenceNumber++
        val ack = getAck(received)
        val ackResult = msgIO.sendMessage(ack)
        if (ackResult !is MessageSendSuccess) {
            throw MessageIOException("Could not ACK AID setup response: $ackResult")
        }

        val prefixBytes = expectedResponsePrefix.encodeToByteArray()
        if (decrypted.payload.size < prefixBytes.size ||
            !decrypted.payload.copyOfRange(0, prefixBytes.size).contentEquals(prefixBytes)
        ) {
            throw MessageIOException(
                "AID setup response missing expected prefix '$expectedResponsePrefix': ${decrypted.payload.toCommLogHex()}"
            )
        }
        return decrypted.payload.copyOfRange(prefixBytes.size, decrypted.payload.size)
    }

    private fun hex04(value: Int): String = value.toString(16).padStart(4, '0')

    companion object {

        private const val COMMAND_PREFIX = "S0.0="
        private const val COMMAND_SUFFIX = ",G0.0"
        private const val RESPONSE_PREFIX = "0.0="

        private const val MAX_TRIES = 4

        private const val UNIQUE_ID_SIZE = 4

        /** Unique id (4 bytes), then sequence and length (2 bytes). */
        private const val COMMAND_HEADER_SIZE = 6

        /** Unique id (4) + length and sequence (2) + CRC (2) around the answer. */
        private const val RESPONSE_ENVELOPE_MIN_SIZE = 8

        /**
         * The O5 command types the real pod refuses unless they are [MessageType.ENCRYPTED_SIGNED].
         * PROGRAM_BASAL, PROGRAM_TEMP_BASAL and PROGRAM_BOLUS always carry a PROGRAM_INSULIN block,
         * so they are in the list with it. Ported from milos/o5 `Session.SIGNED_COMMAND_TYPES`.
         */
        private val SIGNED_COMMAND_TYPES = setOf(
            CommandType.PROGRAM_BASAL,
            CommandType.PROGRAM_TEMP_BASAL,
            CommandType.PROGRAM_BOLUS,
            CommandType.PROGRAM_INSULIN,
            CommandType.DEACTIVATE,
            CommandType.STOP_DELIVERY
        )
    }
}
