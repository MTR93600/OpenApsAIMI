package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.pump.omnipod.dashctl.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.dashctl.comm.message.StringLengthPrefixEncoding
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [O5StringLengthPrefixEncoding]: the O5 key/value reader with a 2-byte big endian length. */
class O5StringLengthPrefixEncodingTest {

    @Test
    fun aValueOf300BytesIsReadWithItsFullLength() {
        val value = ByteArray(300) { it.toByte() }
        // "SPS2=" then 01 2C (300), written by hand, not by formatKeys.
        val payload = "SPS2=".encodeToByteArray() + byteArrayOf(0x01, 0x2C) + value

        val read = O5StringLengthPrefixEncoding.parseKeys(arrayOf("SPS2="), payload)[0]

        assertEquals(300, read.size)
        assertContentEquals(value, read)
    }

    @Test
    fun twoKeysWithLongValuesAreReadInOrder() {
        val first = ByteArray(256) { 0x11 }
        val second = ByteArray(700) { 0x22 }
        val payload = StringLengthPrefixEncoding.formatKeys(arrayOf("SP1=", ",SP2="), arrayOf(first, second))

        val read = O5StringLengthPrefixEncoding.parseKeys(arrayOf("SP1=", ",SP2="), payload)

        assertContentEquals(first, read[0])
        assertContentEquals(second, read[1])
    }

    @Test
    fun belowTheLengthOf256ItReadsTheSameAsTheDashParser() {
        for (size in listOf(1, 5, 80, 127, 128, 255)) {
            val payload = StringLengthPrefixEncoding.formatKeys(arrayOf("SPS1="), arrayOf(ByteArray(size) { it.toByte() }))
            assertContentEquals(
                StringLengthPrefixEncoding.parseKeys(arrayOf("SPS1="), payload)[0],
                O5StringLengthPrefixEncoding.parseKeys(arrayOf("SPS1="), payload)[0]
            )
        }
    }

    @Test
    fun theLastKeyMayHaveNoValue() {
        val read = O5StringLengthPrefixEncoding.parseKeys(arrayOf("SP0,GP0"), "SP0,GP0".encodeToByteArray())

        assertEquals(0, read[0].size)
    }

    @Test
    fun aWrongKeyThrowsMessageIoException() {
        val payload = StringLengthPrefixEncoding.formatKeys(arrayOf("SPS1="), arrayOf(byteArrayOf(1, 2)))

        val exception = assertFailsWith<MessageIOException> {
            O5StringLengthPrefixEncoding.parseKeys(arrayOf("SPS0="), payload)
        }
        assertEquals("Key not found: SPS0= in 535053313d00020102", exception.message)
    }
}
