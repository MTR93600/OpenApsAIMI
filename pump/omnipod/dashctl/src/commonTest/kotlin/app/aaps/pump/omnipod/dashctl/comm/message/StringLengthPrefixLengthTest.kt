package app.aaps.pump.omnipod.dashctl.comm.message

import app.aaps.pump.omnipod.dashctl.comm.exceptions.MessageIOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Q4 (owner decision 2026-12-02): [StringLengthPrefixEncoding.parseKeys] reads the 2-byte length as
 * `(b0 shl 8) or b1`, as milos/o5 does, for every pod type. These tests moved here from the step 1
 * copy of the parser in `:pump:omnipod:o5ctl`, which is gone.
 */
class StringLengthPrefixLengthTest {

    @Test
    fun aValueOf300BytesIsReadWithItsFullLength() {
        val value = ByteArray(300) { it.toByte() }
        // "SPS2=" then 01 2C (300), written by hand, not by formatKeys.
        val payload = "SPS2=".encodeToByteArray() + byteArrayOf(0x01, 0x2C) + value

        val read = StringLengthPrefixEncoding.parseKeys(arrayOf("SPS2="), payload)[0]

        assertEquals(300, read.size)
        assertContentEquals(value, read)
    }

    @Test
    fun twoKeysWithLongValuesAreReadInOrder() {
        val first = ByteArray(256) { 0x11 }
        val second = ByteArray(700) { 0x22 }
        val payload = StringLengthPrefixEncoding.formatKeys(arrayOf("SP1=", ",SP2="), arrayOf(first, second))

        val read = StringLengthPrefixEncoding.parseKeys(arrayOf("SP1=", ",SP2="), payload)

        assertContentEquals(first, read[0])
        assertContentEquals(second, read[1])
    }

    /**
     * Dash bytes unchanged: below 256 the first length byte is 0, so the old Android formula
     * `(b0 shl 1) or b1` gives the same length, and every Dash message reads as before.
     */
    @Test
    fun belowTheLengthOf256ItReadsTheSameAsTheOldDashFormula() {
        for (size in listOf(0, 1, 5, 80, 127, 128, 255)) {
            val value = ByteArray(size) { it.toByte() }
            val payload = "S0.0=".encodeToByteArray() + byteArrayOf((size shr 8).toByte(), size.toByte()) + value
            val oldDashLength = ((payload[5].toInt() and 0xff) shl 1) or (payload[6].toInt() and 0xff)
            assertEquals(size, oldDashLength)

            assertContentEquals(value, StringLengthPrefixEncoding.parseKeys(arrayOf("S0.0="), payload)[0])
        }
    }

    @Test
    fun theLastKeyMayHaveNoValue() {
        val read = StringLengthPrefixEncoding.parseKeys(arrayOf("SP0,GP0"), "SP0,GP0".encodeToByteArray())

        assertEquals(0, read[0].size)
    }

    @Test
    fun aWrongKeyThrowsMessageIoException() {
        val payload = StringLengthPrefixEncoding.formatKeys(arrayOf("SPS1="), arrayOf(byteArrayOf(1, 2)))

        val exception = assertFailsWith<MessageIOException> {
            StringLengthPrefixEncoding.parseKeys(arrayOf("SPS0="), payload)
        }
        assertEquals("Key not found: SPS0= in 535053313d00020102", exception.message)
    }
}
