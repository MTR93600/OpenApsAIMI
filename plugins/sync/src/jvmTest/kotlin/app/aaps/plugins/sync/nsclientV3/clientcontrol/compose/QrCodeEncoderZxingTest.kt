package app.aaps.plugins.sync.nsclientV3.clientcontrol.compose

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.decoder.Decoder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The real test of the pure Kotlin encoder that the iOS master uses: ZXing, a reader written by other people,
 * gets the exact text back from every code. The desktop test classpath has ZXing because the desktop app uses it
 * for its own codes.
 */
class QrCodeEncoderZxingTest {

    @Test
    fun `ZXing reads back short and pairing like texts`() {
        for (text in texts) assertDecodes(text)
    }

    @Test
    fun `ZXing reads back texts outside ASCII`() {
        for (text in listOf("Ä", "Blutzucker ÄÖÜ ß", "glycémie élevée", "日本語のテキスト", "Ελληνικά", "emoji 😀🎉", "mixed é日😀a")) {
            assertDecodes(text)
        }
    }

    /** At the full capacity of every version and one byte over it, so all 40 versions and both count sizes are read. */
    @Test
    fun `ZXing reads back every version at its limits`() {
        val random = Random(42)
        for (version in QrCodeEncoder.MIN_VERSION..QrCodeEncoder.MAX_VERSION) {
            val countBits = if (version <= 9) 8 else 16
            val capacity = (QrCodeEncoder.dataCodewords(version) * 8 - 12 - 4 - countBits) / 8
            val full = randomAscii(random, capacity)
            assertEquals(QrCodeEncoder.sizeOf(version), assertDecodes(full).size, "full version $version")
            if (version < QrCodeEncoder.MAX_VERSION) {
                assertEquals(QrCodeEncoder.sizeOf(version + 1), assertDecodes(full + "z").size, "one over version $version")
            }
        }
    }

    @Test
    fun `ZXing reads back random texts of random lengths`() {
        val random = Random(7)
        repeat(200) {
            assertDecodes(randomAscii(random, random.nextInt(0, 600)))
        }
    }

    /** Through the camera path of ZXing: drawn like `QrCodeImage` (black on white, quiet zone of 4), then found. */
    @Test
    fun `ZXing finds the code in a picture`() {
        for (text in texts + "y".repeat(1500)) {
            val modules = assertNotNull(QrCodeEncoder.encode(text))
            val scale = 4
            val side = (modules.size + 2 * QUIET) * scale
            val pixels = IntArray(side * side) { i ->
                val mx = (i % side) / scale - QUIET
                val my = (i / side) / scale - QUIET
                val dark = mx in 0 until modules.size && my in 0 until modules.size && modules[mx, my]
                if (dark) BLACK else WHITE
            }
            val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(side, side, pixels)))
            val result = QRCodeReader().decode(bitmap, mapOf(DecodeHintType.TRY_HARDER to true))
            assertEquals(text, result.text)
        }
    }

    /** ZXing makes the codes on Android and the desktop. For the same text both make a code of the same size. */
    @Test
    fun `the code has the same size as the ZXing one`() {
        for (text in texts.filter { it.isNotEmpty() } + "Blutzucker ÄÖÜ ß" + "q".repeat(1000)) {
            assertEquals(qrModules(text)?.size, QrCodeEncoder.encode(text)?.size, text)
        }
    }

    /** Decodes the squares directly, without a picture, and checks that no error had to be corrected. */
    private fun assertDecodes(text: String): QrModules {
        val modules = assertNotNull(QrCodeEncoder.encode(text), "no code for a text of ${text.length} characters")
        val matrix = BitMatrix(modules.size)
        for (y in 0 until modules.size) for (x in 0 until modules.size) if (modules[x, y]) matrix.set(x, y)
        val result = Decoder().decode(matrix)
        assertEquals(text, result.text)
        assertEquals(0, result.errorsCorrected ?: 0, "errors corrected for a text of ${text.length} characters")
        return modules
    }

    /** Letters, digits and URL signs, lowercase included, so ZXing would also use byte mode for it. */
    private fun randomAscii(random: Random, length: Int): String =
        (0 until length).map { URL_CHARS[random.nextInt(URL_CHARS.length)] }.joinToString("")

    private val texts = listOf(
        "",
        "a",
        "AAPS",
        "https://example.invalid/pair?token=client-0123456789abcdef&name=Test",
        "aaps-client-setup:v1;ns=https%3A%2F%2Fnightscout.example.invalid;pin=000000;name=Test%20phone",
        "https://nightscout.example.invalid/api/v3/clients/pair?id=00000000-0000-0000-0000-000000000000&secret=" + "f".repeat(64)
    )

    private companion object {

        const val QUIET = 4
        const val BLACK = -0x1000000
        const val WHITE = -1
        const val URL_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-._~:/?#[]@!\$&'()*+,;=%"
    }
}
