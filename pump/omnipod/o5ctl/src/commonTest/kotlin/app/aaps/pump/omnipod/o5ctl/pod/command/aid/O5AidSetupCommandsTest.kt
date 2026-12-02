package app.aaps.pump.omnipod.o5ctl.pod.command.aid

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Port of milos/o5 `O5AidSetupCommandsTest`: the 8 AID setup commands, in order, byte for byte (the
 * values OmnipodKit sends, checked there against a recorded O5 pairing). The session is a recording
 * [O5AidSetupChannel] in place of the Mockito mock, and the clock is fixed, so the UTC time is an exact
 * value. Runs on the JVM and on the iOS simulator.
 */
class O5AidSetupCommandsTest {

    private class Recording(private val failAt: Int? = null) : O5AidSetupChannel {

        val payloads = mutableListOf<ByteArray>()
        val prefixes = mutableListOf<String>()

        override fun sendAidSetupCommand(payload: ByteArray, expectedResponsePrefix: String): ByteArray {
            if (payloads.size == failAt) throw IllegalStateException("answer lost")
            payloads += payload
            prefixes += expectedResponsePrefix
            return ByteArray(0)
        }
    }

    private fun ascii(text: String) = text.encodeToByteArray()

    @Test
    fun `sends all 8 AID setup commands in order with the exact OmnipodKit wire format`() {
        val session = Recording()

        O5AidSetupCommands.send(session, nowMs = 1_764_633_600_999L)

        assertEquals(8, session.payloads.size)
        assertContentEquals(ascii("SE255.2=1764633600"), session.payloads[0], "UTC seconds, the milliseconds cut")
        assertEquals("ES255.2=", session.prefixes[0])

        assertContentEquals(ascii("S3.2=") + byteArrayOf(0x00, 0x03, 0x00, 0x0E, 0x00) + ascii(",G3.2"), session.payloads[1])
        assertEquals("3.2=", session.prefixes[1])

        val expectedTargets = ByteArray(2 + 48 * 4)
        expectedTargets[0] = 0x00
        expectedTargets[1] = 0xC0.toByte()
        for (slot in 0 until 48) {
            val offset = 2 + slot * 4
            expectedTargets[offset] = 0x00
            expectedTargets[offset + 1] = 0x00
            expectedTargets[offset + 2] = 0x00
            expectedTargets[offset + 3] = 0x6E
        }
        assertContentEquals(ascii("S3.1=") + expectedTargets + ascii(",G3.1"), session.payloads[2])
        assertEquals(204, session.payloads[2].size)
        assertEquals("3.1=", session.prefixes[2])

        assertContentEquals(ascii("S3.9=8,G3.9"), session.payloads[3])
        assertEquals("3.9=", session.prefixes[3])

        assertContentEquals(ascii("S3.7=3670015,G3.7"), session.payloads[4])
        assertEquals("3.7=", session.prefixes[4])

        val expectedHistory = ascii("SE2.1=") + byteArrayOf(0x00, 0xA8.toByte()) + ByteArray(24 * 7)
        assertEquals(176, expectedHistory.size)
        for (i in 5..7) {
            assertContentEquals(expectedHistory, session.payloads[i])
            assertEquals("ES2.1=", session.prefixes[i])
        }
    }

    @Test
    fun `a failed command is thrown on and nothing after it is sent`() {
        val session = Recording(failAt = 3)
        assertFailsWith<IllegalStateException> { O5AidSetupCommands.send(session, nowMs = 0L) }
        assertEquals(3, session.payloads.size)
    }

    @Test
    fun `the time is the phone clock in UTC seconds`() {
        val session = Recording()
        O5AidSetupCommands.send(session, nowMs = 999L)
        assertContentEquals(ascii("SE255.2=0"), session.payloads[0])
    }
}
