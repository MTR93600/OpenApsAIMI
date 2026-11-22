package app.aaps.plugins.sync.nsclientV3.clientcontrol.compose

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The pure Kotlin QR encoder the iOS master uses. These checks need no picture and no camera, so they run on
 * every target, the iOS simulator too. That a reader really gets the text back is checked on the JVM with ZXing
 * (`QrCodeEncoderZxingTest`).
 */
class QrCodeEncoderTest {

    @Test
    fun `the data capacity of level M matches the standard`() {
        // ISO/IEC 18004 table 7, level M: data codewords per version.
        assertEquals(16, QrCodeEncoder.dataCodewords(1))
        assertEquals(28, QrCodeEncoder.dataCodewords(2))
        assertEquals(154, QrCodeEncoder.dataCodewords(8))
        assertEquals(216, QrCodeEncoder.dataCodewords(10))
        assertEquals(1128, QrCodeEncoder.dataCodewords(27))
        assertEquals(2334, QrCodeEncoder.dataCodewords(40))
    }

    /**
     * Byte counts at the edge of each version. The ECI header takes 12 bits, so each version holds one byte less
     * than the plain byte capacity of the standard table (14 at version 1, 2331 at version 40).
     */
    @Test
    fun `the smallest version that holds the text is used`() {
        val cases = listOf(
            0 to 1, 1 to 1, 13 to 1, 14 to 2, 25 to 2, 26 to 3,
            // Version 10 is where the byte count field grows from 8 to 16 bits.
            179 to 9, 180 to 10, 212 to 10,
            2330 to 40
        )
        for ((length, version) in cases) {
            val modules = assertNotNull(QrCodeEncoder.encode("a".repeat(length)), "length $length")
            assertEquals(QrCodeEncoder.sizeOf(version), modules.size, "length $length")
        }
    }

    @Test
    fun `a text longer than version 40 holds gives no code`() {
        assertNull(QrCodeEncoder.encode("a".repeat(2331)))
    }

    @Test
    fun `letters outside ASCII count as their UTF-8 bytes`() {
        // Each "é" is 2 bytes in UTF-8: 6 of them fit version 1, 7 do not.
        assertEquals(21, QrCodeEncoder.encode("é".repeat(6))?.size)
        assertEquals(25, QrCodeEncoder.encode("é".repeat(7))?.size)
    }

    @Test
    fun `the sizes follow the version`() {
        assertEquals(21, QrCodeEncoder.sizeOf(1))
        assertEquals(25, QrCodeEncoder.sizeOf(2))
        assertEquals(177, QrCodeEncoder.sizeOf(40))
    }

    @Test
    fun `the three finder patterns sit in the corners without border`() {
        for (text in sampleTexts) {
            val modules = assertNotNull(QrCodeEncoder.encode(text))
            assertFinder(modules, 0, 0)
            assertFinder(modules, modules.size - 7, 0)
            assertFinder(modules, 0, modules.size - 7)
        }
    }

    @Test
    fun `the timing patterns alternate between the finders`() {
        for (text in sampleTexts) {
            val modules = assertNotNull(QrCodeEncoder.encode(text))
            for (i in 8 until modules.size - 8) {
                assertEquals(i % 2 == 0, modules[i, 6], "row 6 at $i")
                assertEquals(i % 2 == 0, modules[6, i], "column 6 at $i")
            }
        }
    }

    @Test
    fun `the format bits say level M and both copies agree`() {
        val masks = mutableSetOf<Int>()
        for (text in sampleTexts + manyTexts()) {
            val modules = assertNotNull(QrCodeEncoder.encode(text))
            val first = formatBitsFirstCopy(modules)
            assertEquals(first, formatBitsSecondCopy(modules), text)
            val data = first xor FORMAT_MASK
            // The top two bits are the level: 00 is M.
            assertEquals(0, data ushr 13, text)
            assertEquals(formatWithCheck(data ushr 10), data, "BCH check of the format bits")
            assertTrue(modules[8, modules.size - 8], "the square that is always dark")
            masks += (data ushr 10) and 7
        }
        // The mask is chosen per code, not fixed.
        assertTrue(masks.size > 1, "masks used: $masks")
    }

