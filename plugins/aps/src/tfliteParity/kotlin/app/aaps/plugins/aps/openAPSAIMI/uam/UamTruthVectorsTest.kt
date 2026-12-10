package app.aaps.plugins.aps.openAPSAIMI.uam

import app.aaps.plugins.aps.openAPSAIMI.ml.floatBitsFromHex
import app.aaps.plugins.aps.openAPSAIMI.ml.floatBitsHex
import app.aaps.plugins.aps.openAPSAIMI.ml.readTfliteParityFile
import app.aaps.plugins.aps.openAPSAIMI.ml.ulpDistance
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The pure Kotlin UAM model must give the TensorFlow Lite bits for every line of
 * `src/tfliteParity/uam_truth_vectors.txt`.
 *
 * The file has 8327 lines and no header. One line is 19 words of 8 hex digits with one space
 * between them: the raw bits of the 18 float32 inputs, then the raw bits of the float32 output.
 * The inputs are synthetic (a seeded generator and fixed grids, no user data): 4000 in the ranges
 * the tick gives, 2000 over wide ranges, 96 on a grid, 41 at the limits, 2040 next to the zero of
 * each hidden unit and 150 with a positive last unit. The outputs were made on 2026-12-09 by the
 * TensorFlow Lite 2.4.0 library built for the arm64 iOS simulator, with `modelUAM.tflite`. The
 * scripts that built that library were removed from the repository on 2026-12-10, with the rest of
 * the TensorFlow Lite build wiring; they are in the git history (`build-uam24-sim-arm64.sh`).
 *
 * The Rust crate `aimi-uam` reads the same file in its test `vectors.rs`.
 */
class UamTruthVectorsTest {

    @Test
    fun everyTruthLineMatchesByBits() {
        val lines = readTfliteParityFile("uam_truth_vectors.txt").lines().filter { it.isNotBlank() }
        val differences = mutableListOf<String>()
        lines.forEachIndexed { index, line ->
            val words = line.trim().split(' ')
            assertEquals(UamPureModel.INPUTS + 1, words.size, "line $index")
            val input = FloatArray(UamPureModel.INPUTS) { Float.fromBits(floatBitsFromHex(words[it])) }
            val expected = floatBitsFromHex(words[UamPureModel.INPUTS])
            val actual = UamPureModel.predict(input).toRawBits()
            if (actual != expected) {
                differences += "line $index got ${floatBitsHex(actual)} expected ${floatBitsHex(expected)} ulp ${ulpDistance(actual, expected)}"
            }
        }
        println("UAM truth vectors: ${lines.size - differences.size} / ${lines.size} exact")
        assertEquals(emptyList(), differences.take(20))
        assertEquals(LINES, lines.size)
    }

    private companion object {

        const val LINES = 8327
    }
}
