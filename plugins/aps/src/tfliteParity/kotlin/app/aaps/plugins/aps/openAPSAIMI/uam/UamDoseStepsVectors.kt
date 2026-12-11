package app.aaps.plugins.aps.openAPSAIMI.uam

import app.aaps.plugins.aps.openAPSAIMI.AimiUamInference
import app.aaps.plugins.aps.openAPSAIMI.ml.floatBitsHex

/**
 * The lines of `src/tfliteParity/uam_dose_steps.txt`: what the Kotlin code gives for the steps
 * between the inputs of the UAM model and the dose, also for inputs that are huge, infinite or not
 * a number. The Rust crate `rust/aimi-ml/aimi-uam` reads the same file in its test `dose_steps.rs`
 * and must give the same words.
 *
 * Every input is synthetic: fixed lists and a seeded generator. No user data.
 *
 * A line that starts with `#` is a comment. The other lines are of two kinds:
 * - `tick`, then 18 input words, then the number of inputs that were replaced by 0, then the raw
 *   output of the model, then the dose. These are the steps of `UamPurePredictor`:
 *   [AimiUamInference.sanitizeWithCount], [UamPureModel.predict], [AimiUamInference.doseFromRaw].
 * - `dose`, then a raw output word, then the word of [AimiUamInference.round4], then the word of
 *   [AimiUamInference.doseFromRaw].
 *
 * A word is the 8 hex digits of the bits of a float32. A raw output that is not a number is written
 * `nan`, because the bits of such a value are not the same on every processor.
 */
internal object UamDoseStepsVectors {

    /** The name of the file in `src/tfliteParity`. */
    const val FILE_NAME = "uam_dose_steps.txt"

    /** Set to `1` to write the file again. Such a run always fails, see `UamDoseStepsVectorsTest`. */
    const val WRITE_VARIABLE = "AIMI_UAM_VECTORS_WRITE"

    const val KIND_TICK = "tick"
    const val KIND_DOSE = "dose"

    /** The number of case lines of each kind. The same numbers are in the Rust test `dose_steps.rs`. */
    val COUNTS = mapOf(KIND_TICK to 561, KIND_DOSE to 2935)

    fun kindOf(line: String): String = line.substringBefore(' ')

    /** A row in the ranges the tick gives: the hour, the weekend flag, glucose values, insulin values and steps. Made up. */
    val ORDINARY_ROW: FloatArray = floatArrayOf(
        13f, 0f, 160f, 100f, 1.5f, 4f, 3f, 2f, 1.4f, 1.5f, 1.3f, 1.45f, 0f, 0f, 50f, 200f, 800f, 3000f,
    )

    /** The values put in one input, or in all of them: far above every real input, infinite, and not a number. */
    val EXTREME_VALUES: List<Float> = listOf(
        1e38f, -1e38f, Float.MAX_VALUE, -Float.MAX_VALUE, 3e38f, -3e38f, 1e30f, -1e30f, 1e20f, -1e20f, 1e10f, -1e10f,
        Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN,
    )

    /** The inputs of the `tick` lines, in the order of the file. */
    fun tickInputs(): List<FloatArray> {
        val zeroRow = FloatArray(UamPureModel.INPUTS)
        val rows = mutableListOf(zeroRow, ORDINARY_ROW.copyOf())
        for (base in listOf(zeroRow, ORDINARY_ROW)) {
            for (slot in 0 until UamPureModel.INPUTS) {
                for (value in EXTREME_VALUES) rows += base.copyOf().also { it[slot] = value }
            }
        }
        for (value in EXTREME_VALUES) rows += FloatArray(UamPureModel.INPUTS) { value }
        for (value in listOf(1e38f, Float.MAX_VALUE)) rows += FloatArray(UamPureModel.INPUTS) { if (it % 2 == 0) value else -value }
        rows += edgeRows().toList()
        return rows
    }

    /**
     * Two rows right at the 30 U bound of `AimiUamInference.UAM_MAX_PLAUSIBLE_ANSWER_U`: they differ
     * by one float step in one input. The first gives the largest raw output that is not above
     * 30 U, the second gives a raw output just above it.
     *
     * They are [ORDINARY_ROW] with one input made larger: the first input that gives a finite raw
     * output above 30 U when it is one million. The exact value of that input is found by halving
     * the range of its float bits, so nothing here depends on a table or on a rounded decimal.
     */
    fun edgeRows(): Pair<FloatArray, FloatArray> {
        fun rawWith(slot: Int, value: Float): Float = UamPureModel.predict(ORDINARY_ROW.copyOf().also { it[slot] = value })
        fun above(raw: Float): Boolean = raw.isFinite() && raw > AimiUamInference.UAM_MAX_PLAUSIBLE_ANSWER_U
        val slot = (0 until UamPureModel.INPUTS).first { !above(rawWith(it, ORDINARY_ROW[it])) && above(rawWith(it, EDGE_SEARCH_TOP)) }
        // Both ends are zero or positive floats, so the order of their bits is the order of the values.
        var low = ORDINARY_ROW[slot].toRawBits()
        var high = EDGE_SEARCH_TOP.toRawBits()
        while (high - low > 1) {
            val middle = low + (high - low) / 2
            if (above(rawWith(slot, Float.fromBits(middle)))) high = middle else low = middle
        }
        return ORDINARY_ROW.copyOf().also { it[slot] = Float.fromBits(low) } to ORDINARY_ROW.copyOf().also { it[slot] = Float.fromBits(high) }
    }

