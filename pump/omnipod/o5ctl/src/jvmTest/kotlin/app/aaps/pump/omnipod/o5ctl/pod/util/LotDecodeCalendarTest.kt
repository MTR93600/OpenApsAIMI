package app.aaps.pump.omnipod.o5ctl.pod.util

import java.util.Calendar
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The date of [LotDecode] against the milos/o5 code it replaces: `java.util.Calendar` on 1 January of
 * 20YY plus the day of the year minus one, and `String.format(Locale.US, "%02d%02d", ...)`. Every year
 * (0..63) and every day (1..511) the 15 bits can hold, and the hex text. JVM only: there is no
 * `Calendar` in commonMain.
 */
class LotDecodeCalendarTest {

    private fun milosDate(year: Int, dayOfYear: Int): String {
        val calendar = Calendar.getInstance()
        calendar.clear()
        calendar.set(year + 2000, Calendar.JANUARY, 1)
        calendar.add(Calendar.DAY_OF_YEAR, dayOfYear - 1)
        return String.format(Locale.US, "%02d%02d", calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun `every year and day gives the date Calendar gives`() {
        for (year in 0..63) {
            for (day in 1..511) {
                val lot = (((year shl 9) or day).toLong() shl 7)
                assertEquals(milosDate(year, day), LotDecode.decode(lot).dateMMDD, "year $year day $day")
            }
        }
    }

    @Test
    fun `the hex text is the one of String format`() {
        for (lot in listOf(0L, 0xFL, 0x1234ABCDL, 0x8000_0000L, 0xFFFF_FFFFL)) {
            assertEquals(String.format(Locale.US, "0x%08X", lot), LotDecode.decode(lot).lotHex)
        }
    }
}
