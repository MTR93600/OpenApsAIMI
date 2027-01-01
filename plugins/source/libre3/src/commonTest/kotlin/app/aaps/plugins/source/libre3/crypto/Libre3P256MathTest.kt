package app.aaps.plugins.source.libre3.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Known answers for the shared P-256 multiply.
 *
 * The first vector is the one `Libre3FirstPairHighSeedTest` publishes for the curve generator.
 * The RFC 5903 vectors are the NIST P-256 `k*G` examples from that RFC, section 8.1. The edge
 * windows are there so a scalar that is not reduced, and the infinity cases, cannot drift.
 */
class Libre3P256MathTest {

    private val generator = bytes(
        "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296" +
            "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"
    )

    /** The seventy byte window from the first pairing test, and the X and Y it must produce. */
    @Test
    fun publishedGeneratorVectorMatchesTheFirstPairingWindow() {
        val scalar = bytes(
            "3b588dd68f20da5f883993332cabcda6576645712cdd039d0a8195f4b1c0b52e" +
                "0000000000000000000000000000000000000000000000000000000000000000000000000000"
        )
        val product = Libre3P256Math.scalarMultiply(scalar, generator)
        assertEquals(
            "a1e69a746868223565f55b036dcb352ac7ad64457d8304d2a015b5ee90942023" +
                "0000000000000000000000000000000000000000000000000000000000000000000000000000",
            product.x70.toLowerHex(),
        )
        assertEquals(
            "3ac85ab9f4754fade9fb79588ec4d48ef3af4d916151ad0477d595de947261ea" +
                "0000000000000000000000000000000000000000000000000000000000000000000000000000",
            product.y70.toLowerHex(),
        )
    }

    /** RFC 5903 section 8.1: initiator scalar `i` times the generator. */
    @Test
    fun rfc5903InitiatorTimesGenerator() {
        val scalar = windowFromBigEndian("C88F01F510D9AC3F70A292DAA2316DE544E9AAB8AFE84049C62A9C57862D1433")
        val product = Libre3P256Math.scalarMultiply(scalar, generator)
        assertEquals(le70("DAD0B65394221CF9B051E1FECA5787D098DFE637FC90B9EF945D0C3772581180"), product.x70.toLowerHex())
        assertEquals(le70("5271A0461CDB8252D61F1C456FA3E59AB1F45B33ACCF5F58389E0577B8990BB3"), product.y70.toLowerHex())
    }

    /** RFC 5903 section 8.1: responder scalar `r` times the generator. */
    @Test
    fun rfc5903ResponderTimesGenerator() {
        val scalar = windowFromBigEndian("C6EF9C5D78AE012A011164ACB397CE2088685D8F06BF9BE0B283AB46476BEE53")
        val product = Libre3P256Math.scalarMultiply(scalar, generator)
        assertEquals(le70("D12DFB5289C8D4F81208B70270398C342296970A0BCCB74C736FC7554494BF63"), product.x70.toLowerHex())
        assertEquals(le70("56FBF3CA366CC23E8157854C13C58D6AAC23F046ADA30F8353E74F33039872AB"), product.y70.toLowerHex())
    }

    /**
     * RFC 5903 section 8.1 again, but the base point is `r*G` rather than the generator.
     * `i` times that point is the Diffie-Hellman common value in the RFC.
     */
    @Test
    fun rfc5903SharedSecretIsInitiatorTimesResponderPoint() {
        val scalar = windowFromBigEndian("C88F01F510D9AC3F70A292DAA2316DE544E9AAB8AFE84049C62A9C57862D1433")
        val responder = bytes(
            "D12DFB5289C8D4F81208B70270398C342296970A0BCCB74C736FC7554494BF63" +
                "56FBF3CA366CC23E8157854C13C58D6AAC23F046ADA30F8353E74F33039872AB"
        )
        val product = Libre3P256Math.scalarMultiply(scalar, responder)
        assertEquals(le70("D6840F6B42F6EDAFD13116E0E12565202FEF8E9ECE7DCE03812464D04B9442DE"), product.x70.toLowerHex())
        assertEquals(le70("522BDE0AF0D8585B8DEF9C183B5AE38F50235206A8674ECB5D98EDB20EB153A2"), product.y70.toLowerHex())
    }

    @Test
    fun scalarOneReturnsThePoint() {
        val product = Libre3P256Math.scalarMultiply(windowFromBigEndian("01"), generator)
        assertEquals(le70("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296"), product.x70.toLowerHex())
        assertEquals(le70("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"), product.y70.toLowerHex())
    }

    /** Scalar 2 is one doubling of the generator. The bytes are the known double of that point. */
    @Test
    fun scalarTwoIsTheDoubleOfTheGenerator() {
        val product = Libre3P256Math.scalarMultiply(windowFromBigEndian("02"), generator)
        assertEquals(le70("7cf27b188d034f7e8a52380304b51ac3c08969e277f21b35a60b48fc47669978"), product.x70.toLowerHex())
        assertEquals(le70("07775510db8ed040293d9ac69f7430dbba7dade63ce982299e04b79d227873d1"), product.y70.toLowerHex())
    }

    /**
     * `n - 1` times the generator is the negative of the generator: same X, and Y replaced by `p - Y`.
     * The following test multiplies by `n`, whose last step adds this point to the generator.
     */
    @Test
    fun scalarOrderMinusOneIsTheNegativeOfTheGenerator() {
        val product = Libre3P256Math.scalarMultiply(windowFromBigEndian(ORDER_MINUS_ONE), generator)
        assertEquals(le70("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296"), product.x70.toLowerHex())
        assertEquals(le70("b01cbd1c01e58065711814b583f061e9d431cca994cea1313449bf97c840ae0a"), product.y70.toLowerHex())
    }

