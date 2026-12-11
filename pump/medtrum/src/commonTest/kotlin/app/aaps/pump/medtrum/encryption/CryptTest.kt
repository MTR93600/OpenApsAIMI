package app.aaps.pump.medtrum.encryption

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Ported from the Android driver (pump/medtrum). Truth assertions replaced by kotlin.test.
 * These are safety-critical crypto vectors — the key derivation must be bit-identical.
 *
 * The serial number is made up: it is the number that decodes to 126123456, a made-up device number
 * in the range of the model MD0201. The expected values are what this code gives for it.
 */
class CryptTest {

    @Test
    fun givenSNExpectKey() {
        val crypt = Crypt()

        val input = 3776946696
        val expected = 3685974198L
        val output: Long = crypt.keyGen(input)
        assertEquals(expected, output)
    }

    @Test
    fun givenSNExpectReal() {
        val crypt = Crypt()

        val input = 3776946696
        val expected = 126123456L
        val output: Long = crypt.simpleDecrypt(input)
        assertEquals(expected, output)
    }
}
