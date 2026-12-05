package app.aaps.pump.omnipod.o5ctl.pod.util

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [LotDecode] on lot numbers built from the bit layout (milos/o5 has no test for it). Each lot is
 * prefix (bit 31), product (bits 25..30), place (bits 22..24), year and day (bits 7..21, year in the
 * high 6 bits of the 15), line (bits 4..6) and batch (bits 0..3). The dates are checked against
 * `java.util.Calendar` in `LotDecodeCalendarTest` (jvmTest). Runs on the JVM and on the iOS simulator.
 */
class LotDecodeTest {

    private fun lot(prefixE: Boolean, product: Int, place: Int, year: Int, day: Int, line: Int, batch: Int): Long =
        ((if (prefixE) 1L else 0L) shl 31) or (product.toLong() shl 25) or (place.toLong() shl 22) or
            (((year shl 9) or day).toLong() shl 7) or (line.toLong() shl 4) or batch.toLong()

    @Test
    fun `an O5 lot decodes every field`() {
        val decoded = LotDecode.decode(lot(prefixE = false, product = 0x36, place = 1, year = 25, day = 32, line = 3, batch = 0xA))
        assertEquals("P", decoded.prefix)
        assertEquals("D5", decoded.productCode)
        assertEquals("U", decoded.locationCode)
        assertEquals("0201", decoded.dateMMDD)
        assertEquals(25, decoded.dateYY)
        assertEquals(3, decoded.line)
        assertEquals("A", decoded.batch)
        assertEquals("PD5U0201253A", decoded.readableText)
    }

    @Test
    fun `the high bit gives the E prefix and the hex text has 8 upper case digits`() {
        val decoded = LotDecode.decode(lot(prefixE = true, product = 0x04, place = 6, year = 24, day = 60, line = 0, batch = 0))
        assertEquals("E", decoded.prefix)
        assertEquals("D1", decoded.productCode)
        assertEquals("M", decoded.locationCode)
        assertEquals("0229", decoded.dateMMDD, "day 60 of a leap year")
        assertEquals("ED1M02292400", decoded.readableText)
        assertEquals(0x8000_0000L or (0x04L shl 25) or (6L shl 22) or (((24 shl 9) or 60).toLong() shl 7), decoded.lot)
        assertEquals("0x" + decoded.lot.toString(16).uppercase().padStart(8, '0'), decoded.lotHex)
        assertEquals(10, decoded.lotHex.length)
    }

    @Test
    fun `a small lot keeps the leading zeros of its hex text`() {
        assertEquals("0x0000000F", LotDecode.decode(0xFL).lotHex)
    }

    @Test
    fun `unknown product and place codes read as XX and X`() {
        val decoded = LotDecode.decode(lot(prefixE = false, product = 0x3F, place = 7, year = 26, day = 1, line = 7, batch = 0xF))
        assertEquals("XX", decoded.productCode)
        assertEquals("X", decoded.locationCode)
        assertEquals("0101", decoded.dateMMDD)
        assertEquals("F", decoded.batch)
    }

    @Test
    fun `day 0 has no date`() {
        assertEquals("0000", LotDecode.decode(lot(prefixE = false, product = 0x36, place = 0, year = 25, day = 0, line = 0, batch = 0)).dateMMDD)
    }

    @Test
    fun `the last day of a year and a day past it go on into the next year as Calendar does`() {
        assertEquals("1231", LotDecode.decode(lot(false, 0x36, 0, 25, 365, 0, 0)).dateMMDD)
        assertEquals("1231", LotDecode.decode(lot(false, 0x36, 0, 24, 366, 0, 0)).dateMMDD)
        assertEquals("0101", LotDecode.decode(lot(false, 0x36, 0, 25, 366, 0, 0)).dateMMDD)
        assertEquals("0526", LotDecode.decode(lot(false, 0x36, 0, 25, 511, 0, 0)).dateMMDD, "day 146 of 2026")
    }

    @Test
    fun `only the low 32 bits of the lot count`() {
        val value = lot(false, 0x36, 1, 25, 32, 3, 0xA)
        assertEquals(LotDecode.decode(value), LotDecode.decode(value or (0x7L shl 32)))
    }
}
