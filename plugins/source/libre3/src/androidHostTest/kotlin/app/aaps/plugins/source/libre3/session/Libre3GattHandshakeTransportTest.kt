package app.aaps.plugins.source.libre3.session

import app.aaps.plugins.source.libre3.gatt.Libre3BluetoothUuids
import app.aaps.plugins.source.libre3.gatt.Libre3LinkIo
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertFailsWith

/**
 * How the handshake reaches the wire.
 *
 * The three kinds of channel need three different treatments, and getting that wrong is invisible
 * in a compiler and fatal on a real sensor:
 *
 * - a command goes out with nothing in front of it (`writeRaw`),
 * - a command answer is read exactly as it arrived, because its first byte is the answer,
 * - a certificate or challenge answer is put back together from pieces that carry a counter.
 *
 * Source: LibreCRKit `SensorSessionTransport.swift`, where `writeCommand` uses `session.writeRaw`
 * and `awaitCommandResponse` returns the raw fragment, while `awaitNotify(on:exactly:)` builds a
 * fresh reassembler.
 */
class Libre3GattHandshakeTransportTest {

    /** Records what was asked of the link, and answers from a script. */
    private class RecordingGatt : Libre3LinkIo {

        val framedWrites = mutableListOf<Pair<String, ByteArray>>()
        val rawWrites = mutableListOf<Pair<String, ByteArray>>()
        val rawWaits = mutableListOf<String>()
        val sizedWaits = mutableListOf<Pair<String, Int>>()

        var rawAnswer: ByteArray? = byteArrayOf(0x08)
        var sizedAnswer: ByteArray? = ByteArray(23)
        var writeWorks = true

        override var isUp = true
        override suspend fun setNotify(characteristic: String, enabled: Boolean): Boolean = true

        override suspend fun write(characteristic: String, payload: ByteArray): Boolean {
            framedWrites.add(characteristic to payload)
            return writeWorks
        }

        override suspend fun writeRaw(characteristic: String, payload: ByteArray): Boolean {
            rawWrites.add(characteristic to payload)
            return writeWorks
        }

        override suspend fun awaitNotifyRaw(characteristic: String, timeoutMs: Long): ByteArray? {
            rawWaits.add(characteristic)
            return rawAnswer
        }

        override suspend fun awaitNotify(characteristic: String, exactly: Int, timeoutMs: Long): ByteArray? {
            sizedWaits.add(characteristic to exactly)
            return sizedAnswer
        }

        override suspend fun awaitDataPlaneNotify(timeoutMs: Long): Pair<String, ByteArray>? = null
    }

    @Test
    fun `a command goes out on its own, with no place marker in front`() = runTest {
        val gatt = RecordingGatt()

        Libre3GattHandshakeTransport(gatt).writeCommand(0x11)

        assertThat(gatt.rawWrites).hasSize(1)
        assertThat(gatt.rawWrites[0].first).isEqualTo(Libre3BluetoothUuids.SEC_COMMAND_RESPONSE)
        assertThat(gatt.rawWrites[0].second).isEqualTo(byteArrayOf(0x11))
        // Sent the other way it would arrive as 00 00 11 and the sensor would ignore it.
        assertThat(gatt.framedWrites).isEmpty()
    }

    @Test
    fun `a command answer is read exactly as it arrived`() = runTest {
        val gatt = RecordingGatt().apply { rawAnswer = byteArrayOf(0x04, 0x00) }

        val answer = Libre3GattHandshakeTransport(gatt).awaitNotify(Libre3HandshakeChannel.COMMAND)

        assertThat(answer[0]).isEqualTo(0x04.toByte())
        assertThat(gatt.rawWaits).containsExactly(Libre3BluetoothUuids.SEC_COMMAND_RESPONSE)
        // Nothing was put back together, so the first byte is still the answer of the sensor.
        assertThat(gatt.sizedWaits).isEmpty()
    }

    @Test
    fun `a certificate or challenge answer is put back together to its full size`() = runTest {
        val gatt = RecordingGatt()
        val transport = Libre3GattHandshakeTransport(gatt)

        transport.awaitNotify(Libre3HandshakeChannel.CHALLENGE, 23)
        transport.awaitNotify(Libre3HandshakeChannel.CERT, 140)

        assertThat(gatt.sizedWaits).containsExactly(
            Libre3BluetoothUuids.SEC_CHALLENGE_DATA to 23,
            Libre3BluetoothUuids.SEC_CERT_DATA to 140,
        ).inOrder()
    }

    @Test
    fun `a certificate goes out cut into pieces, not in one write`() = runTest {
        val gatt = RecordingGatt()

        Libre3GattHandshakeTransport(gatt).write(Libre3HandshakeChannel.CERT, ByteArray(162))

        assertThat(gatt.framedWrites).hasSize(1)
        assertThat(gatt.framedWrites[0].first).isEqualTo(Libre3BluetoothUuids.SEC_CERT_DATA)
        assertThat(gatt.rawWrites).isEmpty()
    }

    @Test
    fun `a sensor that says nothing is reported instead of being waited on for ever`() = runTest {
        val gatt = RecordingGatt().apply { rawAnswer = null }

        assertFailsWith<Libre3HandshakeException> {
            Libre3GattHandshakeTransport(gatt).awaitNotify(Libre3HandshakeChannel.COMMAND)
        }
    }

    @Test
    fun `a dropped link during a wait is reported, not read as an answer`() = runTest {
        val gatt = RecordingGatt().apply { rawAnswer = ByteArray(0) }

        assertFailsWith<Libre3HandshakeException> {
            Libre3GattHandshakeTransport(gatt).awaitNotify(Libre3HandshakeChannel.COMMAND)
        }
    }

    @Test
    fun `a wait that ends with the link says that the link dropped`() = runTest {
        val gatt = RecordingGatt().apply { rawAnswer = null; isUp = false }

        val error = assertFailsWith<Libre3HandshakeException> {
            Libre3GattHandshakeTransport(gatt).awaitNotify(Libre3HandshakeChannel.COMMAND)
        }

        assertThat(error.message).contains("link dropped")
        assertThat(error.refused).isFalse()
    }

    @Test
    fun `a write that did not reach the sensor ends the handshake at once`() = runTest {
        val gatt = RecordingGatt().apply { writeWorks = false }
        val transport = Libre3GattHandshakeTransport(gatt)

        assertFailsWith<Libre3HandshakeException> { transport.writeCommand(0x11) }
        assertFailsWith<Libre3HandshakeException> { transport.write(Libre3HandshakeChannel.CERT, ByteArray(162)) }
        // Nothing was waited for, so a lost write does not cost the whole answer timeout.
        assertThat(gatt.rawWaits).isEmpty()
        assertThat(gatt.sizedWaits).isEmpty()
    }
}
