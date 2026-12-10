// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.corpus.value

import app.aaps.plugins.aimilearning.bootstrap.BootstrapHosts
import app.aaps.plugins.aimilearning.corpus.CorpusEncoder
import app.aaps.plugins.aimilearning.corpus.CorpusHeadMode
import app.aaps.plugins.aimilearning.corpus.CorpusMarker
import app.aaps.plugins.aimilearning.corpus.CorpusPresence
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.corpus.CorpusRow
import app.aaps.plugins.aimilearning.corpus.CorpusSchema
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.inference.AimiUamFeatureVector
import app.aaps.plugins.aimilearning.inference.AimiUamTickValues
import app.aaps.plugins.aimilearning.inference.ValueFallBackReason
import app.aaps.plugins.aimilearning.label.ValueLabel
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1

/**
 * One stored sample, as the VALUE corpus needs it. Pure input type: `:plugins:ml` maps its stored
 * row to it. A null value always means "unknown", never 0.
 */
data class ValueCorpusSample(
    /** Row id of the table: second sort key of the corpus, after [timestampMs]. */
    val rowId: Long,
    val timestampMs: Long,
    /** Host of the row (`hostId`). Only [BootstrapHosts.AIMI] rows enter the VALUE corpus. null = unknown. */
    val hostId: String?,
    /** Feature schema version of the row. Only [AimiUamFeatureSchemaV1.SCHEMA_VERSION] enters the corpus. */
    val featureSchemaVersion: Int,
    /** True for a row written with `headMode = VALUE` (spec 7 section 6). */
    val valueHead: Boolean,
    val provenance: CorpusProvenance,
    /** The feature values of the tick. The ISF used ([AimiUamTickValues.sensUsedMgdlPerU]) is also the ISF of the label. */
    val tick: AimiUamTickValues,
    val deliveredSmbU: Double?,
    val outcomeBg30Mgdl: Double?,
    val predBg30Mgdl: Double?,
    /** maxSMB of the tick, the upper bound of the label (spec 7 section 7). */
    val maxSmbU: Double?,
    /** The host baseline: for the VALUE head, the `modelUAM.tflite` output. */
    val baselineSmbU: Double?,
    val baselineFormulaVersion: Int,
    /** `exclusionFlags` of the sample ([ExclusionFlags]). */
    val exclusionFlags: Int,
    /** Who decided the dose of this tick (`decisionOrigin`). */
    val decisionOrigin: SampleDecisionOrigin,
    /** Phase of the plugin on this tick (`phase`). */
    val phase: SamplePhase,
    /** Id of the model that was active on this tick, or null when none was. */
    val activeModelId: String?,
    /** Regime id of the row: a change of id between two rows in time order is a regime event (spec 2 step 2). */
    val regimeId: Int,
    /**
     * True when the regime of the row is not coherent with the current regime (spec 7 D7-17): the
     * row gets [CorpusMarker.REGIME_INCOHERENT] and the training leaves it out.
     */
    val regimeIncoherent: Boolean = false,
)

/** Same values as the stored `decisionOrigin` of a sample. */
enum class SampleDecisionOrigin { HISTORICAL_LOOP, BASELINE, ML, SHADOW_BASELINE, MANUAL, UNKNOWN }

/** Same values as the stored `phase` of a sample. */
enum class SamplePhase { BASELINE, SHADOW, ACTIVE }

/** Why a sample is not in the VALUE corpus. Each excluded sample is counted once, for the first reason in this order. */
enum class ValueCorpusExclusion {

    /** The host of the row is not AIMI, or is unknown. */
    NOT_AIMI_HOST,

    /** The feature schema version of the row is not 1. */
    NOT_FEATURE_SCHEMA_V1,

    /** A RESIDUAL row (`headMode = RESIDUAL`). */
    NOT_VALUE_HEAD,

    // No label (spec 7 section 7): the row does not enter the corpus.
    NO_DELIVERED_DOSE,
    NO_OUTCOME_BG30,
    NO_PREDICTION_BG30,

    /** ISF used unknown, not finite, or 0 or less. */
    NO_ISF,

    /** maxSMB of the tick unknown, not finite or negative: the label cannot be bounded. */
    NO_MAX_SMB,

    /** Every input is there but [ValueLabel.compute] still gives no label (for example a negative delivered dose). */
    LABEL_NOT_COMPUTABLE,

    // Filters of spec 1 section 4 and spec 6 section 4.4, read from `exclusionFlags`.
    /** F1. */
    CGM_GAP,

    /** F4. */
    OPEN_LOOP_OR_SUSPENDED,

    /** F5. */
    TDD_NOT_RELIABLE,

    /** F8. */
    BG_OUT_OF_RANGE,

    /** F10. */
    SENSOR_WARMUP,

