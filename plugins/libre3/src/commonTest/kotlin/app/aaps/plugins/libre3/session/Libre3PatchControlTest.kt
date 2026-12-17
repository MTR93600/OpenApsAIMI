package app.aaps.plugins.libre3.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The one command this driver writes to a sensor.
 *
 * The expected bytes are published vectors. The life count is little endian, which is the detail
 * worth a test of its own: asking 0x038B the other way round asks for minute 35587 of a sensor
 * that lives 20160 minutes, and the answer would be nothing at all.
 */
class Libre3PatchControlTest {

    private fun hex(bytes: ByteArray) =
        bytes.joinToString("") { b -> ((b.toInt() and 0xFF) + 0x100).toString(16).substring(1) }

    @Test
    fun theHistoricRequestMatchesThePublishedBytes() {
        assertEquals("01000105000000", hex(Libre3PatchControl.rangeRequest(Libre3PatchControl.Stream.HISTORIC, 5)))
        assertEquals("010001" + "8b03" + "0000", hex(Libre3PatchControl.rangeRequest(Libre3PatchControl.Stream.HISTORIC, 907)))
        assertEquals("010001" + "3104" + "0000", hex(Libre3PatchControl.rangeRequest(Libre3PatchControl.Stream.HISTORIC, 1073)))
    }

    @Test
    fun theClinicalRequestOnlyChangesTheStreamByte() {
        assertEquals("01010101000000", hex(Libre3PatchControl.rangeRequest(Libre3PatchControl.Stream.CLINICAL, 1)))
        assertEquals("010101" + "3104" + "0000", hex(Libre3PatchControl.rangeRequest(Libre3PatchControl.Stream.CLINICAL, 1073)))
    }

    @Test
    fun everyCommandIsSevenBytes() {
        // The sensor refuses anything else, and the sealed frame's size depends on it.
        assertEquals(
            Libre3PatchControl.PLAINTEXT_SIZE,
            Libre3PatchControl.rangeRequest(Libre3PatchControl.Stream.HISTORIC, 0).size,
        )
        assertEquals(
            Libre3PatchControl.PLAINTEXT_SIZE,
            Libre3PatchControl.rangeRequest(Libre3PatchControl.Stream.HISTORIC, 0xFFFF).size,
        )
    }

    @Test
    fun aLifeCountTheCounterCannotHoldIsRefused() {
        // Silently wrapping would ask for a different part of the sensor's life and quietly fill
        // the gap with the wrong hours.
        assertFailsWith<IllegalArgumentException> {
            Libre3PatchControl.rangeRequest(Libre3PatchControl.Stream.HISTORIC, 0x1_0000)
        }
        assertFailsWith<IllegalArgumentException> {
            Libre3PatchControl.rangeRequest(Libre3PatchControl.Stream.HISTORIC, -1)
        }
    }
}
