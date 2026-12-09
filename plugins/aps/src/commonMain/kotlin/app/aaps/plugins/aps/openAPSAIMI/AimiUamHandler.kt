package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.resources.TextResolver
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException

/**
 * UAM (unannounced-meal) inference entry point for the engine.
 *
 * The pure state — live runtime confidence and the persisted-confidence supplier —
 * lives here in common code. Model inference itself is platform-specific, so
 * [predictSmbUam] delegates to an [AimiUamPredictor]. The tick gets the predictor as an argument: its
 * caller reads the installed one with [predictorForTick] one time, before the tick. The plugin installs
 * [aimiPlatformUamPredictor] on start, on Android and on iOS together (owner decision 2026-10-26):
 * - Android: the TFLite interpreter of `AimiModelHandler`.
 * - iOS: `IosUamPredictor`, TensorFlow Lite C, matched bit for bit against Android.
 *
 * Both read `Documents/AAPS/ml/modelUAM.tflite` and share the steps around the model call
 * ([AimiUamInference]). Installing a predictor on one phone only would make them dose differently.
 * From commit 2f2a30e920 until that decision nothing installed one on this branch, while
 * dev_OAPSAIMI ran the model.
 *
 * With no predictor, or no model file, [predictSmbUam] returns 0f (model absent). The
 * engine already handles that: the SMB falls back to the rule-based dose.
 */
object AimiUamHandler {

    /** Platform inference backend. Null = model absent. */
    fun interface AimiUamPredictor {
        /** Returns the raw SMB dose in units, >= 0. */
        fun predict(features: FloatArray, reason: StringBuilder?, rh: TextResolver): Float

        /**
         * True when the model is loaded or its file is there. Without it, [predict] gives 0 on every tick. For the
         * AIMI report only; a file that is there but cannot be loaded still counts as present here.
         */
        fun isModelPresent(): Boolean = true
    }

    @Volatile private var predictor: AimiUamPredictor? = null
    @Volatile private var runtimeConfidence: Double? = null
    @Volatile private var confidenceSupplier: (() -> Double?)? = null

    /** False when no UAM model can run on this phone: [predictSmbUam] then gives 0 on every tick. */
    val isModelPresent: Boolean get() = predictor?.isModelPresent() == true

    /**
     * The `uamModelPresent` argument for the next tick: [isModelPresent], looked up one time by the
     * caller of the tick, before the tick. The look-up can touch the file system, so the tick does
     * not make it.
     *
     * When the look-up itself fails, [onFailure] gets the error and the answer is `true`: the tick
     * is then not counted as "model missing" in the report journal. That is what happened before
     * too, when the tick made the look-up: a failed look-up counted nothing. The failure is not
     * silent, because [onFailure] gets it. No dose depends on this value.
     */
    fun modelPresentForTick(onFailure: (Exception) -> Unit): Boolean =
        try {
            isModelPresent
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            onFailure(failed)
            true
        }

    /** Installed once by the platform shell that owns the model. */
    fun installPredictor(predictor: AimiUamPredictor?) {
        this.predictor = predictor
    }

    /**
     * The `uamPredictor` argument for the next tick: the installed predictor, or null when there is
     * none. The caller of the tick reads it here one time, before the tick. The tick does not read
     * the installed predictor itself: it calls [predictSmbUam] with its argument.
     */
    fun predictorForTick(): AimiUamPredictor? = predictor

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
     * @param predictor the predictor of the tick, see [predictorForTick]. Null means no model.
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