    /** F11: carbs, a normal bolus or a temporary target in the 30 minutes of the label. */
    LABEL_WINDOW_DISTURBED,
}

/**
 * The VALUE corpus: [rows] to encode, and how many samples were left out, by reason.
 * [rowsInTable] is written in the header (journal counter `rows_in_table`).
 */
data class ValueCorpus(
    val rows: List<CorpusRow>,
    val excluded: Map<ValueCorpusExclusion, Int>,
    val rowsInTable: Int,
) {

    val excludedTotal: Int get() = excluded.values.sum()

    /** The buffer for `aimi_ml_train_start`: schema `aimi-uam-v1`, head VALUE. */
    fun encode(hostId: String): ByteArray =
        CorpusEncoder.encode(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.VALUE, hostId, rowsInTable, rows)
}

/**
 * Builds the training corpus of the VALUE head (spec 7 sections 4, 4.1 and 7) from stored
 * samples. Pure, no I/O, never throws.
 *
 * What Kotlin does, and what it leaves to the Rust training on purpose (no rule is done twice):
 *
 * - **Here:** keep the AIMI rows of feature schema version 1 with `headMode = VALUE`; compute the label D7-3 with [ValueLabel] (the only
 *   implementation of the formula) and leave out a row without label; leave out the rows of
 *   filters F1, F4, F5, F8, F10 and F11 (the label or the features cannot be trusted); build the
 *   28 features with [AimiUamFeatureVector.row], the same function as the call.
 * - **Rust (`pipeline.rs`), not here:** the time window and regime washout (step 2); rows rebuilt
 *   from treatments; NaN or infinite values and **out-of-domain values** (step 4, kept raw here and
 *   counted per feature by Rust); rows with a missing required feature (`REQUIRED_FEATURES` bit
 *   cleared here, counted `clean_incomplete_excluded` by Rust); `baselineFormulaVersion`
 *   homogeneity; the shadow and ML-influenced markers (written here, counted by Rust); a negative
 *   label; the provenance cap; and the whole STEPS block rule of section 4.1 (presence, masking,
 *   inconsistent rows).
 *
 * Steps (section 4.1, rule 6): a training row never falls back. A row with no step source, or a
 * partial answer (one of the six windows unknown), is a valid row with the six windows at their
 * neutral value and `stepsAvailable` = 0. Six measured zeros (a night) stay six zeros with
 * `stepsAvailable` = 1. The block is never masked here: the training decides that.
 *
 * Filter F6 (SMB shadow) becomes the [CorpusMarker.SHADOW] marker. Filter F9 is not read: it
 * judges the residual label (`labelSmbU`, the TFLite output on a VALUE row), not the D7-3 label.
 */
object ValueCorpusBuilder {

    /** @param rowsInTable rows of the table before this filter. Default: every sample given. */
    fun build(samples: List<ValueCorpusSample>, rowsInTable: Int = samples.size): ValueCorpus {
        val rows = ArrayList<CorpusRow>(samples.size)
        val excluded = LinkedHashMap<ValueCorpusExclusion, Int>()
        for (sample in samples) {
            when (val check = check(sample)) {
                is Check.Excluded -> excluded[check.reason] = (excluded[check.reason] ?: 0) + 1
                is Check.Kept     -> rows += row(sample, check.label)
            }
        }
        rows.sortWith(compareBy<CorpusRow>({ it.timestampMs }, { it.rowId }))
        return ValueCorpus(rows = rows, excluded = excluded, rowsInTable = rowsInTable)
    }

    /**
     * True when the plugin model may have changed the dose of the tick, so the outcome BG (and the
     * label) is not the one of the host alone. Any one of these is enough:
     * - `decisionOrigin` is ML, or UNKNOWN (we cannot prove the model did not decide);
     * - the phase is ACTIVE;
     * - a model was active ([ValueCorpusSample.activeModelId] is not null).
     *
     * There is no `|value - baseline|` test (the residual rule of spec 6 section 4.3): a VALUE
     * model gives the whole SMB, and on the safe side every such tick is influenced.
     */
    fun isMlInfluenced(sample: ValueCorpusSample): Boolean =
        sample.decisionOrigin == SampleDecisionOrigin.ML ||
            sample.decisionOrigin == SampleDecisionOrigin.UNKNOWN ||
            sample.phase == SamplePhase.ACTIVE ||
            sample.activeModelId != null

    /** The result of [check]: the first reason to leave a sample out, or its label. */
    private sealed interface Check {

        data class Excluded(val reason: ValueCorpusExclusion) : Check
        data class Kept(val label: Double) : Check
    }

