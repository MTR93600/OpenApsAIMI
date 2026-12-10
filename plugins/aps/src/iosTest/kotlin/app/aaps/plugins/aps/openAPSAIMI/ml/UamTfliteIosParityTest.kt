package app.aaps.plugins.aps.openAPSAIMI.ml

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The TensorFlow Lite C 2.4 library that is still linked into this test program, one thread, no
 * delegate, against the reference words: the Android 2.4.0 arm64-v8a words of [UamTfliteCorpus],
 * and the 8327 lines of `tfliteParity/uam_truth_vectors.txt`. Any differing word fails the test.
 *
 * No app code calls TensorFlow Lite any more: the tick runs the pure function `UamPureModel`, which
 * `UamPureModelTest` and `UamTruthVectorsTest` hold to the same words. This test keeps the library
 * itself as the reference, for as long as the build still links it.
 */
class UamTfliteIosParityTest {

    @Test
    fun theEmbeddedModelIsTheCommittedFile() {
        val bytes = UamTfliteCorpus.modelBytes
        assertEquals(4504, bytes.size)
        assertEquals("TFL3", bytes.copyOfRange(4, 8).decodeToString())
    }

    @Test
    fun linkedRuntimeAgainstTheAndroidInterpreterBits() {
        val version = IosUamTflite.version()
        val model = UamTfliteCorpus.modelBytes
        val mismatches = ArrayList<String>()
        for (index in 0 until UamTfliteCorpus.VECTOR_COUNT) {
            val actual = IosUamTflite.infer(model, UamTfliteCorpus.inputFloats(index)).toRawBits()
            val expected = UamTfliteCorpus.androidBits(index)
            if (!sameFloatBits(actual, expected)) {
                mismatches += "$index android=${floatBitsHex(expected)} ios=${floatBitsHex(actual)} ulp=${ulpDistance(actual, expected)}"
            }
        }
        val report = mismatches.joinToString("\n")
        assertEquals(0, mismatches.size, "version=$version\n$report")
        assertEquals(UamTfliteCorpus.VECTOR_COUNT, 67)
        assertTrue(version.startsWith("2.4"), "TensorFlow Lite C version was `$version`")
    }

    /** The truth file can be made again from the library: every line is what the library gives now. */
    @Test
    fun linkedRuntimeAgainstTheTruthLines() {
        val model = UamTfliteCorpus.modelBytes
        val lines = readTfliteParityFile("uam_truth_vectors.txt").lines().filter { it.isNotBlank() }
        val mismatches = ArrayList<String>()
        lines.forEachIndexed { index, line ->
            val words = line.trim().split(' ')
            val input = FloatArray(IosUamTflite.INPUTS) { Float.fromBits(floatBitsFromHex(words[it])) }
            val expected = floatBitsFromHex(words[IosUamTflite.INPUTS])
            val actual = IosUamTflite.infer(model, input).toRawBits()
            if (!sameFloatBits(actual, expected)) mismatches += "line $index file=${floatBitsHex(expected)} library=${floatBitsHex(actual)}"
        }
        println("TensorFlow Lite C against the truth lines: ${lines.size - mismatches.size} / ${lines.size} exact")
        assertEquals(emptyList(), mismatches.take(20))
        assertEquals(8327, lines.size)
    }
}
