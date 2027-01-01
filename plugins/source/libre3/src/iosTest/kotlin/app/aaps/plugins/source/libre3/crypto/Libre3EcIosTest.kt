package app.aaps.plugins.source.libre3.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Key material Apple must refuse.
 *
 * The JDK host used for the Android unit tests accepts a zero scalar and a point that is not
 * on the curve. A real phone does not, and neither does this port: a key that is not on P-256
 * has to stop the pairing here. These checks run on the simulator, where the Apple provider
 * is the one that answers.
 */
class Libre3EcIosTest {

    @Test
    fun aZeroScalarIsRefused() {
        val error = assertFailsWith<Libre3CryptoException> {
            libre3P256ValidateKeyMaterial(ByteArray(32), generator())
        }
        assertEquals(
            "this key material does not belong to the P-256 curve: the private scalar is outside the group order",
            error.message,
        )
    }

    @Test
    fun aScalarOutsideTheGroupOrderIsRefused() {
        val order = assertFailsWith<Libre3CryptoException> {
            libre3P256ValidateKeyMaterial(bytes(ORDER), generator())
        }
        val past = assertFailsWith<Libre3CryptoException> {
            libre3P256ValidateKeyMaterial(bytes(ORDER_PLUS_ONE), generator())
        }
        assertEquals(order.message, past.message)
        assertEquals(
            "this key material does not belong to the P-256 curve: the private scalar is outside the group order",
            order.message,
        )
    }

    @Test
    fun aPointThatIsNotOnTheCurveIsRefused() {
        val off = generator()
        off[off.size - 1] = (off[off.size - 1].toInt() xor 0x01).toByte()
        val error = assertFailsWith<Libre3CryptoException> {
            libre3P256ValidateKeyMaterial(scalarOne(), off)
        }
        assertEquals(
            "this key material does not belong to the P-256 curve: the sensor point is not on the P-256 curve",
            error.message,
        )
    }

    private fun generator(): ByteArray = bytes(
        "046b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296" +
            "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"
    )

    private fun scalarOne(): ByteArray = ByteArray(32).also { it[31] = 1 }

    private fun bytes(text: String): ByteArray = ByteArray(text.length / 2) {
        text.substring(it * 2, it * 2 + 2).toInt(16).toByte()
    }

    private companion object {
        const val ORDER = "FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551"
        const val ORDER_PLUS_ONE = "FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632552"
    }
}
