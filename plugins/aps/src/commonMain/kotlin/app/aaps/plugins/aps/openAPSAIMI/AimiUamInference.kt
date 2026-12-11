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
     * The dose the engine gets from a raw model output: 4 decimals, never negative, 0 when unusable.
     *
     * This function is NOT a safety limit. The model has no upper limit, so a finite input far
     * outside real life gives a very large dose here, up to 214748.36 U (the largest value [round4]
     * can give). The limits are in the tick: the max SMB and max IOB caps applied after the model.
     *
     * A raw output that is not finite gives 0. That happens only when a sum inside the model goes
     * past the largest float32: it needs an input near 1e38 and happens for 5 of the 18 inputs. See
     * "Inputs far from real life" in `UamPureModel`.
     */
    fun doseFromRaw(raw: Float): Float {
        val result = if (isUsable(raw)) round4(raw) else 0f
        return if (isUsable(result)) maxOf(0f, result) else 0f
    }
}
