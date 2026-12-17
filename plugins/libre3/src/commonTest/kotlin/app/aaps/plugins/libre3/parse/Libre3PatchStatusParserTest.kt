package app.aaps.plugins.libre3.parse

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The health message of the sensor, 12 plain bytes. */
class Libre3PatchStatusParserTest {

    private fun status(
        lifeCount: Int = 1000,
        errorData: Int = 0,
        patchState: Int = 4,
    ): ByteArray {
        val out = ByteArray(Libre3PatchStatusParser.PLAINTEXT_SIZE)
        putS16(out, 0, lifeCount)
        putS16(out, 2, errorData)
        putS16(out, 4, -500)
        out[6] = 2
        out[7] = patchState.toByte()
        putS16(out, 8, lifeCount)
        return out
    }

    private fun putS16(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    @Test
    fun `a healthy sensor is read as running with no fault`() {
        val parsed = Libre3PatchStatusParser.parse(status())

        assertEquals(1000, parsed.lifeCount)
        assertTrue(parsed.patchState.isActive)
        assertEquals(Libre3SensorError.NONE, parsed.sensorError)
        assertFalse(parsed.hasSensorError())
    }

    @Test
    fun `the event number is shifted back up by four thousand`() {
        val parsed = Libre3PatchStatusParser.parse(status())

        assertEquals(3500, parsed.eventData)
    }

    @Test
    fun `every known fault code is read`() {
        assertEquals(Libre3SensorError.NONE, Libre3SensorError.fromCode(0))
        assertEquals(Libre3SensorError.INSERTION_FAILURE, Libre3SensorError.fromCode(3))
        assertEquals(Libre3SensorError.EXPIRED, Libre3SensorError.fromCode(5))
        assertEquals(Libre3SensorError.TERMINATED, Libre3SensorError.fromCode(6))
        assertEquals(Libre3SensorError.TERMINATED, Libre3SensorError.fromCode(8))
        assertEquals(Libre3SensorError.TRANSMISSION_ERROR, Libre3SensorError.fromCode(7))
    }

    @Test
    fun `a fault code this driver does not know is treated as a fault`() {
        val parsed = Libre3PatchStatusParser.parse(status(errorData = 99))

        assertEquals(Libre3SensorError.UNKNOWN, parsed.sensorError)
        assertTrue(parsed.hasSensorError())
    }

    @Test
    fun aSensorThatFailedAtInsertionEndedOrWasShutDownIsAFault() {
        for (code in listOf(3, 5, 6, 8)) {
            assertTrue(Libre3PatchStatusParser.parse(status(errorData = code)).hasSensorError())
        }
    }

    @Test
    fun `a sending problem alone does not bother the user`() {
        val parsed = Libre3PatchStatusParser.parse(status(errorData = 7))

        assertEquals(Libre3SensorError.TRANSMISSION_ERROR, parsed.sensorError)
        assertFalse(parsed.hasSensorError())
    }

    @Test
    fun `a bad state is a fault even when no code came with it`() {
        for (state in listOf(3, 5, 6, 7, 8)) {
            val parsed = Libre3PatchStatusParser.parse(status(patchState = state))

            assertFalse(parsed.patchState.isActive)
            assertTrue(parsed.hasSensorError())
        }
    }

    @Test
    fun `ended and shut down are told apart`() {
        assertTrue(Libre3PatchState(5).isExpiredOrError)
        assertFalse(Libre3PatchState(5).isTerminated)
        assertTrue(Libre3PatchState(6).isTerminated)
        assertTrue(Libre3PatchState(8).isTerminated)
    }

    @Test
    fun `a negative number keeps its sign`() {
        val raw = status()
        putS16(raw, 2, -3)

        assertEquals(-3, Libre3PatchStatusParser.parse(raw).errorData)
    }

    @Test
    fun `a message of the wrong size is refused`() {
        assertFailsWith<Libre3ParseException> { Libre3PatchStatusParser.parse(ByteArray(11)) }
    }
}
