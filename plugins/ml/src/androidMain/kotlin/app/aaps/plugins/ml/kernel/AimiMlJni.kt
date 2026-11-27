// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

/**
 * The JNI functions of `libaimi_kernel.so` (rust `aimi-ml-ffi/src/jni.rs`, cargo feature `jni`).
 * Each name must stay equal to the `Java_app_aaps_plugins_ml_kernel_AimiMlJni_<name>` export.
 *
 * Only [JniAimiMlNative] calls these, and only after [JniAimiMlNative.load] loaded the library.
 * The functions are public members on purpose: an `internal` member gets a mangled JVM name, and
 * JNI would not find it.
 */
internal object AimiMlJni {

    @JvmStatic external fun abiVersion(): Int
    @JvmStatic external fun lastError(buf: ByteArray?): Int
    @JvmStatic external fun predictValue(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int
    @JvmStatic external fun predictResidual(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int
    @JvmStatic external fun trainStart(corpus: ByteArray, config: ByteArray, outRunId: ByteArray): Int
    @JvmStatic external fun trainStatus(runId: ByteArray, outStatus: ByteArray): Int
    @JvmStatic external fun trainCollect(runId: ByteArray, outModel: ByteArray?, outJournal: ByteArray?, lengths: IntArray): Int
    @JvmStatic external fun trainCancel(runId: ByteArray): Int
}

/**
 * [AimiMlNative] through JNI.
 *
 * Every JNI call is inside `try/catch(Throwable)`: an [UnsatisfiedLinkError], an exception raised by
 * the JNI layer or any other error becomes [KernelFailure.INTERNAL] with a message, so nothing can
 * be thrown into the dose path. The message of such a failure is kept per thread and given by
 * [lastError] in place of the kernel's message, so an old kernel message is never attached to it.
 *
 * The constructor is internal for the host test only, which calls it without the library loaded.
 */
internal class JniAimiMlNative internal constructor() : AimiMlNative {

    /** The message of the last call of this thread that threw; null when it did not throw. */
    private val thrown = ThreadLocal<String?>()

    /** Runs one JNI call. A throw gives [KernelFailure.INTERNAL] and keeps its message. */
    private inline fun call(onThrow: () -> Unit = {}, body: () -> Int): Int {
        thrown.set(null)
        return try {
            body()
        } catch (t: Throwable) {
            onThrow()
            thrown.set(messageOf(t))
            KernelFailure.INTERNAL.code
        }
    }

    /** 0 when the call throws: never the expected version, so the kernel is then not used. */
    override fun abiVersion(): Int = try {
        AimiMlJni.abiVersion()
    } catch (_: Throwable) {
        0
    }

    override fun lastError(): String {
        thrown.get()?.let { return it }
        return try {
            val buf = ByteArray(MAX_ERROR_LEN)
            val n = AimiMlJni.lastError(buf)
            buf.decodeToString(0, n.coerceIn(0, buf.size))
        } catch (t: Throwable) {
            messageOf(t)
        }
    }

    override fun predictValue(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int =
        call(onThrow = { out.fill(Float.NaN) }) { AimiMlJni.predictValue(model, host, features, out) }

    override fun predictResidual(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int =
        call(onThrow = { out.fill(Float.NaN) }) { AimiMlJni.predictResidual(model, host, features, out) }

    override fun trainStart(corpus: ByteArray, config: ByteArray, outRunId: ByteArray): Int =
        call { AimiMlJni.trainStart(corpus, config, outRunId) }

    override fun trainStatus(runId: ByteArray, outStatus: ByteArray): Int = call { AimiMlJni.trainStatus(runId, outStatus) }

    override fun trainCollect(runId: ByteArray, outModel: ByteArray?, outJournal: ByteArray?, lengths: IntArray): Int =
        // A throw means that nothing reached the arrays: the lengths say "nothing copied".
        call(onThrow = { lengths.fill(0) }) { AimiMlJni.trainCollect(runId, outModel, outJournal, lengths) }

    override fun trainCancel(runId: ByteArray): Int = call { AimiMlJni.trainCancel(runId) }

    companion object {

        /** Name given to `System.loadLibrary`: the file is `libaimi_kernel.so` (spec 5 section 1.3.1). */
        const val LIBRARY_NAME = "aimi_kernel"

        /** Longest message of `aimi_ml_last_error`, in bytes. */
        private const val MAX_ERROR_LEN = 256

        /** A short text for a throw: the class name and its message, at most 256 characters. */
        private fun messageOf(t: Throwable): String =
            "JNI call failed: ${t::class.simpleName}: ${t.message.orEmpty()}".take(MAX_ERROR_LEN)

        /**
         * Loads the library. Null when it is not in the APK (a build without Rust), cannot be loaded,
         * or does not have the JNI functions. Never throws.
         */
        fun load(): JniAimiMlNative? = try {
            System.loadLibrary(LIBRARY_NAME)
            // The raw call, not the wrapped one: a missing JNI function must give null here.
            AimiMlJni.abiVersion()
            JniAimiMlNative()
        } catch (_: Throwable) {
            // UnsatisfiedLinkError (no library, or no JNI function), SecurityException.
            null
        }
    }
}

/** Android: the JNI kernel, or [UnavailableAimiMlKernel] when the library is not there. */
internal actual fun platformAimiMlKernel(): AimiMlKernel {
    val native = JniAimiMlNative.load()
        ?: return UnavailableAimiMlKernel("libaimi_kernel.so is not in this build or did not load")
    return kernelOf(native)
}

/** On Android `kotlin.math` is the reference. Nothing to install. */
internal actual fun installPlatformDoseMath() = Unit
