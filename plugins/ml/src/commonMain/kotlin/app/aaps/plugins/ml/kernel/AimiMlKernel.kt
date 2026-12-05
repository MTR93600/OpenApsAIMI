// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

import app.aaps.plugins.aimilearning.registry.HeadMode

/**
 * The Rust kernel `libaimi_kernel` (rust/aimi-ml, C header `aimi_ml.h`), seen from Kotlin.
 *
 * The kernel keeps no model between calls (stateless kernel; this ABI was accepted by the author on 21 November 2026 (go-ahead after the stateless design was explained)).
 * The caller keeps the verified bytes of the model in memory and gives them at each call; the
 * kernel validates the whole file (CRC included) every time.
 *
 * Rules of this binding:
 * - No call throws. Every C return code becomes a [KernelResult].
 * - A value is given only when it is finite. A NaN or an infinite value is never a
 *   [KernelResult.Ok]; it is [KernelFailure.NUMERIC_FAILURE].
 * - When the native library is not there (desktop, a build without Rust, a library that does not
 *   load), every call gives [KernelFailure.LIBRARY_NOT_AVAILABLE]. Never a made-up number.
 * - The value is the raw model output, before any cap. Caps are the job of the plugin and the host.
 */
interface AimiMlKernel {

    /** True when the native library is loaded and has the expected ABI version. */
    val isAvailable: Boolean

