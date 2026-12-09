package app.aaps.plugins.aps.openAPSAIMI.uam

import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.aps.openAPSAIMI.AimiUamInference
import app.aaps.plugins.aps.openAPSAIMI.ml.UamTfliteCorpus
import app.aaps.plugins.aps.openAPSAIMI.ml.floatBitsHex
import app.aaps.plugins.aps.openAPSAIMI.ml.sameFloatBits
import app.aaps.plugins.aps.openAPSAIMI.ml.ulpDistance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The pure Kotlin UAM model must give the TensorFlow Lite 2.4.0 arm64 bits for the 67 vectors of
 * [UamTfliteCorpus] (the same words as `tfliteParity/vectors.txt`).
 *
 * This file is in `src/tfliteParity/kotlin`, the home of the corpus. That folder is a part of
 * `jvmTest`, `iosTest` and `androidHostTest`, so the checks run on the JVM and on the iOS simulator.
 */
class UamPureModelTest {

    private object StubText : TextResolver {

        override fun gs(ref: TextRef): String = "text"
        override fun gs(ref: TextRef, vararg args: Any?): String = "text"
        override fun gsNotLocalised(ref: TextRef): String = "text"
    }

    @Test
    fun the67TfliteVectorsMatchByBits() {
        val differences = mutableListOf<String>()
        for (index in 0 until UamTfliteCorpus.VECTOR_COUNT) {
            val actual = UamPureModel.predict(UamTfliteCorpus.inputFloats(index)).toRawBits()
            val expected = UamTfliteCorpus.androidBits(index)
            if (!sameFloatBits(actual, expected)) {
                differences += "vector $index got ${floatBitsHex(actual)} expected ${floatBitsHex(expected)} ulp ${ulpDistance(actual, expected)}"
            }
        }
        assertEquals(emptyList(), differences)
        assertEquals(67, UamTfliteCorpus.VECTOR_COUNT)
    }

    @Test
    fun allZeroInputGivesTheKnownWord() {
        val actual = UamPureModel.predict(FloatArray(UamPureModel.INPUTS)).toRawBits()
        assertEquals("3f9eea89", floatBitsHex(actual))
    }

    /** Every table of the model is a run of bytes of the shipped model file, in the same order. */
    @Test
    fun everyWeightTableIsInTheModelFile() {
        val model = UamTfliteCorpus.modelBytes
        val tables = mapOf(
            "NORM_SUB" to UamPureModel.NORM_SUB,
            "NORM_MUL" to UamPureModel.NORM_MUL,
            "W1" to UamPureModel.W1,
            "B1" to UamPureModel.B1,
            "W2" to UamPureModel.W2,
            "B2" to UamPureModel.B2,
            "W3" to UamPureModel.W3,
            "B3" to UamPureModel.B3,
            "W4" to UamPureModel.W4,
            "B4" to UamPureModel.B4,
            "PRELU_ALPHA" to floatArrayOf(UamPureModel.PRELU_ALPHA),
        )
        assertEquals(18 + 18 + 162 + 9 + 45 + 5 + 10 + 2 + 2 + 1 + 1, tables.values.sumOf { it.size })
        val missing = tables.filterValues { table -> !holds(model, littleEndianBytes(table)) }.keys
        assertEquals(emptySet(), missing)
    }

    /**
     * Cases where `(a * b + c in Double).toFloat()` rounds two times and is wrong by one bit, and
     * four plain cases. The expected words come from an exact fused multiply-add (whole-number
     * fractions, one rounding).
     */
    @Test
    fun fusedMultiplyAddRoundsOnce() {
        var simpleWayWrong = 0
        FMA_CASES.forEach { case ->
            val a = Float.fromBits(case[0])
            val b = Float.fromBits(case[1])
            val c = Float.fromBits(case[2])
            assertEquals(floatBitsHex(case[3]), floatBitsHex(UamPureModel.fusedMultiplyAdd(a, b, c).toRawBits()))
            if ((a.toDouble() * b.toDouble() + c.toDouble()).toFloat().toRawBits() != case[3]) simpleWayWrong += 1
        }
        assertEquals(12, simpleWayWrong, "the cases do not tell a real fused multiply-add from the simple way")
    }

    /**
     * 2000 inputs in the ranges the tick really gives (glucose 39 to 401, steps up to 12000, ...),
     * folded into one word. The 67 TensorFlow Lite vectors only hold values from -2 to 2. This word
     * is not a TensorFlow Lite result: it holds that this code, the Rust crate `aimi-uam` (the same
     * test there) and an exact reference give the same bits on such inputs.
     */
    @Test
    fun realisticInputsGiveTheSameWordAsTheRustCrate() {
        var state = REALISTIC_SEED
        var folded = 0
        repeat(REALISTIC_ROWS) {
            val input = FloatArray(UamPureModel.INPUTS) { feature ->
                state = state * 1664525 + 1013904223
                val (modulus, offset, divisor) = REALISTIC_RANGES[feature]
                ((state ushr 8) % modulus + offset).toFloat() / divisor.toFloat()
            }
            folded = folded.rotateLeft(5) xor UamPureModel.predict(input).toRawBits()
        }
        assertEquals(REALISTIC_WORD, floatBitsHex(folded))
    }

