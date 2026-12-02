package app.aaps.pump.omnipod.o5ctl.crypto

import app.aaps.pump.omnipod.o5ctl.util.hexBytes
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * [P256Codec]: the DER rules that upstream gets from `java.math.BigInteger`, written on bytes.
 * The JVM test `JvmP256OracleTest` also checks them against `BigInteger` on random values.
 */
class P256CodecTest {

    private val r32 = "c0bd139c988dbdccc4b272ba62281430a9d855ae1315f29665de9520d6220344"
    private val s32 = "00cfc92522f2d0b57283593c095048ce6a58c5541c97df2bbcce2acd10c99ebc"

    @Test
    fun rawToDerAddsAZeroForATopBit() {
        val der = P256Codec.rawSignatureToDer((r32 + s32).hexBytes())
        // r: 33 bytes (00 + r). s: its leading 00 is dropped, but cf has its top bit set, so one 00
        // is put back: 32 bytes.
        assertEquals("3045" + "022100" + r32 + "0220" + s32, der.toO5Hex())
    }

    @Test
    fun rawToDerDropsLeadingZeros() {
        val raw = ("0000" + "7f".repeat(30) + "00".repeat(31) + "01").hexBytes()
        assertEquals("3023" + "021e" + "7f".repeat(30) + "020101", P256Codec.rawSignatureToDer(raw).toO5Hex())
    }

    @Test
    fun rawToDerOfZeroIsTheSingleByteZero() {
        val der = P256Codec.rawSignatureToDer(ByteArray(64))
        assertEquals("3006020100020100", der.toO5Hex())
    }

    @Test
    fun rawToDerOfSmallValues() {
        val raw = ByteArray(64).also { it[31] = 0x7f; it[63] = 0x80.toByte() }
        assertEquals("30070201" + "7f" + "020200" + "80", P256Codec.rawSignatureToDer(raw).toO5Hex())
    }

    @Test
    fun rawToDerRefusesAWrongSize() {
        assertFailsWith<IllegalArgumentException> { P256Codec.rawSignatureToDer(ByteArray(63)) }
    }

    @Test
    fun derToRawRoundTrip() {
        val raw = (r32 + s32).hexBytes()
        assertContentEquals(raw, P256Codec.derSignatureToRaw(P256Codec.rawSignatureToDer(raw)))
        assertContentEquals(raw, P256Codec.canonicalDerSignatureToRawOrNull(P256Codec.rawSignatureToDer(raw)))
    }

    @Test
    fun derToRawPadsAShortValue() {
        // r of 31 bytes and s of 1 byte.
        val der = "3024" + "021f" + "11".repeat(31) + "020105"
        val raw = P256Codec.derSignatureToRaw(der.hexBytes())
        assertEquals("00" + "11".repeat(31) + "00".repeat(31) + "05", raw.toO5Hex())
    }

    @Test
    fun derToRawReadsALongFormLength() {
        // Same signature with a non-minimal long-form length (81 45) for the sequence.
        val der = "308145" + "022100" + r32 + "0220" + "7f".repeat(32)
        val raw = P256Codec.derSignatureToRaw(der.hexBytes())
        assertEquals(r32 + "7f".repeat(32), raw.toO5Hex())
        assertNull(P256Codec.canonicalDerSignatureToRawOrNull(der.hexBytes()), "a long-form length below 128 is not canonical")
    }

    @Test
    fun derToRawKeepsUpstreamBigIntegerRulesForNegativeAndPaddedIntegers() {
        val one = "00".repeat(31) + "01"
        // INTEGER 80 is -128 for BigInteger: toByteArray() is 80, and upstream pads it with zeros.
        assertEquals("00".repeat(31) + "80" + one, P256Codec.derSignatureToRaw("3006020180020101".hexBytes()).toO5Hex())
        // INTEGER ff 80 is -128 too: BigInteger drops the redundant ff.
        assertEquals("00".repeat(31) + "80" + one, P256Codec.derSignatureToRaw("30070202ff80020101".hexBytes()).toO5Hex())
        // INTEGER 00 00 7f is 127: BigInteger drops the redundant zeros.
        assertEquals("00".repeat(31) + "7f" + one, P256Codec.derSignatureToRaw("3008020300007f020101".hexBytes()).toO5Hex())
    }

