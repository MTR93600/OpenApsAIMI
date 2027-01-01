package app.aaps.plugins.source.libre3.session

import app.aaps.plugins.source.libre3.gatt.Libre3BluetoothUuids
import app.aaps.plugins.source.libre3.gatt.Libre3LinkIo

/**
 * Puts the handshake on top of a real Bluetooth link.
 *
 * The handshake itself knows nothing about Bluetooth, which is what lets its whole command order be unit tested. This
 * class is the only place where the two meet.
 */
class Libre3GattHandshakeTransport(
    private val io: Libre3LinkIo,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : Libre3HandshakeTransport {

    /**
     * The command byte goes out on its own, with nothing in front of it. Sent like an ordinary message, it would get a
     * two byte place marker first, so `0x11` would arrive as `00 00 11` and the sensor would not act on it.
     */
    override suspend fun writeCommand(command: Byte) {
        if (!io.writeRaw(Libre3BluetoothUuids.SEC_COMMAND_RESPONSE, byteArrayOf(command))) throw notWritten(Libre3HandshakeChannel.COMMAND)
    }

    override suspend fun write(channel: Libre3HandshakeChannel, payload: ByteArray) {
        if (!io.write(uuidOf(channel), payload)) throw notWritten(channel)
    }

    override suspend fun awaitNotify(channel: Libre3HandshakeChannel, expectedSize: Int?): ByteArray {
        val answer = when {
            // The command channel answers with one piece whose first byte is the answer itself. Putting it through the
            // message builder would drop that byte as if it were a counter.
            channel == Libre3HandshakeChannel.COMMAND -> io.awaitNotifyRaw(uuidOf(channel), timeoutMs)

            expectedSize != null                      -> io.awaitNotify(uuidOf(channel), expectedSize, timeoutMs)

            // The certificate and challenge channels always send pieces with a counter, so the caller has to say how
            // long the message is. Read raw, a piece would still have its counter in front, which no parser expects.
            else                                      ->
                throw Libre3HandshakeException("a size is needed to read the ${channel.name.lowercase()} channel")
        }
        if (answer == null || answer.isEmpty()) {
            throw Libre3HandshakeException(
                if (io.isUp) "the sensor did not answer on the ${channel.name.lowercase()} channel"
                else "the link dropped while waiting for the sensor"
            )
        }
        return answer
    }

    private fun notWritten(channel: Libre3HandshakeChannel) =
        Libre3HandshakeException("the ${channel.name.lowercase()} channel could not be written")

    private fun uuidOf(channel: Libre3HandshakeChannel) = when (channel) {
        Libre3HandshakeChannel.CERT      -> Libre3BluetoothUuids.SEC_CERT_DATA
        Libre3HandshakeChannel.CHALLENGE -> Libre3BluetoothUuids.SEC_CHALLENGE_DATA
        Libre3HandshakeChannel.COMMAND   -> Libre3BluetoothUuids.SEC_COMMAND_RESPONSE
    }

    companion object {

        /** The upstream project waits two seconds per step. Five leaves room for a slow phone. */
        const val DEFAULT_TIMEOUT_MS = 5_000L
    }
}
