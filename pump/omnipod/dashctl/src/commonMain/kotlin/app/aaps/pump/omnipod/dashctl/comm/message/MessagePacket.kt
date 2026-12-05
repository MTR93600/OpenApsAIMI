package app.aaps.pump.omnipod.dashctl.comm.message

import app.aaps.pump.omnipod.dashctl.comm.Id
import app.aaps.pump.omnipod.dashctl.comm.exceptions.CouldNotParseMessageException
import app.aaps.pump.omnipod.dashctl.comm.util.Flag
import app.aaps.pump.omnipod.dashctl.pod.util.PodByteBuffer

/***
 * MessagePacket contains header and raw payload for a message
 *
 * Port of the Android `MessagePacket`. The only change: `java.nio.ByteBuffer` is replaced by
 * [PodByteBuffer]. Android allocates exactly `16 + payload.size` bytes and fills all of them, so
 * `array()` here gives the same bytes as Android's "copy up to position".
 *
 * Changes from milos/o5 `pump/omnipod/common/.../comm/message/MessagePacket.kt`, for every pod type
 * (owner decision Q4, 2026-12-02, for the type byte):
 * - [parse] reads the message type from the SECOND flag byte, where [asByteArray] writes it.
 *   Android Dash read it from the first flag byte (the eqos and tfs bits). The type is used here
 *   only to know if the 8-byte tag follows. Every message the Android Dash driver could read had
 *   the same answer in both bytes (an encrypted pod answer has eqos 1 and type 1; otherwise its tag
 *   would have been cut off and the decryption would fail), and the recorded Dash vectors read the
 *   same. A message that differs: the phone ACK (encrypted, eqos 0) now reads as ENCRYPTED with its
 *   tag, where the old code read it as CLEAR without the tag;
 * - [MessageType.ENCRYPTED_SIGNED] has the 8-byte tag like [MessageType.ENCRYPTED];
 * - [signatureData] (O5 only) goes after the payload on the wire and is NOT counted in the size
 *   field, exactly as OmnipodKit MessagePacket.swift does.
 *
 * Known Android behaviour kept as is (see the notes in [parse]):
 * - the size byte 6 is read as a signed byte;
 * - an ENCRYPTED message shorter than `16 + size + 8` bytes fails in `copyOfRange`.
 */
