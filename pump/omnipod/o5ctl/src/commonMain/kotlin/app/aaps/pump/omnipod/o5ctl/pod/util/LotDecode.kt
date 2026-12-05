package app.aaps.pump.omnipod.o5ctl.pod.util

/**
 * The fields of a modern (Dash and Omnipod 5) 32-bit Insulet lot number. Not for older (Eros) lot
 * numbers, which use another encoding.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../pod/util/LotDecode.kt` (itself from OmnipodKit
 * `LotDecode.swift`), same fields and same text. Changes required by KMP, same results:
 * - the date: milos/o5 takes `java.util.Calendar` on 1 January of 20YY and adds the day of the year
 *   minus one. Here the same date is counted by hand with the Gregorian leap years, so a day past the
 *   end of the year goes on into the next year, as `Calendar.add` does. A `jvmTest` checks this against
 *   `Calendar` for many lot numbers;
 * - `String.format(Locale.US, ...)` is written by hand (two-digit month and day, `0x` and 8 upper case
 *   hex digits).
 */
data class LotDecode(
    val lot: Long,
    val lotHex: String,
    val prefix: String,
    val productNum: Int,
    val productCode: String,
    val locationNum: Int,
    val locationCode: String,
    val dateMMDD: String,
    val dateYY: Int,
    val line: Int,
    val batch: String,
    val readableText: String
) {

    companion object {

        private val PRODUCT_CODE: Map<Int, String> = mapOf(
            0x04 to "D1",
            0x18 to "D2",
            0x36 to "D5",

            0x07 to "H1",
            0x1B to "H2",
            0x39 to "H5",

            0x02 to "E1",
            0x16 to "E2",
            0x34 to "E5",

            0x05 to "P1",
            0x19 to "P2",
            0x37 to "P5",

            0x03 to "A0",
            0x09 to "R1"
        )

        private val MFG_LOC: Map<Int, String> = mapOf(
            0 to "C",
            1 to "U",
            2 to "K",
            6 to "M"
        )

        private fun mask(bits: Int): Long = (1L shl bits) - 1L

        /**
         * The decoded lot information of a modern Insulet 32-bit lot number.
         *
         * @param lot the 32-bit lot number, as a Long so the whole unsigned range fits.
         */
        fun decode(lot: Long): LotDecode {
            val lot32 = lot and 0xFFFFFFFFL

            val prefix = if ((lot32 and 0x80000000L) == 0L) "P" else "E"

            val productNum = ((lot32 shr 25) and mask(6)).toInt()
            val productCode = PRODUCT_CODE[productNum] ?: "XX"

            val locationNum = ((lot32 shr 22) and mask(3)).toInt()
            val locationCode = MFG_LOC[locationNum] ?: "X"

            val dayNumber = ((lot32 shr 7) and mask(15)).toInt()
            val dateYY = dayNumber shr 9
            val dayOfYear = dayNumber - (dateYY shl 9)

            val dateMMDD: String = if (dayOfYear > 0) {
                val (month, day) = monthAndDay(dateYY + 2000, dayOfYear)
                twoDigits(month) + twoDigits(day)
            } else {
                "0000"
            }

            val line = ((lot32 shr 4) and mask(3)).toInt()
            val batch = (lot32 and mask(4)).toString(16).uppercase()

            val readableText = "$prefix$productCode$locationCode$dateMMDD$dateYY$line$batch"

            return LotDecode(
                lot = lot32,
                lotHex = "0x" + lot32.toString(16).uppercase().padStart(8, '0'),
                prefix = prefix,
                productNum = productNum,
                productCode = productCode,
                locationNum = locationNum,
                locationCode = locationCode,
                dateMMDD = dateMMDD,
                dateYY = dateYY,
                line = line,
                batch = batch,
                readableText = readableText
            )
        }

        /**
         * `Calendar.set(year, JANUARY, 1)` then `add(DAY_OF_YEAR, dayOfYear - 1)`: the month (1..12) and
         * the day of the month. A day after the end of [year] goes on into the next year.
         */
        private fun monthAndDay(year: Int, dayOfYear: Int): Pair<Int, Int> {
            var y = year
            var daysLeft = dayOfYear - 1
            var month = 0
            while (true) {
                val length = monthLength(y, month)
                if (daysLeft < length) return (month + 1) to (daysLeft + 1)
                daysLeft -= length
                month++
                if (month == 12) {
                    month = 0
                    y++
                }
            }
        }

        private fun monthLength(year: Int, month: Int): Int = when (month) {
            1             -> if (isLeapYear(year)) 29 else 28
            3, 5, 8, 10   -> 30
            else          -> 31
        }

        private fun isLeapYear(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

        private fun twoDigits(value: Int): String = value.toString().padStart(2, '0')
    }
}