    @Test
    fun `codes from version 7 carry the version in both copies`() {
        for (length in listOf(150, 400, 1000, 2330)) {
            val modules = assertNotNull(QrCodeEncoder.encode("b".repeat(length)))
            val version = (modules.size - 17) / 4
            assertTrue(version >= 7)
            var topRight = 0
            var bottomLeft = 0
            for (i in 17 downTo 0) {
                val a = modules.size - 11 + i % 3
                val b = i / 3
                topRight = (topRight shl 1) or (if (modules[a, b]) 1 else 0)
                bottomLeft = (bottomLeft shl 1) or (if (modules[b, a]) 1 else 0)
            }
            assertEquals(topRight, bottomLeft)
            assertEquals(version, topRight ushr 12)
            assertEquals(versionWithCheck(version), topRight)
        }
    }

    @Test
    fun `the same text always gives the same code`() {
        val text = sampleTexts.last()
        val a = assertNotNull(QrCodeEncoder.encode(text))
        val b = assertNotNull(QrCodeEncoder.encode(text))
        for (y in 0 until a.size) for (x in 0 until a.size) assertEquals(a[x, y], b[x, y])
    }

    /** On every platform (ZXing on the JVM, the Kotlin encoder on iOS) a code is made, so the QR options show. */
    @Test
    fun `this platform offers the QR code`() {
        assertTrue(qrCodeAvailable)
        assertEquals(21, qrModules("AAPS")?.size)
    }

    private fun assertFinder(modules: QrModules, left: Int, top: Int) {
        for (dy in 0 until 7) for (dx in 0 until 7) {
            val ring = maxOf(maxOf(dx, 6 - dx), maxOf(dy, 6 - dy)) - 3
            // Ring 3 is the dark outline, ring 2 the light one, rings 0 and 1 the dark centre.
            assertEquals(ring != 2, modules[left + dx, top + dy], "finder at $left $top, square $dx $dy")
        }
        // The light separator around the finder, where it lies inside the code.
        for (i in -1..7) {
            for ((x, y) in listOf(left - 1 to top + i, left + 7 to top + i, left + i to top - 1, left + i to top + 7)) {
                if (x in 0 until modules.size && y in 0 until modules.size) assertTrue(!modules[x, y], "separator at $x $y")
            }
        }
    }

    private fun formatBitsFirstCopy(modules: QrModules): Int {
        var bits = 0
        fun put(i: Int, dark: Boolean) {
            if (dark) bits = bits or (1 shl i)
        }
        for (i in 0..5) put(i, modules[8, i])
        put(6, modules[8, 7])
        put(7, modules[8, 8])
        put(8, modules[7, 8])
        for (i in 9 until 15) put(i, modules[14 - i, 8])
        return bits
    }

    private fun formatBitsSecondCopy(modules: QrModules): Int {
        val size = modules.size
        var bits = 0
        for (i in 0 until 8) if (modules[size - 1 - i, 8]) bits = bits or (1 shl i)
        for (i in 8 until 15) if (modules[8, size - 15 + i]) bits = bits or (1 shl i)
        return bits
    }

    /** The 5 format data bits followed by their 10 bit BCH check, before the XOR mask. */
    private fun formatWithCheck(data: Int): Int {
        var rem = data
        for (i in 0 until 10) rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        return (data shl 10) or (rem and 0x3FF)
    }

    private fun versionWithCheck(version: Int): Int {
        var rem = version
        for (i in 0 until 12) rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
        return (version shl 12) or (rem and 0xFFF)
    }

    /** Texts of many lengths and contents, so several masks get chosen. */
    private fun manyTexts(): List<String> = (1..60).map { n -> (0 until n * 3).map { i -> 'a' + (i * 7 + n) % 26 }.joinToString("") }

    private val sampleTexts = listOf(
        "",
        "AAPS",
        "https://example.invalid/pair?token=client-0123456789abcdef&name=Test",
        "Glucose 5.5 mmol/L ÄÖÜ ß 日本語",
        "x".repeat(300)
    )

    private companion object {

        const val FORMAT_MASK = 0x5412
    }
}
