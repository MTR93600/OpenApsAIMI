package app.aaps.pump.omnipod.dashctl.comm.session

import app.aaps.pump.omnipod.dashctl.comm.Id
import app.aaps.pump.omnipod.dashctl.comm.Ids
import app.aaps.pump.omnipod.dashctl.comm.endecrypt.EnDecrypt
import app.aaps.pump.omnipod.dashctl.comm.io.SilentPodLogger
import app.aaps.pump.omnipod.dashctl.comm.message.MessageChannel
import app.aaps.pump.omnipod.dashctl.comm.message.MessagePacket
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendResult
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendSuccess
import app.aaps.pump.omnipod.dashctl.comm.message.MessageType
import app.aaps.pump.omnipod.dashctl.comm.message.StringLengthPrefixEncoding
import app.aaps.pump.omnipod.dashctl.comm.pair.CommandSigner
import app.aaps.pump.omnipod.dashctl.crypto.AesCcmCipher
import app.aaps.pump.omnipod.dashctl.crypto.DashNonce
import app.aaps.pump.omnipod.dashctl.pod.util.MessageUtil

/**
 * A pod behind a [MessageChannel], scripted for the [Session] tests. It replaces the Mockito
 * `MessageIO` and `EnDecrypt` of the upstream (milos/o5) session tests.
 *
 * Every message the session sends is kept in [sent]. [sendResults] gives the result of each send in
 * order (then [MessageSendSuccess]). [replies] are given to `receiveMessage` in order (then null).
 */
class ScriptedSessionChannel : MessageChannel {

    val sent = mutableListOf<MessagePacket>()
    val sendResults = ArrayDeque<MessageSendResult>()
    val replies = ArrayDeque<MessagePacket?>()
    var receiveCalls = 0
        private set

    override fun sendMessage(msg: MessagePacket): MessageSendResult {
        sent += msg
        return sendResults.removeFirstOrNull() ?: MessageSendSuccess
    }

    override fun receiveMessage(readRTS: Boolean): MessagePacket? {
        receiveCalls++
        return replies.removeFirstOrNull()
    }
}

/**
 * An [AesCcmCipher] that does not encrypt: "encrypt" adds a tag of 8 zero bytes, "decrypt" removes
 * the last 8 bytes. The session code around the cipher runs as with a real one; the tests can read
 * and write the plaintext.
 */
object PassThroughAesCcm : AesCcmCipher {

    override fun encrypt(key: ByteArray, nonce: ByteArray, associatedData: ByteArray, plaintext: ByteArray, macSizeBytes: Int): ByteArray =
        plaintext + ByteArray(macSizeBytes)

    override fun decrypt(key: ByteArray, nonce: ByteArray, associatedData: ByteArray, ciphertextWithMac: ByteArray, macSizeBytes: Int): ByteArray =
        ciphertextWithMac.copyOfRange(0, ciphertextWithMac.size - macSizeBytes)
}

/** A [CommandSigner] that gives fixed bytes and keeps what it signed. */
class RecordingSigner(private val signature: ByteArray = ByteArray(64) { (0x40 + it).toByte() }) : CommandSigner {

    val signed = mutableListOf<ByteArray>()

    override fun signRaw(data: ByteArray): ByteArray {
        signed += data
        return signature.copyOf()
    }
}

object SessionTestKit {

    val ids: Ids = Ids.forController(Id.fromInt(1), Id.fromInt(2))

    fun session(channel: MessageChannel, commandSigner: CommandSigner? = null): Session {
        val keys = SessionKeys(ck = ByteArray(16), nonce = DashNonce(ByteArray(8), 0), msgSequenceNumber = 1)
        val enDecrypt = EnDecrypt(SilentPodLogger, keys.nonce, keys.ck, PassThroughAesCcm)
        return Session(SilentPodLogger, channel, ids, keys, enDecrypt, commandSigner)
    }

    /** A pod answer as the pod sends it: `0.0=` + [envelope], with a zero tag, as encrypted type. */
    fun podAnswer(envelope: ByteArray, sequenceNumber: Byte = 2): MessagePacket = MessagePacket(
        type = MessageType.ENCRYPTED,
        source = ids.podId,
        destination = ids.myId,
        payload = StringLengthPrefixEncoding.formatKeys(arrayOf("0.0="), arrayOf(envelope)) + ByteArray(8),
        sequenceNumber = sequenceNumber
    )

    /** A raw pod reply (AID setup): [plaintext] with a zero tag. */
    fun podRawReply(plaintext: ByteArray, sequenceNumber: Byte = 2): MessagePacket = MessagePacket(
        type = MessageType.ENCRYPTED,
        source = ids.podId,
        destination = ids.myId,
        payload = plaintext + ByteArray(8),
        sequenceNumber = sequenceNumber
    )

    /**
     * A pod message envelope: unique id, the sequence and length short (as `HeaderEnabledCommand`
     * writes it), [body], and the CRC of [MessageUtil.createCrc] (valid for O5).
     */
    fun envelope(uniqueId: Int, sequence: Int, body: ByteArray): ByteArray {
        val packed = ((sequence and 0x0f) shl 10) or body.size
        val withoutCrc = byteArrayOf(
            (uniqueId ushr 24).toByte(), (uniqueId ushr 16).toByte(), (uniqueId ushr 8).toByte(), uniqueId.toByte(),
            (packed ushr 8).toByte(), packed.toByte()
        ) + body
        val crc = MessageUtil.createCrc(withoutCrc).toInt()
        return withoutCrc + byteArrayOf((crc ushr 8).toByte(), crc.toByte())
    }

    fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