    @Test
    fun thePredictorGivesTheDoseOfTheAndroidInterpreterOnEveryVector() {
        val differences = mutableListOf<String>()
        for (index in 0 until UamTfliteCorpus.VECTOR_COUNT) {
            val expected = AimiUamInference.doseFromRaw(Float.fromBits(UamTfliteCorpus.androidBits(index)))
            val actual = UamPurePredictor.predict(UamTfliteCorpus.inputFloats(index), StringBuilder(), StubText)
            if (actual != expected) differences += "vector $index android=$expected pure=$actual"
        }
        assertEquals(emptyList(), differences)
    }

    @Test
    fun thePredictorReplacesANonFiniteInputByZero() {
        val withNaN = FloatArray(UamPureModel.INPUTS).also {
            it[2] = Float.NaN
            it[5] = Float.NEGATIVE_INFINITY
        }
        val reason = StringBuilder()
        val expected = AimiUamInference.doseFromRaw(UamPureModel.predict(FloatArray(UamPureModel.INPUTS)))

        assertEquals(expected, UamPurePredictor.predict(withNaN, reason, StubText))
        // One line for the replaced inputs, one for the dose.
        assertEquals("text\ntext\n", reason.toString())
    }

    @Test
    fun thePredictorGivesNoSmbForAWrongNumberOfInputs() {
        assertEquals(0f, UamPurePredictor.predict(FloatArray(3), null, StubText))
        assertTrue(UamPurePredictor.isModelPresent())
    }

    private fun littleEndianBytes(table: FloatArray): ByteArray {
        val bytes = ByteArray(table.size * 4)
        table.forEachIndexed { index, value ->
            val bits = value.toRawBits()
            for (byte in 0 until 4) bytes[index * 4 + byte] = (bits ushr (8 * byte)).toByte()
        }
        return bytes
    }

    private fun holds(all: ByteArray, part: ByteArray): Boolean =
        (0..all.size - part.size).any { start -> part.indices.all { all[start + it] == part[it] } }

    private companion object {

        const val REALISTIC_ROWS = 2000
        const val REALISTIC_SEED = 20261209
        const val REALISTIC_WORD = "f64921c8"

        /**
         * For each feature: modulus, offset, divisor. The value is `(r % modulus + offset) / divisor`
         * with `r` the top 24 bits of the next state of the generator. Whole numbers and one float
         * division, so every language makes the same float.
         */
        val REALISTIC_RANGES: List<Triple<Int, Int, Int>> = listOf(
            Triple(24, 0, 1), // hour of the day
            Triple(2, 0, 1), // weekend
            Triple(363, 39, 1), // glucose, mg/dL
            Triple(91, 70, 1), // target, mg/dL
            Triple(1700, -200, 100), // insulin on board, U
            Triple(700, -300, 10), // delta
            Triple(550, -250, 10), // short average delta
            Triple(450, -200, 10), // long average delta
            Triple(380, 20, 100), // TDD per hour, 7 days
            Triple(380, 20, 100), // TDD per hour, 2 days
            Triple(380, 20, 100), // TDD per hour, today
            Triple(380, 20, 100), // TDD per hour, 24 hours
            Triple(601, 0, 1), // steps, 5 minutes
            Triple(1201, 0, 1), // steps, 10 minutes
            Triple(1801, 0, 1), // steps, 15 minutes
            Triple(3001, 0, 1), // steps, 30 minutes
            Triple(6001, 0, 1), // steps, 60 minutes
            Triple(12001, 0, 1), // steps, 180 minutes
        )

        /** a, b, c, expected: float32 bits. The first 12 are double rounding cases. */
        val FMA_CASES: List<IntArray> = listOf(
            intArrayOf(0x3fb92800, 0x3f8fd800, 0x9e000000.toInt(), 0x3fd01323),
            intArrayOf(0x3f93d800, 0x3fd05800, 0x18000000, 0x3ff0a4a5),
            intArrayOf(0x3fc72800, 0x3fa30800, 0x16800000, 0x3ffda963),
            intArrayOf(0xbf953800.toInt(), 0x3fad1800, 0x97000000.toInt(), 0xbfc9c9ab.toInt()),
            intArrayOf(0xbf8d7800.toInt(), 0x3f9a3800, 0x99000000.toInt(), 0xbfaa7245.toInt()),
            intArrayOf(0xbf95f800.toInt(), 0x3fa4e800, 0x16000000, 0xbfc13591.toInt()),
            intArrayOf(0x3f974800, 0x3fc2d800, 0x9c000000.toInt(), 0x3fe64869),
            intArrayOf(0xbfb87800.toInt(), 0x3f9a2800, 0x1e800000, 0xbfde2a05.toInt()),
            intArrayOf(0x3fd51800, 0x3f963800, 0x1b800000, 0x3ffa155b),
            intArrayOf(0xbfcd8800.toInt(), 0x3f9f5800, 0x1f800000, 0xbfffdc3d.toInt()),
            intArrayOf(0x3f84a800, 0x3fe26800, 0x19800000, 0x3feaa469),
            intArrayOf(0x3f82f800, 0x3fd6d800, 0x18000000, 0x3fdbd3a3),
            intArrayOf(0x00000000, 0x00000000, 0x00000000, 0x00000000),
            intArrayOf(0x3fc00000, 0x40000000, 0xc0400000.toInt(), 0x00000000),
            intArrayOf(0x3f800001, 0x3f800001, 0xbf800000.toInt(), 0x34800000),
            intArrayOf(0x3dcccccd, 0x3e4ccccd, 0x3e99999a, 0x3ea3d70b),
        )
    }
}