    /**
     * The full SMB dose of a VALUE model (spec 7, host AIMI) for one tick, in U, before any cap.
     * [features] are the raw values in the schema order of the model, all finite.
     */
    fun predictValue(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float>

    /** The SMB residual of a RESIDUAL model (spec 6, host OPENAPS_SMB) for one tick, in U, before any cap. */
    fun predictResidual(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float>

    /**
     * What the registry needs to know about a model file ([app.aaps.plugins.aimilearning.registry.NewChallenger]).
     *
     * The fields are read from the file by Kotlin, then the kernel must accept the whole file for
     * [hostId] and for the head mode of that host (one predict call on zero inputs; its output is
     * not used). So a file the kernel would refuse at the next tick is refused here too, and without
     * the native library no file is accepted.
     */
    fun readModelInfo(modelBytes: ByteArray, hostId: String): KernelResult<ModelInfo>

    /**
     * Starts a training run on its own native thread and returns at once.
     * [corpus]: the buffer of `CorpusEncoder`. [config]: the 128-byte run configuration.
     */
    fun trainStart(corpus: ByteArray, config: ByteArray): KernelResult<TrainRunId>

    /** The 16-byte status record of a run (rust SPEC_NOTES point 22). */
    fun trainStatus(runId: TrainRunId): KernelResult<TrainStatus>

    /**
     * Takes the result of a finished run and frees the run. [KernelResult.Failed] when nothing was
     * taken or nothing was copied (still running: [KernelFailure.BUSY]; unknown run:
     * [KernelFailure.INVALID_ARGUMENT]; a native error: [KernelFailure.INTERNAL]). Never
     * [KernelResult.Ok] with an empty journal. When the run was taken and copied,
     * [TrainRunOutput.failure] tells its outcome.
     */
    fun trainCollect(runId: TrainRunId): KernelResult<TrainRunOutput>

    /** Asks the run to stop at its next epoch. It must still be collected. */
    fun trainCancel(runId: TrainRunId): KernelResult<Unit>
}

/** The result of one kernel call. */
sealed interface KernelResult<out T> {

    /** The call worked. Not a data class: [T] can be a byte array. */
    class Ok<out T>(val value: T) : KernelResult<T>

    /** The call failed. [message] is for logs and the status screen only, never for a dose decision. */
    data class Failed(val failure: KernelFailure, val message: String) : KernelResult<Nothing>
}

/**
 * Why a call failed. The codes 1 to 9 are the C return codes of `aimi_ml.h`; the others are made
 * by the Kotlin side.
 */
enum class KernelFailure(val code: Int) {

    INVALID_ARGUMENT(1),
    BUSY(2),
    INSUFFICIENT_DATA(3),
    IO_ERROR(4),
    NUMERIC_FAILURE(5),
    BUDGET_EXCEEDED(6),
    NOT_IMPLEMENTED(7),
    INTERNAL(8),

    /** Spec 7 section 7.1: a mandatory gate refused the trained model. No model, only the journal. */
    MODEL_REFUSED(9),

    /** A code this binding does not know. Treated as a failure, never as OK. */
    UNKNOWN_CODE(-1),

    /** No native library on this platform or in this build, or it did not load. */
    LIBRARY_NOT_AVAILABLE(-2),

    /** The native library has another ABI version than [KernelAbi.VERSION]. */
    ABI_MISMATCH(-3);

    companion object {

        /** The failure of a C return code other than 0. */
        fun ofCode(code: Int): KernelFailure = entries.firstOrNull { it.code == code && code > 0 } ?: UNKNOWN_CODE
    }
}

/** Constants of the C ABI. */
object KernelAbi {

    /** The ABI version this binding is written for (`aimi_ml_abi_version`). */
    const val VERSION = 2

    /** `AIMI_ML_OK`. */
    const val OK = 0

    /** Size of a run id, in bytes. */
    const val RUN_ID_LEN = 16

    /** Size of the status record, in bytes. */
    const val STATUS_LEN = 16

    /** Size of the run configuration, in bytes. */
    const val CONFIG_LEN = 128

    /** Longest host id, in bytes of ASCII. */
    const val HOST_ID_MAX_LEN = 16
}

/** The 16-byte id of a training run. */
class TrainRunId(bytes: ByteArray) {

    private val value: ByteArray = bytes.copyOf()

    init {
        require(bytes.size == KernelAbi.RUN_ID_LEN) { "a run id has ${KernelAbi.RUN_ID_LEN} bytes, not ${bytes.size}" }
    }

    /** A copy of the 16 bytes. */
    fun bytes(): ByteArray = value.copyOf()

    /** Lower-case hex, 32 digits. */
    fun hex(): String = value.toHex()

    override fun equals(other: Any?): Boolean = other is TrainRunId && other.value.contentEquals(value)
    override fun hashCode(): Int = value.contentHashCode()
    override fun toString(): String = "TrainRunId(${hex()})"
}

/**
 * The status record of a run (rust SPEC_NOTES point 22).
 *
 * @property running true while the run works, false once it finished (it must still be collected)
 * @property step the current step of spec 2 section 1 (1 to 12)
 * @property outcomeCode `AIMI_ML_OUTCOME_*`, 0 while running
 */
data class TrainStatus(
    val running: Boolean,
    val step: Int,
    val outcomeCode: Int,
    val epochsDone: Long,
    val bestEpoch: Long,
    val maxEpochs: Long,
)

/**
 * What a finished run gave back.
 *
 * @property model the `.aimi` bytes; only when [failure] is null (outcome `CANDIDAT_PRODUIT`)
 * @property journal the training journal (UTF-8 JSON), for every outcome
 * @property failure null for `CANDIDAT_PRODUIT`, else the code of the outcome (for example
 *   [KernelFailure.MODEL_REFUSED] or [KernelFailure.INSUFFICIENT_DATA])
 * @property message the last error text of the kernel, empty on success
 */
class TrainRunOutput(
    val model: ByteArray?,
    val journal: ByteArray,
    val failure: KernelFailure?,
    val message: String,
)

/**
 * The facts of a model file that the registry needs (`NewChallenger`), read by [AimiMlKernel.readModelInfo].
 *
 * @property schemaId `aimi-uam-v1` (28 features) or `aimi-smb-core-v1` (20 features)
 * @property modelVersion `teacher_model_version` of the file header
 * @property formatVersion `format_version` of the file header
 * @property trainingRunId `training_journal_id` of TRAINING_META, 32 hex digits
 * @property datasetFingerprint `sha256:` + the corpus hash of TRAINING_META
 * @property artifactSha256 `sha256:` + the hash of the whole file (`Sha256.fingerprint`)
 * @property blockMask the block mask byte (spec 7 section 4.1)
 * @property stepsMissingPermille the share of training rows with no steps, per mille
 */
data class ModelInfo(
    val hostId: String,
    val headMode: HeadMode,
    val schemaId: String,
    val featureCount: Int,
    val modelVersion: Long,
    val formatVersion: Int,
    val trainingRunId: String,
    val datasetFingerprint: String,
    val artifactSha256: String,
    val artifactSizeBytes: Long,
    val blockMask: Int,
    val stepsMissingPermille: Int,
)

/** Lower-case hex of all bytes. */
internal fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val out = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        out.append(digits[v ushr 4]).append(digits[v and 0x0F])
    }
    return out.toString()
}
