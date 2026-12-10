// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.corpus.residual

import app.aaps.plugins.aimilearning.bootstrap.BootstrapHosts
import app.aaps.plugins.aimilearning.corpus.CorpusEncoder
import app.aaps.plugins.aimilearning.corpus.CorpusHeadMode
import app.aaps.plugins.aimilearning.corpus.CorpusMarker
import app.aaps.plugins.aimilearning.corpus.CorpusPresence
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.corpus.CorpusRow
import app.aaps.plugins.aimilearning.corpus.CorpusSchema
import app.aaps.plugins.aimilearning.corpus.value.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.inference.SmbFallBackReason
import app.aaps.plugins.aimilearning.inference.SmbFeatureVector
import app.aaps.plugins.aimilearning.inference.SmbTickValues
import app.aaps.plugins.aimilearning.label.ResidualLabel
import app.aaps.plugins.aimilearning.registry.ResidualShadowEvidenceBuilder
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import kotlin.math.abs

/**
 * One stored sample, as the RESIDUAL corpus needs it. Pure input type: `:plugins:ml` maps its
 * stored row to it. A null value always means "unknown", never 0.
 */
data class ResidualCorpusSample(
    /** Row id of the table: second sort key of the corpus, after [timestampMs]. */
    val rowId: Long,
    val timestampMs: Long,
    /** Host of the row (`hostId`). Only [BootstrapHosts.OPENAPS_SMB] rows enter this corpus. null = unknown. */
    val hostId: String?,
    /** Feature schema version of the row. Only [SmbFeatureSchemaV1.SCHEMA_VERSION] enters the corpus. */
    val featureSchemaVersion: Int,
    /** True for a row written with `headMode = VALUE` (spec 7 section 6). Such a row never enters this corpus. */
    val valueHead: Boolean,
    val provenance: CorpusProvenance,
    /** The feature values of the tick. The ISF used ([SmbTickValues.sensUsedMgdlPerU]) is also the ISF of the label. */
    val tick: SmbTickValues,
    val outcomeBg30Mgdl: Double?,
    val predBg30Mgdl: Double?,
    /** The host baseline `B(t)` (spec 6 section 3.3). Needed for the cap and the hypo veto. */
    val baselineSmbU: Double?,
    val baselineFormulaVersion: Int,
    /** `exclusionFlags` of the sample ([ExclusionFlags]). */
    val exclusionFlags: Int,
    /** Who decided the dose of this tick (`decisionOrigin`). */
    val decisionOrigin: SampleDecisionOrigin,
    /**
     * The adjustment `a(t)` of the ACTIVE model that the host really used on this tick, in U,
     * after the cap (stored `predictedActiveU`). null = unknown. Only read when [decisionOrigin]
     * is ML.
     */
    val appliedAdjustmentU: Double?,
    /** Regime id of the row: a change of id between two rows in time order is a regime event (spec 2 step 2). */
    val regimeId: Int,
    /**
     * True when the regime of the row is not coherent with the current regime (spec 7 D7-17): the
     * row gets [CorpusMarker.REGIME_INCOHERENT] and the training leaves it out.
     */
    val regimeIncoherent: Boolean = false,
)

/** Why a sample is not in the RESIDUAL corpus. Each excluded sample is counted once, for the first reason in this order. */
enum class ResidualCorpusExclusion {

    /** The host of the row is not OPENAPS_SMB, or is unknown. */
    NOT_OPENAPS_SMB_HOST,

    /** The feature schema version of the row is not 1. */
    NOT_FEATURE_SCHEMA_V1,

    /** A VALUE row (`headMode = VALUE`). */
    NOT_RESIDUAL_HEAD,

    /** Baseline unknown or not finite: no cap and no hypo veto can be computed (spec 6 section 5.1). */
    NO_BASELINE,

    // No label (spec 6 sections 4.2, 4.3 and 5.1): the row does not enter the corpus.
    NO_OUTCOME_BG30,
    NO_PREDICTION_BG30,

    /** ISF used unknown, not finite, or 0 or less. */
    NO_ISF,

    /** Every input is there but [ResidualLabel.compute] still gives no label (the result is not finite). */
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

    /** F9: the decided dose stored with the row is not finite, below 0 or above 15 U. */
    LABEL_ABERRANT,

    /** F10. */
    SENSOR_WARMUP,

    /** F11: carbs, a normal bolus or a temporary target in the 30 minutes of the label. */
    LABEL_WINDOW_DISTURBED,
}

/**
 * The RESIDUAL corpus: [rows] to encode, and how many samples were left out, by reason.
 * [rowsInTable] is written in the header (journal counter `rows_in_table`).
 */