    /** `n * G` is infinity. The last add is `G + (-G)`, which is the case the addition has to catch. */
    @Test
    fun scalarOrderEndsAtInfinity() {
        val error = assertFailsWith<Libre3CryptoException> {
            Libre3P256Math.scalarMultiply(windowFromBigEndian(ORDER), generator)
        }
        assertEquals("the point multiply of the first pairing ended at infinity", error.message)
    }

    @Test
    fun scalarOrderPlusOneReturnsTheGenerator() {
        val product = Libre3P256Math.scalarMultiply(windowFromBigEndian(ORDER_PLUS_ONE), generator)
        assertEquals(le70("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296"), product.x70.toLowerHex())
        assertEquals(le70("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"), product.y70.toLowerHex())
    }

    /** Bit 559 is the top bit of a 70 byte window. A multiply that only kept 32 bytes would see zero. */
    @Test
    fun scalarTwoToThe559() {
        val scalar = ByteArray(70)
        scalar[69] = 0x80.toByte()
        val product = Libre3P256Math.scalarMultiply(scalar, generator)
        assertEquals(le70("200814cf956278add1d6f49296cf6ad76b815218885bf9befe89fea8c3f11583"), product.x70.toLowerHex())
        assertEquals(le70("3a214ce296e287b0baf0242b17351d22cde8c3dc7ab96e0c48125e901680699b"), product.y70.toLowerHex())
    }

    /** Every bit of the seventy byte window set: the scalar is 2^560 - 1, not 2^256 - 1. */
    @Test
    fun scalarOfSeventyFfBytes() {
        val scalar = ByteArray(70) { 0xFF.toByte() }
        val product = Libre3P256Math.scalarMultiply(scalar, generator)
        assertEquals(le70("e9ac354c27ed55fa3c1530fe8bc59e6f5e678d982a20b8e7576ad68a9c732c19"), product.x70.toLowerHex())
        assertEquals(le70("e732f2962352f405d4083f45751a8c31723f69e205d041c2c7a1b1dec7046e8f"), product.y70.toLowerHex())
    }

    @Test
    fun zeroScalarIsRefused() {
        val error = assertFailsWith<Libre3CryptoException> {
            Libre3P256Math.scalarMultiply(ByteArray(70), generator)
        }
        assertEquals("the scalar of the first pairing window is zero", error.message)
    }

    @Test
    fun pointOffTheCurveIsRefused() {
        val off = generator.copyOf()
        off[63] = (off[63].toInt() xor 0x01).toByte()
        val error = assertFailsWith<Libre3CryptoException> {
            Libre3P256Math.scalarMultiply(windowFromBigEndian("01"), off)
        }
        assertEquals("the sensor point is not on the P-256 curve", error.message)
    }

    @Test
    fun scalarShorterThanSeventyBytesIsRefused() {
        val error = assertFailsWith<Libre3CryptoException> {
            Libre3P256Math.scalarMultiply(ByteArray(69), generator)
        }
        assertEquals("the scalar window must be at least 70 bytes, not 69", error.message)
    }

    @Test
    fun pointShorterThanSixtyFourBytesIsRefused() {
        val error = assertFailsWith<Libre3CryptoException> {
            Libre3P256Math.scalarMultiply(windowFromBigEndian("01"), ByteArray(63))
        }
        assertEquals("the sensor point must be at least 64 bytes, not 63", error.message)
    }

    /** Bytes past the first 70 of the scalar, and past the first 64 of the point, are not read. */
    @Test
    fun bytesPastTheWindowAreIgnored() {
        val scalar = bytes(
            "3b588dd68f20da5f883993332cabcda6576645712cdd039d0a8195f4b1c0b52e" +
                "0000000000000000000000000000000000000000000000000000000000000000000000000000"
        ) + byteArrayOf(0xFF.toByte())
        val point = generator + byteArrayOf(0xFF.toByte())
        val product = Libre3P256Math.scalarMultiply(scalar, point)
        assertEquals(
            "a1e69a746868223565f55b036dcb352ac7ad64457d8304d2a015b5ee90942023" +
                "0000000000000000000000000000000000000000000000000000000000000000000000000000",
            product.x70.toLowerHex(),
        )
    }

    private fun bytes(hex: String): ByteArray = hexToBytes(hex)

    private fun hexToBytes(hex: String): ByteArray = ByteArray(hex.length / 2) {
        hex.substring(it * 2, it * 2 + 2).toInt(16).toByte()
    }

    /** Big-endian magnitude, written low byte first into the seventy byte window. */
    private fun windowFromBigEndian(hex: String): ByteArray {
        val magnitude = hexToBytes(hex)
        val out = ByteArray(70)
        for (i in magnitude.indices) {
            out[i] = magnitude[magnitude.size - 1 - i]
        }
        return out
    }

    private fun le70(bigEndianHex: String): String {
        val magnitude = hexToBytes(bigEndianHex)
        val out = ByteArray(70)
        for (i in magnitude.indices) {
            out[i] = magnitude[magnitude.size - 1 - i]
        }
        return out.toLowerHex()
    }

    private fun ByteArray.toLowerHex(): String = joinToString("") {
        val value = it.toInt() and 0xFF
        "0123456789abcdef"[value shr 4].toString() + "0123456789abcdef"[value and 0x0F]
    }

    private companion object {
        const val ORDER = "FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551"
        const val ORDER_MINUS_ONE = "FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632550"
        const val ORDER_PLUS_ONE = "FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632552"
    }
}
