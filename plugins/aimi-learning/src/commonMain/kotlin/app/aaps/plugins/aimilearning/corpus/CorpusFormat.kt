// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.corpus

import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1

/**
 * Constants of the corpus buffer that the training (`aimi_ml_train_start`) reads. The reference
 * is `rust/aimi-ml/aimi-ml-train/src/corpus.rs` (`parse` and `encode`), described in
 * `rust/aimi-ml/SPEC_NOTES.md` point 18. Little-endian everywhere.
 *
 * Any change here must be made in the Rust file too: the golden test
 * (`CorpusGoldenTest` here, `tests/corpus_golden.rs` in `aimi-ml-train`) fails otherwise.
 */
object CorpusFormat {

    /** `AIMICRP1` in ASCII. Private: a public array could be changed by any caller. */
    private val MAGIC: ByteArray = "AIMICRP1".encodeToByteArray()

    /** A new copy of the 8 magic bytes (`AIMICRP1`) at the start of the buffer. */
    fun magic(): ByteArray = MAGIC.copyOf()
    const val FORMAT_VERSION = 1
    const val HEADER_LENGTH = 64

    /** Same value as `FEATURE_SCHEMA_VERSION` of the Rust core and of both Kotlin schemas. */
    const val FEATURE_SCHEMA_VERSION = 1

    /** Bytes of a row that are not features: `rowLength = ROW_FIXED_LENGTH + 4 x featureCount`. */
    const val ROW_FIXED_LENGTH = 40

    /** Length of the host id field: ASCII, padded with 0x00. */
    const val HOST_ID_LENGTH = 16

    fun rowLength(featureCount: Int): Int = ROW_FIXED_LENGTH + 4 * featureCount
}

/** Feature schema of a corpus, with the `schema_code` byte of the header. */
enum class CorpusSchema(val code: Int, val featureCount: Int) {

    SMB_CORE_V1(1, SmbFeatureSchemaV1.FEATURE_COUNT),
    AIMI_UAM_V1(2, AimiUamFeatureSchemaV1.FEATURE_COUNT),
}

/** Head mode byte of the header (same codes as the model file, spec 7). */
enum class CorpusHeadMode(val code: Int) {

    RESIDUAL(0),
    VALUE(1),
}

/** Where a row comes from (spec 1). The code is the provenance byte of the row. */
enum class CorpusProvenance(val code: Int) {

    NATIVE(0),
    RECONSTRUCTED_BDD(1),

    /** Rebuilt from treatments only. The training never uses such a row. */
    RECONSTRUCTED_TREATMENTS(2),
}

/** Bits of the per-row `presence` mask. */
object CorpusPresence {

    /** The label is there. */
    const val LABEL = 1

    /** The host baseline is there. */
    const val BASELINE = 2

    /** Every required feature had a real value (none was made up with its neutral value). */
    const val REQUIRED_FEATURES = 4
}

/** Bits of the per-row `markers` field. */
object CorpusMarker {

    /** Interval shadow of spec 1 (filter F6): the training does not use the row. */
    const val SHADOW = 1

    /** The plugin model may have changed the dose of this tick (`AimiResidualCorpusBuilder.isMlInfluenced`, `ResidualCorpusBuilder.isMlInfluenced`): the training does not use the row. */
    const val ML_INFLUENCED = 2

    /**
     * Spec 7 D7-17: the row belongs to an older regime that is not coherent with the current one
     * ([app.aaps.plugins.aimilearning.regime.RegimeAssignment.incoherentRegimeIds]): the training
     * does not use it, but it still counts for the regime events, so the washout after the change
     * applies.
     */
    const val REGIME_INCOHERENT = 4
}

/**
 * One row of the corpus. [features] are raw values (not normalised) in schema order; they are
 * written as f32. [label] and [baseline] are only read by the training when their [presence]
 * bit is set; write 0 when absent. [regimeId] is written as an unsigned 32-bit value.
 */
data class CorpusRow(
    val timestampMs: Long,
    val rowId: Long,
    val features: List<Double>,
    val label: Double,
    val baseline: Double,
    val presence: Int,
    val regimeId: Int,
    val markers: Int,
    val baselineFormulaVersion: Int,
    val provenance: CorpusProvenance,
)
