// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.training

/**
 * The constants of spec 2 that travel in the run configuration. The training accepts only these
 * values in V1 (`Constants::SPEC_V1` in `rust/aimi-ml/aimi-ml-train/src/config.rs`): any other value
 * makes `aimi_ml_train_start` refuse the run. Keep both files the same.
 */
object TrainRunConstants {

    const val CONFIG_VERSION = 1
    const val CONFIG_LENGTH = 128

    /** Longest parent model id, in ASCII bytes. */
    const val PARENT_MODEL_ID_LENGTH = 32

    /** Step 1: the sliding window, days. */
    const val WINDOW_DAYS = 90

    /** Step 2: washout after a regime event, hours. */
    const val WASHOUT_HOURS = 6

    /** Step 3: largest share of rebuilt rows, percent. */
    const val RECONSTRUCTED_CAP_PERCENT = 50

    /** Step 8: promotion held-out, days. */
    const val HELDOUT_DAYS = 7

    /** Step 8: purge before the held-out, rows. */
    const val PURGE_ROWS = 12

    /** Step 8: block size, rows. */
    const val BLOCK_ROWS = 12

    /** Step 8: block `k` goes to validation when `k mod this = this - 1`. */
    const val VALIDATION_BLOCK_MODULO = 5

    /** Step 6: fewest rows with a label. */
    const val MIN_LABELLED_ROWS = 2_000

    /** Step 8. */
    const val MIN_TRAIN_ROWS = 1_500

    /** Step 8. */
    const val MIN_VALIDATION_ROWS = 400

    /** Step 5, RESIDUAL head only: a label above this is an outlier, in 1/1000 U. */
    const val LABEL_OUTLIER_MILLI_UNITS = 1_000

    /** Step 3: from this many native rows with a label, validation uses native rows only. */
    const val MIN_NATIVE_FOR_NATIVE_VALIDATION = 500

    /**
     * Spec 7 D7-17, step 8: rows of an older coherent regime make at most this share of the train
     * set, percent. Not in the run configuration: a fixed constant of the kernel
     * (`OLD_REGIME_CAP_PERCENT` in `rust/aimi-ml/aimi-ml-train/src/pipeline.rs`), copied here for
     * [TrainingSplit]. Keep both the same.
     */
    const val OLD_REGIME_CAP_PERCENT = 50

    /**
     * Rows of an older *coherent* regime may also be validation, not training only. Mirrors
     * `OLD_REGIME_VALIDATION` in the kernel (`rust/aimi-ml/aimi-ml-train/src/pipeline.rs`), which is
     * what decides; this side only has to predict it for the screen.
     *
     * D7-17 already judges those rows good enough to learn from. Letting them train but not validate
     * made a profile change restart the validation set from nothing, and the current regime needs
     * about 2 044 rows before the held-out cut to fill it. The promotion check is NOT loosened: the
     * held-out days stay the current regime only.
     */
    const val OLD_REGIME_VALIDATION = true

    /**
     * Spec 7 D7-17, step 8: with rows of an older regime in train, the validation may take every 4th,
     * then every 3rd block of the current regime, not more. Kernel constant
     * `MIN_VALIDATION_BLOCK_MODULO`, copied here for [TrainingSplit]. Keep both the same.
     */
    const val MIN_VALIDATION_BLOCK_MODULO = 3

    /**
     * The `baselineFormulaVersion` of an AIMI VALUE run (spec 7 section 2.1, point 6): the baseline is
     * the UAM model output. Same value as `AimiMlTick.HOST_BASELINE_VERSION` in `:plugins:aps`,
     * which this module cannot see. The training keeps only the rows of this version (step 5).
     */
    const val AIMI_VALUE_BASELINE_VERSION = 3

    /**
     * The `baselineFormulaVersion` of every OpenAPS SMB row (spec 6 section 3.3), and the single
     * baseline version of an OpenAPS SMB RESIDUAL run: the baseline is the SMB of oref (insulinReq / 2
     * before the caps, or 0.0). The live rows get it from `SmbMlTick.HOST_BASELINE_VERSION` in
     * `:plugins:aps`; the history import (`SmbRunReader`) writes this value on the rows it rebuilds
     * from the stored runs (decision of 2026-11-22). The training keeps only the rows of this
     * version (step 5), so a difference would silently drop every row of one side.
     *
     * No module sees both values, so no test compares them directly. Two tests pin each side to the
     * literal 1: `SmbMlTickTest` in `:plugins:aps` and `MlSmbTrainingTest` in `:plugins:ml`. When the
     * host raises its version, change `SmbRunReader`, this value and both tests together.
     */
    const val SMB_RESIDUAL_BASELINE_VERSION = 1
}

/**
 * The 128-byte run configuration that `aimi_ml_train_start` reads (`rust/aimi-ml/SPEC_NOTES.md`
 * point 19). The reference writer is `RunConfig::encode` in `aimi-ml-train/src/config.rs`.
 * Little-endian everywhere. Pure, never throws.
 *
 * @property masterSeed the master seed of this phone (spec 2 step 11). Never written in a log.
 * @property tEndMs end of the window, ms since epoch. Must be above 0.
 * @property teacherModelVersion the model version written in the file header (the registry counter)
 * @property createdAtMs written in the model file. Given here, so the file does not depend on the clock.
 * @property parentModelId the model the new one follows; empty when there is none. Printable ASCII,
 *   at most [TrainRunConstants.PARENT_MODEL_ID_LENGTH] characters.
 * @property baselineFormulaVersion the single baseline version of the run
 */