data class ResidualCorpus(
    val rows: List<CorpusRow>,
    val excluded: Map<ResidualCorpusExclusion, Int>,
    val rowsInTable: Int,
) {

    val excludedTotal: Int get() = excluded.values.sum()

    /** The buffer for `aimi_ml_train_start`: schema `aimi-smb-core-v1`, head RESIDUAL. */
    fun encode(hostId: String): ByteArray =
        CorpusEncoder.encode(CorpusSchema.SMB_CORE_V1, CorpusHeadMode.RESIDUAL, hostId, rowsInTable, rows)
}

/**
 * Builds the training corpus of the RESIDUAL head (host OPENAPS_SMB, spec 6 sections 4.2 to 4.4
 * and 5.1) from stored samples. Pure, no I/O, never throws.
 *
 * What Kotlin does, and what it leaves to the Rust training on purpose (no rule is done twice):
 *
 * - **Here:** keep the OPENAPS_SMB rows of feature schema version 1 with `headMode = RESIDUAL`;
 *   require the baseline (spec 6 section 5.1); compute the label with [ResidualLabel] (the only
 *   implementation of the formula) and leave out a row without label; leave out the rows of
 *   filters F1, F4, F5, F8, F9, F10 and F11; build the 20 features with [SmbFeatureVector.row],
 *   the same function as the call; write the shadow and ML-influenced markers.
 * - **Rust (`pipeline.rs`), not here:** the time window and regime washout (step 2); rows rebuilt
 *   from treatments (`rows_reconstructed_treatments_excluded`) and the cap on rebuilt rows
 *   (step 3, so RECONSTRUCTED_BDD rows are kept here); NaN or infinite values and out-of-domain
 *   values (step 4, kept raw here); rows with a missing required feature (`REQUIRED_FEATURES` bit
 *   cleared here, counted `clean_incomplete_excluded`); `baselineFormulaVersion` homogeneity;
 *   the rows with a marker (counted `label_shadow_excluded` and `label_ml_influenced_excluded`);
 *   the `|y| > 1.0 U` outlier rule (`label_outlier_excluded`); the balance of zeros (step 7).
 *
 * Filter F6 (SMB shadow) becomes the [CorpusMarker.SHADOW] marker. The ML rule of spec 6 section
 * 4.3 becomes the [CorpusMarker.ML_INFLUENCED] marker ([isMlInfluenced]): the Rust training then
 * counts it under the name the spec gives, `label_ml_influenced_excluded`. Filter F2 always comes
 * with a missing outcome, so it is counted as [ResidualCorpusExclusion.NO_OUTCOME_BG30].
 */
object ResidualCorpusBuilder {

    /** Spec 6 section 4.3: an ML row with `|a(t)|` above this value is influenced by the model. */
    const val ML_INFLUENCE_THRESHOLD_U = 0.005

    /** @param rowsInTable rows of the table before this filter. Default: every sample given. */
    fun build(samples: List<ResidualCorpusSample>, rowsInTable: Int = samples.size): ResidualCorpus {
        val rows = ArrayList<CorpusRow>(samples.size)
        val excluded = LinkedHashMap<ResidualCorpusExclusion, Int>()
        for (sample in samples) {
            when (val check = check(sample)) {
                is Check.Excluded -> excluded[check.reason] = (excluded[check.reason] ?: 0) + 1
                is Check.Kept     -> rows += row(sample, check.label)
            }
        }
        rows.sortWith(compareBy<CorpusRow>({ it.timestampMs }, { it.rowId }))
        return ResidualCorpus(rows = rows, excluded = excluded, rowsInTable = rowsInTable)
    }

    /**
     * True when the ACTIVE model changed the insulin of the tick enough to change the outcome BG,
     * so the label is not the error of the host prediction alone (spec 6 section 4.3):
     * - `decisionOrigin` is ML and `|a(t)|` is above [ML_INFLUENCE_THRESHOLD_U];
     * - `decisionOrigin` is ML and `a(t)` is unknown or not finite: on the safe side, influenced;
     * - `decisionOrigin` is UNKNOWN: we cannot prove the model did not decide, so influenced.
     *
     * Any other origin is not influenced: there `a(t)` is 0 by construction (no model answer was used).
     */
    fun isMlInfluenced(sample: ResidualCorpusSample): Boolean = isMlInfluenced(sample.decisionOrigin, sample.appliedAdjustmentU)

