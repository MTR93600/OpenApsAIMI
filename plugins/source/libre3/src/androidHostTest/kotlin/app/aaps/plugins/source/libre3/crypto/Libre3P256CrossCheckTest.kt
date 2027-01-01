package app.aaps.plugins.source.libre3.crypto

import com.google.common.truth.Truth.assertWithMessage
import kotlin.random.Random
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * The shared multiply against the Android `BigInteger` one, on the same bytes.
 *
 * The known answers in `Libre3P256MathTest` are fixed vectors. This one draws scalar windows
 * and asks both implementations. A mismatch here is a byte the first pairing would get wrong
 * on one platform and not the other. The seed is fixed so a failure can be run again.
 */
class Libre3P256CrossCheckTest {

    private val generator = bytes(
        "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296" +
            "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"
    )

    @Test
    fun `two thousand seeded windows match the BigInteger multiply`() {
        val random = Random(0x50323536L)
        repeat(2000) { index ->
            val scalar = ByteArray(70).also { random.nextBytes(it) }
            assertSameProduct(scalar, generator, "window $index")
        }
    }

    @Test
    fun `the edge windows match the BigInteger multiply`() {
        assertSameProduct(windowFromBigEndian("01"), generator, "scalar 1")
        assertSameProduct(windowFromBigEndian("02"), generator, "scalar 2")
        assertSameProduct(windowFromBigEndian(ORDER_MINUS_ONE), generator, "n-1")
        assertSameProduct(windowFromBigEndian(ORDER_PLUS_ONE), generator, "n+1")
        val twoTo559 = ByteArray(70).also { it[69] = 0x80.toByte() }
        assertSameProduct(twoTo559, generator, "2^559")
        assertSameProduct(ByteArray(70) { 0xFF.toByte() }, generator, "seventy 0xFF")

        val responder = bytes(
            "D12DFB5289C8D4F81208B70270398C342296970A0BCCB74C736FC7554494BF63" +
                "56FBF3CA366CC23E8157854C13C58D6AAC23F046ADA30F8353E74F33039872AB"
        )
        val initiator = windowFromBigEndian("C88F01F510D9AC3F70A292DAA2316DE544E9AAB8AFE84049C62A9C57862D1433")
        assertSameProduct(initiator, responder, "rfc 5903 i times responder point")
        assertSameProduct(windowFromBigEndian("02"), responder, "double of a non generator")

        val published = bytes(
            "3b588dd68f20da5f883993332cabcda6576645712cdd039d0a8195f4b1c0b52e" +
                "0000000000000000000000000000000000000000000000000000000000000000000000000000"
        )
        assertSameProduct(published + byteArrayOf(0x5A), generator + byteArrayOf(0x5A), "bytes past the window")
    }

    @Test
    fun `the refusals match the BigInteger multiply`() {
        assertSameRefusal(ByteArray(70), generator, "zero scalar")
        assertSameRefusal(windowFromBigEndian(ORDER), generator, "scalar n")
        val off = generator.copyOf()
        off[63] = (off[63].toInt() xor 0x01).toByte()
        assertSameRefusal(windowFromBigEndian("01"), off, "point off the curve")
        assertSameRefusal(ByteArray(69), generator, "short scalar")
        assertSameRefusal(windowFromBigEndian("01"), ByteArray(63), "short point")
    }

    private fun assertSameProduct(scalar: ByteArray, point: ByteArray, label: String) {
        val shared = Libre3P256Math.scalarMultiply(scalar, point)
        val android = libre3P256ScalarMultiply(scalar, point)
        assertWithMessage(label).that(hex(shared.x70)).isEqualTo(hex(android.x70))
        assertWithMessage(label).that(hex(shared.y70)).isEqualTo(hex(android.y70))
    }

    private fun assertSameRefusal(scalar: ByteArray, point: ByteArray, label: String) {
        val shared = assertThrows<Libre3CryptoException> { Libre3P256Math.scalarMultiply(scalar, point) }
        val android = assertThrows<Libre3CryptoException> { libre3P256ScalarMultiply(scalar, point) }
        assertWithMessage(label).that(shared.message).isEqualTo(android.message)
    }

    private fun bytes(hex: String): ByteArray = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun windowFromBigEndian(hex: String): ByteArray {
        val magnitude = bytes(hex)
        val out = ByteArray(70)
        for (i in magnitude.indices) {
            out[i] = magnitude[magnitude.size - 1 - i]
        }
        return out
    }

    private fun hex(data: ByteArray): String = data.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private companion object {
        const val ORDER = "FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551"
        const val ORDER_MINUS_ONE = "FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632550"
        const val ORDER_PLUS_ONE = "FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632552"
    }
}
