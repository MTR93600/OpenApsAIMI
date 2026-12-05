// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.corpus

import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusFixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Layout of the corpus buffer (SPEC_NOTES.md point 18), on SYNTHETIC rows. */
class CorpusEncoderTest {

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int) = u16(b, o) or (u16(b, o + 2) shl 16)

    private val rows = ValueCorpusFixtures.goldenRows

    @Test
    fun headerFieldsAreAtTheirOffsets() {
        val b = CorpusEncoder.encode(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.VALUE, "AIMI", 9, rows)
        assertEquals("AIMICRP1", b.copyOfRange(0, 8).decodeToString())
        assertEquals(1, u16(b, 8))
        assertEquals(64, u16(b, 10))
        assertEquals(1, u16(b, 12))
        assertEquals(2, b[14].toInt())
        assertEquals(1, b[15].toInt())
        assertEquals(28, u16(b, 16))
        assertEquals(152, u16(b, 18))
        assertEquals(3, u32(b, 20))
        assertEquals("AIMI", b.copyOfRange(24, 28).decodeToString())
        assertEquals(List(12) { 0.toByte() }, b.copyOfRange(28, 40).toList())
        assertEquals(9, u32(b, 40))
        assertEquals(List(20) { 0.toByte() }, b.copyOfRange(44, 64).toList())
        assertEquals(64 + 3 * 152, b.size)
    }

    @Test
    fun aCorpusBuiltInPartsIsTheSameBufferAsOneBuiltAtOnce() {
        val sorted = rows.sortedWith(compareBy<CorpusRow>({ it.timestampMs }, { it.rowId }))
        val whole = CorpusEncoder.encode(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.VALUE, "AIMI", 9, rows)
        val parts = listOf(sorted.take(1), emptyList(), sorted.drop(1)).map { CorpusEncoder.encodeRows(CorpusSchema.AIMI_UAM_V1, it) }

        val assembled = CorpusEncoder.assemble(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.VALUE, "AIMI", 9, parts)

        assertEquals(whole.toList(), assembled.toList())
    }

    @Test
    fun aPartThatIsNotAWholeNumberOfRowsIsRefused() {
        assertFailsWith<IllegalArgumentException> {
            CorpusEncoder.assemble(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.VALUE, "AIMI", 0, listOf(ByteArray(5)))
        }
    }

    @Test
    fun changingTheMagicCopyDoesNotChangeTheBuffer() {
        val copy = CorpusFormat.magic()
        copy[0] = 'X'.code.toByte()
        assertEquals("AIMICRP1", CorpusFormat.magic().decodeToString())
        val b = CorpusEncoder.encode(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.VALUE, "AIMI", 3, rows)
        assertEquals("AIMICRP1", b.copyOfRange(0, 8).decodeToString())
    }

    @Test
    fun labelFollowsTheFeatures() {
        val b = CorpusEncoder.encode(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.VALUE, "AIMI", 3, rows)
        val labelOffset = 64 + 16 + 4 * 28
        assertEquals(1.0f.toRawBits(), u32(b, labelOffset))
        assertEquals(0.75f.toRawBits(), u32(b, labelOffset + 4))
    }

    @Test
    fun emptyCorpusIsTheHeaderOnly() {
        val b = CorpusEncoder.encode(CorpusSchema.SMB_CORE_V1, CorpusHeadMode.RESIDUAL, "OPENAPS_SMB", 0, emptyList())
        assertEquals(64, b.size)
        assertEquals(1, b[14].toInt())
        assertEquals(0, b[15].toInt())
        assertEquals(120, u16(b, 18))
    }

    @Test
    fun badHostIdIsRefused() {
        for (host in listOf("", "WAY_TOO_LONG_HOST_ID", "A B", "AIMIé")) {
            assertFailsWith<IllegalArgumentException>(host) {
                CorpusEncoder.encode(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.VALUE, host, 0, emptyList())
            }
        }
    }

    @Test
    fun wrongFeatureCountIsRefused() {
        assertFailsWith<IllegalArgumentException> {
            CorpusEncoder.encode(CorpusSchema.SMB_CORE_V1, CorpusHeadMode.RESIDUAL, "AIMI", 3, rows)
        }
    }
}