    /** Runs every exclusion rule in the order of [ValueCorpusExclusion] and computes the label once. */
    private fun check(sample: ValueCorpusSample): Check {
        exclusionBeforeLabel(sample)?.let { return Check.Excluded(it) }
        // The D7-3 label, bounded to [0, maxSMB].
        val label = ValueLabel.compute(
            deliveredSmbU = sample.deliveredSmbU,
            outcomeBg30Mgdl = sample.outcomeBg30Mgdl,
            predBg30Mgdl = sample.predBg30Mgdl,
            sensUsedMgdlPerU = sample.tick.sensUsedMgdlPerU,
            maxSmbU = sample.maxSmbU,
        ) ?: return Check.Excluded(ValueCorpusExclusion.LABEL_NOT_COMPUTABLE)
        exclusionFromFlags(sample.exclusionFlags)?.let { return Check.Excluded(it) }
        return Check.Kept(label)
    }

    /** Host, schema, head and the inputs of the label. */
    private fun exclusionBeforeLabel(sample: ValueCorpusSample): ValueCorpusExclusion? {
        val sens = sample.tick.sensUsedMgdlPerU
        val maxSmb = sample.maxSmbU
        return when {
            sample.hostId != BootstrapHosts.AIMI -> ValueCorpusExclusion.NOT_AIMI_HOST
            sample.featureSchemaVersion != AimiUamFeatureSchemaV1.SCHEMA_VERSION -> ValueCorpusExclusion.NOT_FEATURE_SCHEMA_V1
            !sample.valueHead -> ValueCorpusExclusion.NOT_VALUE_HEAD
            sample.deliveredSmbU == null || !sample.deliveredSmbU.isFinite() -> ValueCorpusExclusion.NO_DELIVERED_DOSE
            sample.outcomeBg30Mgdl == null || !sample.outcomeBg30Mgdl.isFinite() -> ValueCorpusExclusion.NO_OUTCOME_BG30
            sample.predBg30Mgdl == null || !sample.predBg30Mgdl.isFinite() -> ValueCorpusExclusion.NO_PREDICTION_BG30
            sens == null || !sens.isFinite() || sens <= 0.0 -> ValueCorpusExclusion.NO_ISF
            maxSmb == null || !maxSmb.isFinite() || maxSmb < 0.0 -> ValueCorpusExclusion.NO_MAX_SMB
            else -> null
        }
    }

    /**
     * Filters F1, F4, F5, F8, F10 and F11. Also read by the shadow evaluation
     * ([app.aaps.plugins.aimilearning.registry.ShadowEvidenceBuilder]), so the model is judged on the
     * same kind of rows it was trained on.
     */
    internal fun exclusionFromFlags(flags: Int): ValueCorpusExclusion? = when {
        flags and ExclusionFlags.F1_CGM_GAP != 0 -> ValueCorpusExclusion.CGM_GAP
        flags and ExclusionFlags.F4_OPEN_LOOP_OR_SUSPENDED != 0 -> ValueCorpusExclusion.OPEN_LOOP_OR_SUSPENDED
        flags and ExclusionFlags.F5_TDD != 0 -> ValueCorpusExclusion.TDD_NOT_RELIABLE
        flags and ExclusionFlags.F8_BG_RANGE != 0 -> ValueCorpusExclusion.BG_OUT_OF_RANGE
        flags and ExclusionFlags.F10_SENSOR_WARMUP != 0 -> ValueCorpusExclusion.SENSOR_WARMUP
        flags and ExclusionFlags.F11_LABEL_WINDOW_DISTURBED != 0 -> ValueCorpusExclusion.LABEL_WINDOW_DISTURBED
        else -> null
    }

    private fun row(sample: ValueCorpusSample, label: Double): CorpusRow {
        val built = AimiUamFeatureVector.row(sample.tick, stepsBlockMasked = false)
        val baseline = sample.baselineSmbU?.takeIf { it.isFinite() }
        var presence = CorpusPresence.LABEL
        if (baseline != null) presence = presence or CorpusPresence.BASELINE
        if (built.faults.none { it.reason == ValueFallBackReason.REQUIRED_FEATURE_MISSING }) {
            presence = presence or CorpusPresence.REQUIRED_FEATURES
        }
        var markers = 0
        if (sample.exclusionFlags and ExclusionFlags.F6_SMB_SHADOW != 0) markers = markers or CorpusMarker.SHADOW
        if (isMlInfluenced(sample)) markers = markers or CorpusMarker.ML_INFLUENCED
        if (sample.regimeIncoherent) markers = markers or CorpusMarker.REGIME_INCOHERENT
        return CorpusRow(
            timestampMs = sample.timestampMs,
            rowId = sample.rowId,
            features = built.features,
            label = label,
            baseline = baseline ?: 0.0,
            presence = presence,
            regimeId = sample.regimeId,
            markers = markers,
            baselineFormulaVersion = sample.baselineFormulaVersion,
            provenance = sample.provenance,
        )
    }
}
