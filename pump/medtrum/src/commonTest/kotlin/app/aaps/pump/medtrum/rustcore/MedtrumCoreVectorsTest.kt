package app.aaps.pump.medtrum.rustcore

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * Locks the bytes of the lowest layer of the Medtrum protocol in a file that the Rust crate
 * `rust/aimi-ml/medtrum-core` reads too. The Rust code is a port of this layer, and this file is
 * the proof that both give the same bytes.
 *
 * The test builds every line again from the real Kotlin code ([MedtrumCoreVectors]) and compares
 * it with the file. A difference means that the Kotlin code changed its bytes: these bytes go to
 * an insulin pump, so find out why before anything else. For a wanted change, write the file
 * again and change the Rust crate in the same commit.
 *
 * To write the file again, run this test on the JVM with the environment variable
 * `MEDTRUM_VECTORS_WRITE=1`. Such a run always fails, so that it can never be taken for a green
 * run. Then run it again without the variable, and run the Rust tests.
 */
class MedtrumCoreVectorsTest {

    @Test
    fun theVectorFileIsWhatTheKotlinCodeGives() {
        val now = MedtrumCoreVectors.fileLines()
        if (writeMedtrumCoreVectorFileIfAsked(now.joinToString("\n", postfix = "\n"))) {
            fail(
                "${MedtrumCoreVectors.WRITE_VARIABLE} is set: ${MedtrumCoreVectors.FILE_PATH} was written again with ${now.size} lines. " +
                    "This run is not a check. Run the test again without the variable."
            )
        }
        val locked = readMedtrumCoreVectorFile().lines().dropLastWhile { it.isEmpty() }

        val counts = MedtrumCoreVectors.countByKind(locked)
        println("Medtrum core vectors: ${counts.values.sum()} case lines compared, $counts")
        // The file must be the full one: a file cut short and a generator cut short would still agree.
        assertEquals(EXPECTED_COUNTS, counts, "the number of case lines of each kind in the file")

        for (index in 0 until minOf(now.size, locked.size)) {
            if (now[index] != locked[index]) {
                fail("Line ${index + 1} of ${MedtrumCoreVectors.FILE_PATH} is not what the Kotlin code gives.\nfile: ${locked[index]}\nnow:  ${now[index]}")
            }
        }
        assertEquals(now.size, locked.size, "the number of lines of ${MedtrumCoreVectors.FILE_PATH}")
    }

    private companion object {

        /** The same numbers are in `rust/aimi-ml/medtrum-core/tests/vectors.rs`. */
        val EXPECTED_COUNTS = mapOf(
            "crc8" to 515,
            "keygen" to 433,
            "decrypt" to 433,
            "write" to 190,
            "read good" to 56,
            "read signed_size" to 5,
            "read bad_crc" to 36,
            "read wrong_order" to 17,
            "read truncated" to 26,
            "read extra" to 9,
            "read index_wrap" to 4,
        )
    }
}