data class MessagePacket(
    val type: MessageType,
    val source: Id,
    val destination: Id,
    val payload: ByteArray,
    val sequenceNumber: Byte,
    val ack: Boolean = false,
    val ackNumber: Byte = 0.toByte(),
    val eqos: Short = 0.toShort(),
    val priority: Boolean = false,
    val lastMessage: Boolean = false,
    val gateway: Boolean = false,
    val sas: Boolean = true, // TODO: understand, seems to always be true
    val tfs: Boolean = false, // TODO: understand, seems to be false
    val version: Short = 0.toShort(),
    /**
     * O5 only: the raw P-256 signature (r || s, 64 bytes) of an [MessageType.ENCRYPTED_SIGNED]
     * message, set after the payload was encrypted (see `Session`). Written after [payload], not
     * counted in the size field. Null for every Dash message.
     */
    val signatureData: ByteArray? = null
) {

    fun asByteArray(forEncryption: Boolean = false): ByteArray {
        val bb = PodByteBuffer.allocate(16 + payload.size + (signatureData?.size ?: 0))
        bb.put(MAGIC_PATTERN.encodeToByteArray())

        val f1 = Flag()
        f1.set(0, this.version.toInt() and 4 != 0)
        f1.set(1, this.version.toInt() and 2 != 0)
        f1.set(2, this.version.toInt() and 1 != 0)
        f1.set(3, this.sas)
        f1.set(4, this.tfs)
        f1.set(5, this.eqos.toInt() and 4 != 0)
        f1.set(6, this.eqos.toInt() and 2 != 0)
        f1.set(7, this.eqos.toInt() and 1 != 0)

        val f2 = Flag()
        f2.set(0, this.ack)
        f2.set(1, this.priority)
        f2.set(2, this.lastMessage)
        f2.set(3, this.gateway)
        f2.set(4, this.type.value.toInt() and 8 != 0)
        f2.set(5, this.type.value.toInt() and 4 != 0)
        f2.set(6, this.type.value.toInt() and 2 != 0)
        f2.set(7, this.type.value.toInt() and 1 != 0)

        bb.put(f1.value.toByte())
        bb.put(f2.value.toByte())
        bb.put(this.sequenceNumber)
        bb.put(this.ackNumber)
        val size = payload.size -
            if (type.hasTag() && !forEncryption) 8 else 0
        bb.put((size ushr 3).toByte())
        bb.put((size shl 5).toByte())

        bb.put(this.source.address)
        bb.put(this.destination.address)

        bb.put(this.payload)
        signatureData?.let { bb.put(it) }

        // Android copies bytes [0, position) here. The buffer is always full at this point
        // (2 + 6 + 4 + 4 + payload.size + signature size == capacity), so the whole array is the
        // same thing.
        return bb.array()
    }

    companion object {

        private const val MAGIC_PATTERN = "TW" // all messages start with this string
        private const val HEADER_SIZE = 16

        fun parse(payload: ByteArray): MessagePacket {
            payload.assertSizeAtLeast(HEADER_SIZE)

            if (payload.copyOfRange(0, 2).decodeToString() != MAGIC_PATTERN) {
                throw CouldNotParseMessageException(payload)
            }
            val f1 = Flag(payload[2].toInt() and 0xff)
            val sas = f1.get(3) != 0
            val tfs = f1.get(4) != 0
            val version = ((f1.get(0) shl 2) or (f1.get(1) shl 1) or (f1.get(2) shl 0)).toShort()
            val eqos = (f1.get(7) or (f1.get(6) shl 1) or (f1.get(5) shl 2)).toShort()

            val f2 = Flag(payload[3].toInt() and 0xff)
            val ack = f2.get(0) != 0
            val priority = f2.get(1) != 0
            val lastMessage = f2.get(2) != 0
            val gateway = f2.get(3) != 0
            // milos/o5: the type is read from f2, where asByteArray writes it (see the class KDoc).
            val type =
                MessageType.byValue((f2.get(7) or (f2.get(6) shl 1) or (f2.get(5) shl 2) or (f2.get(4) shl 3)).toByte())
            if (version.toInt() != 0) {
                throw CouldNotParseMessageException(payload)
            }
            val sequenceNumber = payload[4]
            val ackNumber = payload[5]
            // Same as Android: payload[6] is not masked with 0xff.
            val size = (payload[6].toInt() shl 3) or (payload[7].toUnsignedInt() ushr 5)
            payload.assertSizeAtLeast(size + HEADER_SIZE)

            val payloadEnd = 16 + size +
                if (type.hasTag()) 8 // TAG
                else 0

            return MessagePacket(
                type = type,
                ack = ack,
                eqos = eqos,
                priority = priority,
                lastMessage = lastMessage,
                gateway = gateway,
                sas = sas,
                tfs = tfs,
                version = version,
                sequenceNumber = sequenceNumber,
                ackNumber = ackNumber,
                source = Id(payload.copyOfRange(8, 12)),
                destination = Id(payload.copyOfRange(12, 16)),
                payload = payload.copyOfRange(16, payloadEnd)
            )
        }
    }
}

internal fun Byte.toUnsignedInt() = this.toInt() and 0xff

/** An encrypted message carries the 8-byte AES-CCM tag after its payload. */
private fun MessageType.hasTag(): Boolean = this == MessageType.ENCRYPTED || this == MessageType.ENCRYPTED_SIGNED

private fun ByteArray.assertSizeAtLeast(size: Int) {
    if (this.size < size) {
        throw CouldNotParseMessageException(this)
    }
}
