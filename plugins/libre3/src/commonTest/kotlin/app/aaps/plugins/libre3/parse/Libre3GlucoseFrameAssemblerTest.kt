package app.aaps.plugins.libre3.parse

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A glucose message arrives in two pieces and must be joined before it is checked. */
class Libre3GlucoseFrameAssemblerTest {

    private val assembler = Libre3GlucoseFrameAssembler()

    @Test
    fun `a first piece of fifteen bytes is held back`() {
        val result = assembler.feed(ByteArray(15), isGlucoseChannel = true)

        assertNull(result)
        assertTrue(assembler.isWaitingForSecondPiece)
    }

    @Test
    fun theTwoPiecesComeOutJoinedInTheOrderTheyArrived() {
        val first = ByteArray(15) { it.toByte() }
        val second = ByteArray(20) { (it + 15).toByte() }

        assembler.feed(first, isGlucoseChannel = true)
        val joined = assembler.feed(second, isGlucoseChannel = true)

        assertEquals(35, joined!!.size)
        assertContentEquals(first + second, joined)
        assertFalse(assembler.isWaitingForSecondPiece)
    }

    @Test
    fun `a message from another channel is never held back`() {
        val whole = ByteArray(15) { it.toByte() }

        val result = assembler.feed(whole, isGlucoseChannel = false)

        assertContentEquals(whole, result)
        assertFalse(assembler.isWaitingForSecondPiece)
    }

    @Test
    fun `a glucose message that already arrived whole is passed straight through`() {
        val whole = ByteArray(35) { it.toByte() }

        val result = assembler.feed(whole, isGlucoseChannel = true)

        assertContentEquals(whole, result)
    }

    @Test
    fun `a piece left over from a dropped link is thrown away`() {
        assembler.feed(ByteArray(15) { 0x11 }, isGlucoseChannel = true)

        assembler.reset()

        // Without the reset, this piece would be glued to a piece from the old session and the
        // joined message would be nonsense that still had to be checked.
        assertFalse(assembler.isWaitingForSecondPiece)
        val next = ByteArray(20) { 0x22 }
        assertContentEquals(next, assembler.feed(next, isGlucoseChannel = true))
    }

    @Test
    fun `two messages in a row are each joined on their own`() {
        val firstMessage = assembler.feed(ByteArray(15) { 1 }, true).let {
            assembler.feed(ByteArray(20) { 2 }, true)
        }
        val secondMessage = assembler.feed(ByteArray(15) { 3 }, true).let {
            assembler.feed(ByteArray(20) { 4 }, true)
        }

        assertEquals(35, firstMessage!!.size)
        assertEquals(35, secondMessage!!.size)
        assertEquals(3.toByte(), secondMessage[0])
    }
}
