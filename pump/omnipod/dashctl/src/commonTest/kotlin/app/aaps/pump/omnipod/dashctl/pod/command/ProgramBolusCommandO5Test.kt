package app.aaps.pump.omnipod.dashctl.pod.command

import app.aaps.pump.omnipod.dashctl.pod.definition.ProgramReminder
import app.aaps.pump.omnipod.dashctl.pod.util.MessageUtil
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Omnipod 5 bolus format (milos/o5 `ProgramBolusCommand.O5BolusInfo`) and the Dash format kept as it
 * was. Runs on the JVM and on the iOS simulator.
 */
class ProgramBolusCommandO5Test {

    private fun builder(units: Double = 5.0) = ProgramBolusCommand.Builder()
        .setNumberOfUnits(units)
        .setProgramReminder(ProgramReminder(false, true, 0.toByte()))
        .setDelayBetweenPulsesInEighthSeconds(16.toByte())
        .setUniqueId(37879809)
        .setSequenceNumber(14.toShort())
        .setNonce(1229869870)

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }.uppercase()

    @Test
    fun `without O5 info the Dash bytes are the Android vector`() {
        // The vector of the Android ProgramBolusCommandTest (jvmTest), unchanged.
        assertEquals(
            "02420001381F1A0E494E532E02010F01064000640064170D4003E800030D4000000000000080F6",
            hex(builder().build().encoded)
        )
    }

    @Test
    fun `with O5 info the bolus part is 20 bytes and ends with source meal and correction`() {
        val dash = builder().build().encoded
        val o5 = builder().setO5BolusInfo(mealUnits = 3.0, correctionUnits = 2.0).build().encoded
        assertEquals(dash.size + 5, o5.size)
        // Header: the length field (bytes 4..5, low 10 bits) is 5 more; unique id and sequence the same.
        assertEquals(dash.copyOfRange(0, 4).toList(), o5.copyOfRange(0, 4).toList())
        val dashLength = ((dash[4].toInt() and 0x03) shl 8) or (dash[5].toInt() and 0xff)
        val o5Length = ((o5[4].toInt() and 0x03) shl 8) or (o5[5].toInt() and 0xff)
        assertEquals(dashLength + 5, o5Length)
        // The interlock (0x1a) part is the same.
        val interlockEnd = 8 + (dash[7].toInt() and 0xff)
        assertEquals(dash.copyOfRange(6, interlockEnd).toList(), o5.copyOfRange(6, interlockEnd).toList())
        // The bolus part: 0x17, body length 18, then the Dash 13 bytes, then source 1, meal 600 (0x0258), correction 400 (0x0190).
        assertEquals("1712" + hex(dash.copyOfRange(interlockEnd + 2, interlockEnd + 15)) + "0102580190", hex(o5.copyOfRange(interlockEnd, interlockEnd + 20)))
        // The CRC covers the whole O5 command.
        val crc = MessageUtil.createCrc(o5.copyOfRange(0, o5.size - 2))
        assertEquals(crc, (((o5[o5.size - 2].toInt() and 0xff) shl 8) or (o5[o5.size - 1].toInt() and 0xff)).toShort())
    }

    @Test
    fun `meal and correction are tenth pulses rounded as Java Math round`() {
        fun tail(meal: Double, correction: Double): String {
            val encoded = builder().setO5BolusInfo(meal, correction).build().encoded
            return hex(encoded.copyOfRange(encoded.size - 6, encoded.size - 2))
        }
        // 0.05 U = 10 tenth pulses; 1.23 U x 200 is 245.99... and rounds to 246 (0x00F6), not cut to 245; 0.0 is 0.
        assertEquals("000A0000", tail(0.05, 0.0))
        assertEquals("00F60000", tail(1.23, 0.0))
        assertEquals("00000BB8", tail(0.0, 15.0))
    }

    @Test
    fun `the prime info is meal 0 and correction 0`() {
        val encoded = builder(2.6).setO5BolusInfo(0.0, 0.0).build().encoded
        assertEquals("0100000000", hex(encoded.copyOfRange(encoded.size - 7, encoded.size - 2)))
    }
}
