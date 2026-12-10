package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.resources.TextResolver
import kotlin.concurrent.Volatile

/**
 * UAM (unannounced-meal) inference entry point for the engine.
 *
 * The pure state — live runtime confidence and the persisted-confidence supplier —
 * lives here in common code. The model itself is `UamPurePredictor`: the shipped UAM model as a pure
 * function, the same code and the same bits on Android, iOS and the desktop. The tick gets the
 * predictor as an argument and calls [predictSmbUam] with it. Nothing is installed in this object
 * and there is no model file: every caller of the tick passes `UamPurePredictor`.
 *
 * Until 2026-12-09 the phones ran `modelUAM.tflite` with TensorFlow Lite (Android: the Java
 * interpreter, iOS: TensorFlow Lite C), from a file in `Documents/AAPS/ml`. That file is not read
 * any more and is left where it is.
 */
object AimiUamHandler {

    /** The model the tick calls. The app passes `UamPurePredictor`; a test or a replay can pass another one. */
    fun interface AimiUamPredictor {
        /** Returns the raw SMB dose in units, >= 0. */
        fun predict(features: FloatArray, reason: StringBuilder?, rh: TextResolver): Float
    }

    @Volatile private var runtimeConfidence: Double? = null
    @Volatile private var confidenceSupplier: (() -> Double?)? = null

    /** Called by the UAM detector to push a live confidence (0..1). */
    fun updateRuntimeConfidence(value: Double?) {
        runtimeConfidence = value?.coerceIn(0.0, 1.0)
    }

    /** Installed by the plugin (which owns Preferences) to read a persisted confidence. */
    fun installConfidenceSupplier(supplier: (() -> Double?)?) {
        confidenceSupplier = supplier
    }

    /**
     * Safe read with no context/DI dependency. Order: runtime -> supplier -> 0.0.
     *
     * It is also the `uamConfidence` argument for the next tick: the caller of the tick reads it here
     * one time, before the tick. The tick does not call this function. The read cannot fail: an
     * error of the supplier gives 0.0, as before.
     */
    fun confidenceOrZero(): Double {
        runtimeConfidence?.let { return it.coerceIn(0.0, 1.0) }
        val fromSupplier = try { confidenceSupplier?.invoke() } catch (_: Throwable) { null }
        return (fromSupplier ?: 0.0).coerceIn(0.0, 1.0)
    }

    // Kept for callers written against the old Android singleton.
    fun getInstance(): AimiUamHandler = this

    /**
     * Runs the UAM model of [predictor] on [features].
     *
     * @param predictor the predictor of the tick. Null means no model: only a test replay of a
     *   capture written before the model calls were recorded passes null.
     * @param features ready FloatArray (UAM size/order)
     * @param reason optional StringBuilder for visible logs
     * @param rh text resolver for reason lines
     * @return raw SMB (>= 0); 0f when there is no predictor or the predictor fails. Callers coerce as needed.
     */
    fun predictSmbUam(
        predictor: AimiUamPredictor?,
        features: FloatArray,
        reason: StringBuilder?,
        rh: TextResolver,
    ): Float {
        if (predictor == null) return 0f
        return try {
            predictor.predict(features, reason, rh).coerceAtLeast(0f)
        } catch (_: Throwable) {
            0f
        }
    }
}
