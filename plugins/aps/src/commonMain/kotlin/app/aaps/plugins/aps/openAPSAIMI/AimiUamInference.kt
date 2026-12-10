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

    /** The dose the engine gets from a raw model output: 4 decimals, never negative, 0 when unusable. */
    fun doseFromRaw(raw: Float): Float {
        val result = if (isUsable(raw)) round4(raw) else 0f
        return if (isUsable(result)) maxOf(0f, result) else 0f
    }
}
