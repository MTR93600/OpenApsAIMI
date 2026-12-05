// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

/**
 * The C functions of `aimi_ml.h`, one to one, with Kotlin arrays in place of pointers. Each
 * platform gives one implementation (Android: JNI, iOS: cinterop). They only move bytes: every rule
 * (codes, NaN, sizes) is in [NativeAimiMlKernel], once for all platforms.
 *
 * Every function returns the raw C return code. Output arrays are written only as the C function
 * writes them.
 */
internal interface AimiMlNative {

    /** `aimi_ml_abi_version`. */
    fun abiVersion(): Int

    /** `aimi_ml_last_error`: the message of the last failed call of this thread, or an empty text. */
    fun lastError(): String

    /** `aimi_ml_predict_value`. [out] has 1 entry or more; it receives NaN on failure. */
    fun predictValue(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int

    /** `aimi_ml_predict_residual`. Same contract as [predictValue]. */
    fun predictResidual(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int

    /** `aimi_ml_train_start`. [outRunId] has 16 bytes. */
    fun trainStart(corpus: ByteArray, config: ByteArray, outRunId: ByteArray): Int

    /** `aimi_ml_train_status`. [outStatus] has 16 bytes. */
    fun trainStatus(runId: ByteArray, outStatus: ByteArray): Int

    /**
     * `aimi_ml_train_collect`. [lengths] has 2 entries, in/out: the capacity of [outModel] and of
     * [outJournal] on input (both 0 = size query), the sizes needed on output. An array may be
     * null when its capacity is 0.
     */
    fun trainCollect(runId: ByteArray, outModel: ByteArray?, outJournal: ByteArray?, lengths: IntArray): Int

    /** `aimi_ml_train_cancel`. */
    fun trainCancel(runId: ByteArray): Int
}
