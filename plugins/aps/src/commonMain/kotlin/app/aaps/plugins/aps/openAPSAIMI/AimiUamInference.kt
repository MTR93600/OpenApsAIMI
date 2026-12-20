package app.aaps.plugins.aps.openAPSAIMI

/**
 * The steps around the model call: what happens to the inputs before it and to the raw output after
 * it. `UamPurePredictor` uses them, and the tests use them to work out the dose a raw output gives.
 */
internal object AimiUamInference {

    /** A non-finite input becomes 0. Returns the inputs and how many were replaced. */
    fun sanitizeWithCount(values: FloatArray): Pair<FloatArray, Int> {
        var replaced = 0
        val out = FloatArray(values.size)
        for (i in values.indices) {
            val v = values[i]
            out[i] = if (isUsable(v)) v else {
                replaced += 1
                0f
            }
        }
        return out to replaced
    }

    fun isUsable(v: Float): Boolean = v.isFinite() && !v.isNaN()

    /** Cuts to four decimals toward zero, as the Android TensorFlow Lite handler always did. */
    fun round4(v: Float): Float = (v * 10000f).toInt() / 10000f

    /**
     * The largest answer of the model that is believed, in units of insulin.
     *
     * Why 30: no cap of the loop is above 30 U, and real inputs stay below (the largest answer in
     * 20 million plausible input rows was 23.74 U). An answer above it comes from an input far from
     * real life, so it is not believed and the dose is 0, as for an answer that is not finite.
     * Exactly 30 U is still accepted.
     *
     * This is a plausibility check, NOT a safety limit. The safety limits are the caps of the tick
     * (max SMB, max IOB), applied after the model. The Rust twin is `UAM_MAX_PLAUSIBLE_ANSWER_U` in
     * `rust/aimi-ml/aimi-uam`.
     */
    const val UAM_MAX_PLAUSIBLE_ANSWER_U = 30f

    /**
     * True when the raw output of the model can become a dose: it is finite and it is not above
     * [UAM_MAX_PLAUSIBLE_ANSWER_U]. The raw output itself is compared, before [round4]: one float32
     * comparison with no arithmetic, so Kotlin and Rust always agree.
     *
     * [doseFromRaw] gives 0 when this is false, and `UamPurePredictor` then writes the "not usable"
     * line. Both ask here, so an answer above the bound and an answer that is not finite take the
     * same path.
     */
    fun isPlausibleAnswer(raw: Float): Boolean = isUsable(raw) && raw <= UAM_MAX_PLAUSIBLE_ANSWER_U

    /**
     * The dose the engine gets from a raw model output: 4 decimals, never negative, 0 when unusable.
     *
     * A raw output that is not finite gives 0. That happens when a sum inside the model goes past
     * the largest float32: it needs an input near 1e38 and happens for 5 of the 18 inputs.
     *
     * A raw output above [UAM_MAX_PLAUSIBLE_ANSWER_U] gives 0 too: the model has no upper limit, and
     * a finite input far outside real life gives an answer of thousands of units, which is not
     * believed. So the dose is never above 30 U. This bound is a plausibility check, NOT a safety
     * limit: the safety limits are the caps of the tick, the max SMB and max IOB caps applied after
     * the model. See "Inputs far from real life" in `UamPureModel`.
     */
    fun doseFromRaw(raw: Float): Float {
        val result = if (isPlausibleAnswer(raw)) round4(raw) else 0f
        return if (isUsable(result)) maxOf(0f, result) else 0f
    }

    /**
     * Why the dose of [doseFromRaw] may mean nothing, for a caller that wants to ask.
     *
     * [doseFromRaw] answers `0` for four different reasons and the number cannot tell them apart:
     * the inputs could not be read, the arithmetic left the range, the answer was too large to be
     * believed, or the model really asked for nothing. The first three are "no opinion"; only the
     * fourth is a decision. A caller that treats them alike takes the dangerous reading, because
     * "no opinion" then becomes "no insulin needed".
     *
     * @param raw the raw model output, before [doseFromRaw].
     * @param inputsReadable false when the feature vector had the wrong size, so the model never ran.
     */
    fun stateOfRaw(raw: Float, inputsReadable: Boolean = true): DegenerateState = when {
        !inputsReadable      -> DegenerateState.NO_INPUT
        !isUsable(raw)       -> DegenerateState.OUT_OF_DOMAIN
        !isPlausibleAnswer(raw) -> DegenerateState.NOT_BELIEVED
        else                 -> DegenerateState.USABLE
    }

    /** The dose and the reason it may mean nothing, in one value. The dose is unchanged. */
    fun interpretableDose(raw: Float, inputsReadable: Boolean = true): Interpretable =
        Interpretable(doseFromRaw(raw).toDouble(), stateOfRaw(raw, inputsReadable))
}
