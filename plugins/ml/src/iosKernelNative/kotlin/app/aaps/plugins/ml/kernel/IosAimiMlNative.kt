// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

import app.aaps.plugins.ml.kernel.cinterop.aimi_ml_abi_version
import app.aaps.plugins.ml.kernel.cinterop.aimi_ml_last_error
import app.aaps.plugins.ml.kernel.cinterop.aimi_ml_predict_residual
import app.aaps.plugins.ml.kernel.cinterop.aimi_ml_predict_value
import app.aaps.plugins.ml.kernel.cinterop.aimi_ml_train_cancel
import app.aaps.plugins.ml.kernel.cinterop.aimi_ml_train_collect
import app.aaps.plugins.ml.kernel.cinterop.aimi_ml_train_start
import app.aaps.plugins.ml.kernel.cinterop.aimi_ml_train_status
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.Pinned
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.size_tVar
import kotlin.native.concurrent.ThreadLocal

/**
 * [AimiMlNative] through cinterop on `aimi_ml.h`. The static library `libaimi_kernel.a` is built by
 * cargo (plugins/ml/build.gradle.kts) and linked into the test binaries of this module.
 *
 * Arrays are pinned only for the time of one call. An empty array is passed as a null pointer
 * (`addressOf(0)` is not allowed on it); the kernel then refuses the call where it must.
 *
 * A check of this glue that fails before the C function runs keeps its own message (per thread),
 * and [lastError] gives it in place of the kernel's message. Every call clears it first. So an old
 * kernel message is never attached to a failure of the glue.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosAimiMlNative : AimiMlNative {

    override fun abiVersion(): Int = aimi_ml_abi_version().toInt()

    override fun lastError(): String {
        GlueError.text?.let { return it }
        val buf = ByteArray(MAX_ERROR_LEN)
        val n = buf.usePinned { aimi_ml_last_error(it.addressOf(0).reinterpret(), buf.size.convert()) }
        return buf.decodeToString(0, n.coerceIn(0, buf.size))
    }

    override fun predictValue(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int =
        predict(model, host, features, out, residual = false)

    override fun predictResidual(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray): Int =
        predict(model, host, features, out, residual = true)

    private fun predict(model: ByteArray, host: ByteArray, features: FloatArray, out: FloatArray, residual: Boolean): Int {
        GlueError.text = null
        if (out.isEmpty()) return glueFailure("cinterop: output array is empty")
        return model.usePinned { m ->
            host.usePinned { h ->
                features.usePinned { f ->
                    out.usePinned { o ->
                        val mp = m.bytePtr(model.size)
                        val hp = h.bytePtr(host.size)
                        val fp = if (features.isEmpty()) null else f.addressOf(0)
                        val op = o.addressOf(0)
                        if (residual) {
                            aimi_ml_predict_residual(mp, model.size.convert(), hp, host.size.convert(), fp, features.size.convert(), op)
                        } else {
                            aimi_ml_predict_value(mp, model.size.convert(), hp, host.size.convert(), fp, features.size.convert(), op)
                        }
                    }
                }
            }
        }
    }

    override fun trainStart(corpus: ByteArray, config: ByteArray, outRunId: ByteArray): Int {
        GlueError.text = null
        if (outRunId.size < KernelAbi.RUN_ID_LEN) return glueFailure("cinterop: run id array is shorter than 16 bytes")
        return corpus.usePinned { c ->
            config.usePinned { k ->
                outRunId.usePinned { r ->
                    aimi_ml_train_start(
                        c.bytePtr(corpus.size), corpus.size.convert(),
                        k.bytePtr(config.size), config.size.convert(),
                        r.bytePtr(outRunId.size),
                    )
                }
            }
        }
    }

    override fun trainStatus(runId: ByteArray, outStatus: ByteArray): Int {
        GlueError.text = null
        if (runId.size != KernelAbi.RUN_ID_LEN || outStatus.size < KernelAbi.STATUS_LEN) {
            return glueFailure("cinterop: run id is not 16 bytes or status array is shorter than 16 bytes")
        }
        return runId.usePinned { r ->
            outStatus.usePinned { s -> aimi_ml_train_status(r.bytePtr(runId.size), s.bytePtr(outStatus.size), outStatus.size.convert()) }
        }
    }

    override fun trainCollect(runId: ByteArray, outModel: ByteArray?, outJournal: ByteArray?, lengths: IntArray): Int {
        GlueError.text = null
        // A glue failure copies nothing: the lengths then say "nothing copied", like the C side.
        if (lengths.size < 2) return glueFailure("cinterop: lengths array has fewer than 2 entries")
        if (runId.size != KernelAbi.RUN_ID_LEN) {
            lengths.fill(0)
            return glueFailure("cinterop: run id is not 16 bytes")
        }
        val model = outModel ?: ByteArray(0)
        val journal = outJournal ?: ByteArray(0)
        if (lengths[0] < 0 || lengths[1] < 0 || lengths[0] > model.size || lengths[1] > journal.size) {
            lengths.fill(0)
            return glueFailure("cinterop: a collect capacity is negative or larger than its array")
        }
        return memScoped {
            val modelLen = alloc<size_tVar>().apply { value = lengths[0].convert() }
            val journalLen = alloc<size_tVar>().apply { value = lengths[1].convert() }
            val code = runId.usePinned { r ->
                model.usePinned { m ->
                    journal.usePinned { j ->
                        aimi_ml_train_collect(r.bytePtr(runId.size), m.bytePtr(model.size), modelLen.ptr, j.bytePtr(journal.size), journalLen.ptr)
                    }
                }
            }
            lengths[0] = modelLen.value.toLong().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            lengths[1] = journalLen.value.toLong().coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            code
        }
    }

    override fun trainCancel(runId: ByteArray): Int {
        GlueError.text = null
        if (runId.size != KernelAbi.RUN_ID_LEN) return glueFailure("cinterop: run id is not 16 bytes")
        return runId.usePinned { r -> aimi_ml_train_cancel(r.bytePtr(runId.size)) }
    }

    private companion object {

        /** Longest message of `aimi_ml_last_error`, in bytes. */
        const val MAX_ERROR_LEN = 256

        /** A failure of this glue: keeps [message] for [lastError], gives INVALID_ARGUMENT. */
        fun glueFailure(message: String): Int {
            GlueError.text = message
            return KernelFailure.INVALID_ARGUMENT.code
        }

        /** The address of a pinned byte array as `uint8_t *`, or null for an empty array. */
        fun Pinned<ByteArray>.bytePtr(size: Int): CPointer<UByteVar>? =
            if (size == 0) null else addressOf(0).reinterpret<UByteVar>()
    }
}

/** The message of the last glue failure of this thread; null when the last call passed the glue. */
@ThreadLocal
private object GlueError {

    var text: String? = null
}

/** iOS with the Rust kernel linked. The ABI version is checked before the kernel is used. */
@OptIn(ExperimentalForeignApi::class)
internal actual fun platformAimiMlKernel(): AimiMlKernel = kernelOf(IosAimiMlNative())
