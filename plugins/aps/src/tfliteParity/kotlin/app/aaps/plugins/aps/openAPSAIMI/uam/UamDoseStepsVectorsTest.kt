package app.aaps.plugins.aps.openAPSAIMI.uam

import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.AimiUamHandler
import app.aaps.plugins.aps.openAPSAIMI.AimiUamInference
import app.aaps.plugins.aps.openAPSAIMI.ml.readTfliteParityFile
import app.aaps.plugins.aps.openAPSAIMI.ml.writeTfliteParityFileIfAsked
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Locks what the Kotlin code gives between the inputs of the UAM model and the dose, in the file
 * `src/tfliteParity/uam_dose_steps.txt` that the Rust crate `aimi-uam` reads too, also for inputs
 * that are far from real life, infinite or not a number.
 *
 * What these tests show about such inputs (see "Inputs far from real life" in `UamPureModel`):
 * - The model has no upper limit. A finite input far outside real life gives a raw output of
 *   thousands of units. A raw output above 30 U (`AimiUamInference.UAM_MAX_PLAUSIBLE_ANSWER_U`) is
 *   not believed: the dose is 0 and the predictor writes the same "not usable" line as for a raw
 *   output that is not finite. Exactly 30 U is still accepted. No row has a dose above 30 U, and the
 *   rows that were bounded are counted in [TICK_ROWS_WITH_A_RAW_OUTPUT_ABOVE_30_U].
 * - This bound is a plausibility check, NOT a safety limit; the safety limits are the caps of the
 *   tick, the max SMB and max IOB caps applied after the model.
 * - When a sum inside the model goes past the largest float32, the raw output is not finite, and
 *   the dose is 0. That needs an input near 1e38 and happens for 5 of the 18 inputs.
 * - An input that is infinite or not a number is replaced by 0 before the call. A row where every
 *   input is replaced gives the dose of the all-zero row, about 1.24 U, not 0.
 *
 * To write the file again, run this test on the JVM with the environment variable
 * `AIMI_UAM_VECTORS_WRITE=1`. Such a run always fails, so that it can never be taken for a green
 * run. Then run it again without the variable, and run the Rust tests.
 */
class UamDoseStepsVectorsTest {

    private object StubText : TextResolver {

        override fun gs(ref: TextRef): String = "text"
        override fun gs(ref: TextRef, vararg args: Any?): String = "text"
        override fun gsNotLocalised(ref: TextRef): String = "text"
    }

    /** Keeps which texts were asked for, in order. */
    private class RecordingText : TextResolver {

        val asked = mutableListOf<TextRef>()

        override fun gs(ref: TextRef): String = "text".also { asked += ref }
        override fun gs(ref: TextRef, vararg args: Any?): String = "text".also { asked += ref }
        override fun gsNotLocalised(ref: TextRef): String = "text".also { asked += ref }
    }

    @Test
    fun theVectorFileIsWhatTheKotlinCodeGives() {
        val now = UamDoseStepsVectors.fileLines()
        if (writeTfliteParityFileIfAsked(UamDoseStepsVectors.FILE_NAME, now.joinToString("\n", postfix = "\n"))) {
            fail(
                "${UamDoseStepsVectors.WRITE_VARIABLE} is set: ${UamDoseStepsVectors.FILE_NAME} was written again with ${now.size} lines. " +
                    "This run is not a check. Run the test again without the variable."
            )
        }
        val locked = readTfliteParityFile(UamDoseStepsVectors.FILE_NAME).lines().dropLastWhile { it.isEmpty() }

        val counts = locked.filter { it.isNotBlank() && !it.startsWith("#") }.groupingBy(UamDoseStepsVectors::kindOf).eachCount()
        println("UAM dose steps: ${counts.values.sum()} case lines compared, $counts")
        // The file must be the full one: a file cut short and a generator cut short would still agree.
        assertEquals(UamDoseStepsVectors.COUNTS, counts, "the number of case lines of each kind")
        for (index in 0 until minOf(now.size, locked.size)) {
            if (now[index] != locked[index]) {
                fail("Line ${index + 1} of ${UamDoseStepsVectors.FILE_NAME} is not what the Kotlin code gives.\nfile: ${locked[index]}\nnow:  ${now[index]}")
            }
        }
        assertEquals(now.size, locked.size, "the number of lines")
    }

    /** The lines of the file are the steps of the real predictor: the predictor and the entry point of the tick give the same dose. */
    @Test
    fun thePredictorAndTheEntryPointOfTheTickGiveTheDoseOfTheSteps() {
        for (features in UamDoseStepsVectors.tickInputs()) {
            val (inputs, _) = AimiUamInference.sanitizeWithCount(features)
            val expected = AimiUamInference.doseFromRaw(UamPureModel.predict(inputs))

            assertEquals(expected.toRawBits(), UamPurePredictor.predict(features.copyOf(), null, StubText).toRawBits())
            assertEquals(expected.toRawBits(), AimiUamHandler.predictSmbUam(UamPurePredictor, features.copyOf(), StringBuilder(), StubText).toRawBits())
        }
    }

    /** An input that is infinite or not a number counts as 0: the dose is the dose of the same row with 0 there. */
    @Test
    fun anInfiniteOrNotANumberInputGivesTheDoseOfAZeroInput() {
        for (base in listOf(FloatArray(UamPureModel.INPUTS), UamDoseStepsVectors.ORDINARY_ROW)) {
            for (slot in 0 until UamPureModel.INPUTS) {
                val withZero = UamPurePredictor.predict(base.copyOf().also { it[slot] = 0f }, null, StubText)
                for (value in listOf(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN)) {
                    val dose = UamPurePredictor.predict(base.copyOf().also { it[slot] = value }, null, StubText)
                    assertEquals(withZero.toRawBits(), dose.toRawBits(), "input $slot = $value")
                }
            }
        }
    }