    /**
     * The rule of [isMlInfluenced] for a tick that is not a corpus sample: [origin] is who decided the
     * dose, [appliedAdjustmentU] is the adjustment `a(t)` of the ACTIVE model that the host really
     * used, in U (null = unknown). The shadow evaluation ([ResidualShadowEvidenceBuilder]) uses it too,
     * so the corpus and the shadow error leave out the same ticks.
     */
    fun isMlInfluenced(origin: SampleDecisionOrigin, appliedAdjustmentU: Double?): Boolean = when (origin) {
        SampleDecisionOrigin.UNKNOWN -> true
        SampleDecisionOrigin.ML      -> appliedAdjustmentU == null || !appliedAdjustmentU.isFinite() || abs(appliedAdjustmentU) > ML_INFLUENCE_THRESHOLD_U
        else                         -> false
    }

    /** The result of [check]: the first reason to leave a sample out, or its label. */
    private sealed interface Check {

        data class Excluded(val reason: ResidualCorpusExclusion) : Check
        data class Kept(val label: Double) : Check
    }

    /** Runs every exclusion rule in the order of [ResidualCorpusExclusion] and computes the label once. */
    private fun check(sample: ResidualCorpusSample): Check {
        exclusionBeforeLabel(sample)?.let { return Check.Excluded(it) }
        val label = ResidualLabel.compute(
            outcomeBg30Mgdl = sample.outcomeBg30Mgdl,
            predBg30Mgdl = sample.predBg30Mgdl,
            sensUsedMgdlPerU = sample.tick.sensUsedMgdlPerU,
        ) ?: return Check.Excluded(ResidualCorpusExclusion.LABEL_NOT_COMPUTABLE)
        exclusionFromFlags(sample.exclusionFlags)?.let { return Check.Excluded(it) }
        return Check.Kept(label)
    }

    /** Host, schema, head, baseline and the inputs of the label. */
    private fun exclusionBeforeLabel(sample: ResidualCorpusSample): ResidualCorpusExclusion? {
        val sens = sample.tick.sensUsedMgdlPerU
        return when {
            sample.hostId != BootstrapHosts.OPENAPS_SMB -> ResidualCorpusExclusion.NOT_OPENAPS_SMB_HOST
            sample.featureSchemaVersion != SmbFeatureSchemaV1.SCHEMA_VERSION -> ResidualCorpusExclusion.NOT_FEATURE_SCHEMA_V1
            sample.valueHead -> ResidualCorpusExclusion.NOT_RESIDUAL_HEAD
            sample.baselineSmbU == null || !sample.baselineSmbU.isFinite() -> ResidualCorpusExclusion.NO_BASELINE
            sample.outcomeBg30Mgdl == null || !sample.outcomeBg30Mgdl.isFinite() -> ResidualCorpusExclusion.NO_OUTCOME_BG30
            sample.predBg30Mgdl == null || !sample.predBg30Mgdl.isFinite() -> ResidualCorpusExclusion.NO_PREDICTION_BG30
            sens == null || !sens.isFinite() || sens <= 0.0 -> ResidualCorpusExclusion.NO_ISF
            else -> null
        }
    }

    /** Filters F1, F4, F5, F8, F9, F10 and F11, in that order. */
    private fun exclusionFromFlags(flags: Int): ResidualCorpusExclusion? = when {
        flags and ExclusionFlags.F1_CGM_GAP != 0 -> ResidualCorpusExclusion.CGM_GAP
        flags and ExclusionFlags.F4_OPEN_LOOP_OR_SUSPENDED != 0 -> ResidualCorpusExclusion.OPEN_LOOP_OR_SUSPENDED
        flags and ExclusionFlags.F5_TDD != 0 -> ResidualCorpusExclusion.TDD_NOT_RELIABLE
        flags and ExclusionFlags.F8_BG_RANGE != 0 -> ResidualCorpusExclusion.BG_OUT_OF_RANGE
        flags and ExclusionFlags.F9_LABEL_ABERRANT != 0 -> ResidualCorpusExclusion.LABEL_ABERRANT
        flags and ExclusionFlags.F10_SENSOR_WARMUP != 0 -> ResidualCorpusExclusion.SENSOR_WARMUP
        flags and ExclusionFlags.F11_LABEL_WINDOW_DISTURBED != 0 -> ResidualCorpusExclusion.LABEL_WINDOW_DISTURBED
        else -> null
    }

    /** A kept sample always has a finite baseline ([exclusionBeforeLabel]). */
    private fun row(sample: ResidualCorpusSample, label: Double): CorpusRow {
        val built = SmbFeatureVector.row(sample.tick)
        var presence = CorpusPresence.LABEL or CorpusPresence.BASELINE
        if (built.faults.none { it.reason == SmbFallBackReason.REQUIRED_FEATURE_MISSING }) {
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
            baseline = sample.baselineSmbU ?: 0.0,
            presence = presence,
            regimeId = sample.regimeId,
            markers = markers,
            baselineFormulaVersion = sample.baselineFormulaVersion,
            provenance = sample.provenance,
        )
    }
}
