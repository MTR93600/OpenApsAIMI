// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.corpus

import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusBuilder
import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusFixtures
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Cross-language parity of the corpus buffer. The hex below is the output of `corpus::encode` in
 * `rust/aimi-ml/aimi-ml-train` for three SYNTHETIC VALUE rows (also stored as
 * `aimi-ml-train/tests/data/value_corpus_golden.bin`). The Rust test `tests/corpus_golden.rs`
 * reads this file between the two marker lines and checks the same bytes, so the two writers
 * cannot drift apart without a red test on one side.
 *
 * The hex is in the source and not read from a file: commonTest also runs on the iOS simulator,
 * where the repository files are not there.
 */
class CorpusGoldenTest {

    private val goldenHex = listOf(
        // GOLDEN_HEX_BEGIN
        "41494d494352503101004000010002011c0098000300000041494d4900000000",
        "0000000000000000050000000000000000000000000000000000000000000000",
        "0068e5cf8b01000065000000000000000000164300004040000020400000c03f",
        "cdcc0c40000070410000d24200003042cdcc8c3f6666e63f3333f33f00000040",
        "6666064000006041000000000000b44200004042000010416666663f0000c040",
        "0000f042000082430000cd43000048440080bb4400c073450000803f00003442",
        "0000803f0000403f07000000070000000000000001000000e0fbe9cf8b010000",
        "66000000000000000000be42000080bf000000bf000080be0000003f00000000",
        "0000c842000048420000803f0000c03f0000c03f0000c03f0000c03f00004040",
        "0000803f0000b44300004842000020410000403f0000a0400000000000000000",
        "000000000000000000000000000000000000803f0000f0420000a03f00000000",
        "05000000070000000100000001000100c08feecf8b0100006700000000000000",
        "000052430000c0400000a0400000804000000000000002440000dc4200002042",
        "0000603f0000004000000040000000400000004000009041000000000000f041",
        "00002042000000410000a03f0000904000000000000000000000000000000000",
        "0000000000000000000000000000f042000000000000003f0300000008000000",
        "0200000001000000",
        // GOLDEN_HEX_END
    ).joinToString("")

    private fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test
    fun encoderWritesTheGoldenBytesOfTheRustWriter() {
        val bytes = CorpusEncoder.encode(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.VALUE, "AIMI", rowsInTable = 5, rows = ValueCorpusFixtures.goldenRows)
        assertEquals(goldenHex, bytes.toHex())
    }

    @Test
    fun builderFromSamplesGivesTheGoldenBytes() {
        val corpus = ValueCorpusBuilder.build(ValueCorpusFixtures.goldenSamples)
        assertEquals(ValueCorpusFixtures.goldenRows, corpus.rows)
        assertEquals(5, corpus.rowsInTable)
        assertEquals(2, corpus.excludedTotal)
        assertEquals(goldenHex, corpus.encode("AIMI").toHex())
    }

    @Test
    fun rowOrderOfTheInputDoesNotChangeTheBytes() {
        val corpus = ValueCorpusBuilder.build(ValueCorpusFixtures.goldenSamples.reversed())
        assertEquals(goldenHex, corpus.encode("AIMI").toHex())
    }
}