    @Test
    fun minimalTwosComplementMatchesBigInteger() {
        assertEquals("80", P256Codec.minimalTwosComplement("ff80".hexBytes()).toO5Hex())
        assertEquals("ff7f", P256Codec.minimalTwosComplement("ffff7f".hexBytes()).toO5Hex())
        assertEquals("7f", P256Codec.minimalTwosComplement("00007f".hexBytes()).toO5Hex())
        assertEquals("0080", P256Codec.minimalTwosComplement("000080".hexBytes()).toO5Hex())
        assertEquals("00", P256Codec.minimalTwosComplement("0000".hexBytes()).toO5Hex())
        assertEquals("ff", P256Codec.minimalTwosComplement("ffff".hexBytes()).toO5Hex())
        assertFailsWith<NumberFormatException> { P256Codec.minimalTwosComplement(ByteArray(0)) }
    }

    @Test
    fun derToRawThrowsForMalformedInput() {
        assertFailsWith<IllegalArgumentException> { P256Codec.derSignatureToRaw(ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { P256Codec.derSignatureToRaw("3106020100020100".hexBytes()) }
        assertFailsWith<IllegalArgumentException> { P256Codec.derSignatureToRaw("3006030100020100".hexBytes()) }
        assertFailsWith<IllegalArgumentException> { P256Codec.derSignatureToRaw("3085".hexBytes()) }
        assertFailsWith<IndexOutOfBoundsException> { P256Codec.derSignatureToRaw("30060205".hexBytes()) }
        assertFailsWith<NumberFormatException> { P256Codec.derSignatureToRaw("3004020002 00".replace(" ", "").hexBytes()) }
        assertFailsWith<IllegalStateException> { P256Codec.derSignatureToRaw(("3027" + "0222" + "01".repeat(34) + "020101").hexBytes()) }
    }

    @Test
    fun canonicalDecodeRefusesWhatStrictDerRefuses() {
        val good = P256Codec.rawSignatureToDer((r32 + s32).hexBytes())
        assertContentEquals((r32 + s32).hexBytes(), P256Codec.canonicalDerSignatureToRawOrNull(good))
        assertNull(P256Codec.canonicalDerSignatureToRawOrNull(good + byteArrayOf(0)), "data after the sequence")
        assertNull(P256Codec.canonicalDerSignatureToRawOrNull(("3044" + "0220" + r32 + "0220" + "7f".repeat(32)).hexBytes()), "negative r")
        assertNull(P256Codec.canonicalDerSignatureToRawOrNull("300702020005020101".hexBytes()), "redundant leading zero")
        assertNull(P256Codec.canonicalDerSignatureToRawOrNull((r32 + s32).hexBytes()), "a raw signature is not DER")
        assertNull(P256Codec.canonicalDerSignatureToRawOrNull(ByteArray(0)))
    }

    @Test
    fun derLengthEncoding() {
        assertEquals("7f", P256Codec.encodeDerLength(127).toO5Hex())
        assertEquals("8180", P256Codec.encodeDerLength(128).toO5Hex())
        assertEquals("820100", P256Codec.encodeDerLength(256).toO5Hex())
        assertEquals(Pair(256, 3), P256Codec.readDerLength("820100".hexBytes(), 0))
        assertEquals(Pair(5, 1), P256Codec.readDerLength("05".hexBytes(), 0))
        assertFailsWith<IllegalArgumentException> { P256Codec.readDerLength("80".hexBytes(), 0) }
    }

    @Test
    fun uncompressedConversionRefusesWrongInput() {
        assertFailsWith<IllegalArgumentException> { P256Codec.rawFromUncompressed(ByteArray(65)) }
        assertFailsWith<IllegalArgumentException> { P256Codec.rawFromUncompressed(ByteArray(64)) }
        assertFailsWith<IllegalArgumentException> { P256Codec.uncompressedFromRaw(ByteArray(65)) }
    }
}
