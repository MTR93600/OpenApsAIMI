package app.aaps.plugins.sync.nsclientV3.clientcontrol.compose

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The QR code the iOS master shows when it adds a client. It comes from the pure Kotlin encoder, so this test needs
 * no Core Image and no picture. That ZXing reads these codes back is checked on the JVM (`QrCodeEncoderZxingTest`).
 */
class QrCodeIosTest {

    @Test
    fun `the iOS code is the one of the Kotlin encoder`() {
        val text = "https://example.invalid/pair?token=client-0123456789abcdef&name=Test"
        val modules = assertNotNull(qrModules(text))
        val expected = assertNotNull(QrCodeEncoder.encode(text))

        assertEquals(expected.size, modules.size)
        for (y in 0 until modules.size) for (x in 0 until modules.size) assertEquals(expected[x, y], modules[x, y], "square $x $y")
    }

    @Test
    fun `a text too long for any QR code gives no code`() {
        assertNull(qrModules("a".repeat(3000)))
    }
}