    /**
     * A raw output above 30 U takes the very same path as a raw output that is not finite: the dose
     * is 0 and the last line of the predictor is the "not usable" line. Every other row gets the
     * dose line.
     */
    @Test
    fun aRawOutputAbove30UnitsIsHandledLikeARawOutputThatIsNotFinite() {
        var notUsableLines = 0
        for (features in UamDoseStepsVectors.tickInputs()) {
            val (inputs, _) = AimiUamInference.sanitizeWithCount(features)
            val raw = UamPureModel.predict(inputs)
            val text = RecordingText()
            val reason = StringBuilder()
            val dose = UamPurePredictor.predict(features.copyOf(), reason, text)

            if (!raw.isFinite() || raw > 30f) {
                notUsableLines += 1
                assertEquals(0, dose.toRawBits(), "raw $raw gave insulin")
                assertEquals(ApsStrings.uam_invalid, text.asked.last(), "the line for raw $raw")
            } else {
                assertEquals(ApsStrings.uam_executed, text.asked.last(), "the line for raw $raw")
            }
            assertTrue(reason.endsWith("text\n"), "one line for the answer")
        }
        assertEquals(TICK_ROWS_WITH_A_RAW_OUTPUT_THAT_IS_NOT_FINITE + TICK_ROWS_WITH_A_RAW_OUTPUT_ABOVE_30_U, notUsableLines)
    }

    /** The two rows right at the bound: one float step in one input is the step from a dose near 30 U to 0. */
    @Test
    fun theRowsAtTheEdgeOf30UnitsAreOnBothSidesOfTheBound() {
        val (under, over) = UamDoseStepsVectors.edgeRows()
        val rawUnder = UamPureModel.predict(under)
        val rawOver = UamPureModel.predict(over)
        println("UAM dose steps: edge rows, raw $rawUnder and raw $rawOver")

        assertTrue(rawUnder <= 30f && rawUnder > 29.9f, "raw under the bound: $rawUnder")
        assertTrue(rawOver > 30f && rawOver < 30.1f, "raw over the bound: $rawOver")
        assertEquals(AimiUamInference.round4(rawUnder).toRawBits(), UamPurePredictor.predict(under.copyOf(), null, StubText).toRawBits())
        assertTrue(UamPurePredictor.predict(under.copyOf(), null, StubText) > 29.9f)
        assertEquals(0, UamPurePredictor.predict(over.copyOf(), null, StubText).toRawBits())
        assertEquals(0, AimiUamHandler.predictSmbUam(UamPurePredictor, over.copyOf(), StringBuilder(), StubText).toRawBits())
    }

    /**
     * A finite input far from real life: the dose is never a value that is not a number, never
     * negative, never infinite, and never above 30 U. It is 0 when a sum of the model goes past the
     * largest float32, and 0 when the raw output is above 30 U, because such an answer is not
     * believed.
     *
     * The number of rows of each of these two outcomes is fixed here, so a change is seen.
     */
    @Test
    fun aHugeInputNeverGivesADoseThatIsNotAFiniteNumberFromZeroUp() {
        var overflowRows = 0
        var overflowRowsWithDose = 0
        var rowsAbove30U = 0
        var boundedRows = 0
        var boundedRowsWithDose = 0
        for (features in UamDoseStepsVectors.tickInputs()) {
            val (inputs, _) = AimiUamInference.sanitizeWithCount(features)
            val raw = UamPureModel.predict(inputs)
            val dose = UamPurePredictor.predict(features.copyOf(), null, StubText)

            assertTrue(dose.isFinite() && dose >= 0f, "dose $dose for raw $raw")
            if (!raw.isFinite()) {
                overflowRows += 1
                if (dose != 0f) overflowRowsWithDose += 1
            }
            if (raw.isFinite() && raw > 30f) {
                boundedRows += 1
                if (dose != 0f) boundedRowsWithDose += 1
            }
            if (dose > 30f) rowsAbove30U += 1
        }
        println(
            "UAM dose steps: $overflowRows rows with a raw output that is not finite, $overflowRowsWithDose of them with a dose above 0, " +
                "$boundedRows rows with a raw output above 30 U, $boundedRowsWithDose of them with a dose above 0, " +
                "$rowsAbove30U rows with a dose above 30 U"
        )
        assertEquals(TICK_ROWS_WITH_A_RAW_OUTPUT_THAT_IS_NOT_FINITE, overflowRows, "rows with a raw output that is not finite")
        assertEquals(0, overflowRowsWithDose, "a raw output that is not finite gave insulin")
        assertEquals(TICK_ROWS_WITH_A_RAW_OUTPUT_ABOVE_30_U, boundedRows, "rows with a raw output above 30 U")
        assertEquals(0, boundedRowsWithDose, "a raw output above 30 U gave insulin")
        assertEquals(0, rowsAbove30U, "rows with a dose above 30 U")
    }

    private companion object {

        /**
         * The `tick` rows where a sum inside the model goes past the largest float32: the raw output
         * is not finite and the dose is 0. The same number is in the Rust test `dose_steps.rs`.
         */
        const val TICK_ROWS_WITH_A_RAW_OUTPUT_THAT_IS_NOT_FINITE = 64

        /**
         * The `tick` rows where a large finite input gives a raw output above 30 U: it is not believed
         * and the dose is 0. The number is fixed so that a change is seen. The same number is in the
         * Rust test `dose_steps.rs`.
         */
        const val TICK_ROWS_WITH_A_RAW_OUTPUT_ABOVE_30_U = 351
    }
}