    /** The top of the search of [edgeRows]: far above every real input, far below an overflow. */
    private const val EDGE_SEARCH_TOP = 1e6f

    /** The raw outputs of the `dose` lines, in the order of the file. */
    fun rawOutputs(): List<Float> {
        val raws = mutableListOf<Float>()
        // Ordinary values: from -1 U to 25 U, in steps of one millionth, picked by a seeded generator.
        val random = SplitMix64(20261211L)
        repeat(2000) { raws += random.below(26_000_000) / 1_000_000f - 1f }
        // Every step of 0.0001 U up to 0.03 U, with the float just below and the float just above.
        for (step in 0..300) {
            val exact = step / 10000f
            raws += exact
            raws += Float.fromBits(exact.toRawBits() + 1)
            if (step > 0) raws += Float.fromBits(exact.toRawBits() - 1)
        }
        // Right at the 30 U bound: the float just under 30, the float just over it, and values near it.
        // 30 itself is in the list below.
        raws += listOf(
            Float.fromBits(30f.toRawBits() - 1), Float.fromBits(30f.toRawBits() + 1), 29.9999f, 30.00005f, 30.0001f, 31f,
        )
        // The limits: zero, tiny values, the largest whole number of the cut, huge values, not a number.
        raws += listOf(
            -0.0f, Float.MIN_VALUE, -Float.MIN_VALUE, 1e-5f, -1e-5f, 0.99999f, 1.00009f, 25.00005f, 30f, 100f, -0.5f, -30f,
            214748.36f, 214748.37f, 214748.4f, 300000f, 1e9f, 1e30f, Float.MAX_VALUE,
            -214748.36f, -214748.4f, -1e9f, -1e30f, -Float.MAX_VALUE,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN,
        )
        return raws
    }

    /** The word of [value], or `nan`. */
    fun wordOrNan(value: Float): String = if (value.isNaN()) "nan" else floatBitsHex(value.toRawBits())

    /** The word of an input. An input that is not a number is always written with the same bits. */
    private fun inputWord(value: Float): String = floatBitsHex(value.toBits())

    fun tickLine(features: FloatArray): String {
        val (inputs, replaced) = AimiUamInference.sanitizeWithCount(features)
        val raw = UamPureModel.predict(inputs)
        val dose = AimiUamInference.doseFromRaw(raw)
        return "$KIND_TICK ${features.joinToString(" ") { inputWord(it) }} $replaced ${wordOrNan(raw)} ${wordOrNan(dose)}"
    }

    fun doseLine(raw: Float): String =
        "$KIND_DOSE ${inputWord(raw)} ${wordOrNan(AimiUamInference.round4(raw))} ${wordOrNan(AimiUamInference.doseFromRaw(raw))}"

    /** Every line of the file: the header, then the `tick` lines, then the `dose` lines. */
    fun fileLines(): List<String> {
        val cases = tickInputs().map { tickLine(it) } + rawOutputs().map { doseLine(it) }
        val counts = cases.groupingBy(::kindOf).eachCount()
        return listOf(
            "# The steps between the inputs of the UAM model and the dose, as the Kotlin code gives them.",
            "# Written by UamDoseStepsVectorsTest (plugins/aps, src/tfliteParity) with $WRITE_VARIABLE=1. Do not edit by hand.",
            "# Read by the Kotlin test and by rust/aimi-ml/aimi-uam/tests/dose_steps.rs. Synthetic inputs only.",
            "# A word is the 8 hex digits of the bits of a float32. `nan` is a value that is not a number.",
            "# $KIND_TICK <18 input words> <inputs replaced by 0> <raw model output> <dose>",
            "# $KIND_DOSE <raw model output> <round4> <dose>",
            "# Case lines: ${cases.size} (${counts.entries.joinToString(", ") { "${it.key} ${it.value}" }})",
        ) + cases
    }

    /** SplitMix64, written out here so that the inputs never depend on a library or on a default seed. */
    private class SplitMix64(seed: Long) {

        private var state = seed

        fun next(): Long {
            state += 0x9E3779B97F4A7C15uL.toLong()
            var z = state
            z = (z xor (z ushr 30)) * 0xBF58476D1CE4E5B9uL.toLong()
            z = (z xor (z ushr 27)) * 0x94D049BB133111EBuL.toLong()
            return z xor (z ushr 31)
        }

        /** A number from 0 to [bound] - 1. */
        fun below(bound: Int): Int = ((next() ushr 1) % bound).toInt()
    }
}