class TrainRunConfig(
    val masterSeed: Long,
    val tEndMs: Long,
    val teacherModelVersion: Long,
    val createdAtMs: Long,
    val parentModelId: String,
    val baselineFormulaVersion: Int,
) {

    /** Why [encode] gives null, or null when the configuration can be written. */
    fun problem(): String? = when {
        tEndMs <= 0L -> "t_end must be above 0"
        teacherModelVersion < 0L -> "teacher model version must not be negative"
        baselineFormulaVersion !in 0..U16_MAX -> "baseline formula version out of range"
        !isValidParentModelId(parentModelId) -> "parent model id is not printable ASCII of at most ${TrainRunConstants.PARENT_MODEL_ID_LENGTH} characters"
        else -> null
    }

    /** The 128 bytes, or null when a field cannot be written ([problem]). */
    fun encode(): ByteArray? {
        if (problem() != null) return null
        val b = ByteArray(TrainRunConstants.CONFIG_LENGTH)
        putU16(b, VERSION, TrainRunConstants.CONFIG_VERSION)
        putU16(b, LENGTH, TrainRunConstants.CONFIG_LENGTH)
        putU16(b, BASELINE_FORMULA_VERSION, baselineFormulaVersion)
        putU64(b, MASTER_SEED, masterSeed)
        putU64(b, T_END_MS, tEndMs)
        putU64(b, TEACHER_MODEL_VERSION, teacherModelVersion)
        putU64(b, CREATED_AT_MS, createdAtMs)
        for (i in parentModelId.indices) b[PARENT_MODEL_ID + i] = parentModelId[i].code.toByte()
        putU16(b, WINDOW_DAYS, TrainRunConstants.WINDOW_DAYS)
        putU16(b, WASHOUT_HOURS, TrainRunConstants.WASHOUT_HOURS)
        putU16(b, RECONSTRUCTED_CAP_PERCENT, TrainRunConstants.RECONSTRUCTED_CAP_PERCENT)
        putU16(b, HELDOUT_DAYS, TrainRunConstants.HELDOUT_DAYS)
        putU16(b, PURGE_ROWS, TrainRunConstants.PURGE_ROWS)
        putU16(b, BLOCK_ROWS, TrainRunConstants.BLOCK_ROWS)
        putU16(b, VALIDATION_BLOCK_MODULO, TrainRunConstants.VALIDATION_BLOCK_MODULO)
        putU32(b, MIN_LABELLED_ROWS, TrainRunConstants.MIN_LABELLED_ROWS)
        putU32(b, MIN_TRAIN_ROWS, TrainRunConstants.MIN_TRAIN_ROWS)
        putU32(b, MIN_VALIDATION_ROWS, TrainRunConstants.MIN_VALIDATION_ROWS)
        putU32(b, LABEL_OUTLIER_MILLI_UNITS, TrainRunConstants.LABEL_OUTLIER_MILLI_UNITS)
        putU32(b, MIN_NATIVE_FOR_NATIVE_VALIDATION, TrainRunConstants.MIN_NATIVE_FOR_NATIVE_VALIDATION)
        return b
    }

    companion object {

        // Offsets of `config.rs` (module `offset`).
        const val VERSION = 0
        const val LENGTH = 2
        const val BASELINE_FORMULA_VERSION = 4
        const val MASTER_SEED = 8
        const val T_END_MS = 16
        const val TEACHER_MODEL_VERSION = 24
        const val CREATED_AT_MS = 32
        const val PARENT_MODEL_ID = 40
        const val WINDOW_DAYS = 72
        const val WASHOUT_HOURS = 74
        const val RECONSTRUCTED_CAP_PERCENT = 76
        const val HELDOUT_DAYS = 78
        const val PURGE_ROWS = 80
        const val BLOCK_ROWS = 82
        const val VALIDATION_BLOCK_MODULO = 84
        const val MIN_LABELLED_ROWS = 88
        const val MIN_TRAIN_ROWS = 92
        const val MIN_VALIDATION_ROWS = 96
        const val LABEL_OUTLIER_MILLI_UNITS = 100
        const val MIN_NATIVE_FOR_NATIVE_VALIDATION = 104

        private const val U16_MAX = 0xFFFF

        /** Empty, or printable ASCII (0x21 to 0x7E) of at most 32 characters: what `config.rs` accepts. */
        fun isValidParentModelId(id: String): Boolean =
            id.length <= TrainRunConstants.PARENT_MODEL_ID_LENGTH && id.all { it.code in 0x21..0x7E }

        private fun putU16(b: ByteArray, o: Int, v: Int) {
            b[o] = (v and 0xFF).toByte()
            b[o + 1] = ((v ushr 8) and 0xFF).toByte()
        }

        private fun putU32(b: ByteArray, o: Int, v: Int) {
            for (i in 0 until 4) b[o + i] = ((v ushr (8 * i)) and 0xFF).toByte()
        }

        private fun putU64(b: ByteArray, o: Int, v: Long) {
            for (i in 0 until 8) b[o + i] = ((v ushr (8 * i)) and 0xFF).toByte()
        }
    }
}
