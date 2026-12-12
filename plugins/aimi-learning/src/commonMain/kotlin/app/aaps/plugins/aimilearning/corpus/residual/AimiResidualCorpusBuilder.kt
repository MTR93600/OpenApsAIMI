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
import app.aaps.plugins.aimilearning.corpus.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.inference.AimiUamFeatureVector
import app.aaps.plugins.aimilearning.inference.AimiUamTickValues
import app.aaps.plugins.aimilearning.inference.ValueFallBackReason
import app.aaps.plugins.aimilearning.label.ResidualLabel
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1

/**
 * One stored AIMI sample, as the AIMI RESIDUAL corpus needs it (spec 7 D7-18). Pure input type:
 * `:plugins:ml` maps its stored row to it. A null value always means "unknown", never 0.
 */
data class AimiResidualCorpusSample(
    /** Row id of the table: second sort key of the corpus, after [timestampMs]. */
    val rowId: Long,
    val timestampMs: Long,
    /** Host of the row (`hostId`). Only [BootstrapHosts.AIMI] rows enter this corpus. null = unknown. */
    val hostId: String?,
    /** Feature schema version of the row. Only [AimiUamFeatureSchemaV1.SCHEMA_VERSION] enters the corpus. */
    val featureSchemaVersion: Int,
    val provenance: CorpusProvenance,
    /** The feature values of the tick. The ISF used ([AimiUamTickValues.sensUsedMgdlPerU]) is also the ISF of the label. */
    val tick: AimiUamTickValues,
    val outcomeBg30Mgdl: Double?,
    val predBg30Mgdl: Double?,
    /** The host baseline `B(t)`: the UAM model output of the tick. Needed for the cap and the hypo veto. */
    val baselineSmbU: Double?,
    /** maxSMB of the tick: with [baselineSmbU] it gives the adjustment the model applied ([AimiResidualCorpusBuilder.appliedAdjustmentU]). */
    val maxSmbU: Double?,
    val baselineFormulaVersion: Int,
    /** `exclusionFlags` of the sample ([ExclusionFlags]). */
    val exclusionFlags: Int,
    /** Who decided the dose of this tick (`decisionOrigin`). */
    val decisionOrigin: SampleDecisionOrigin,
    /** The value the plugin gave AIMI on this tick (stored `pluginValueU`), in U. null = no answer. */
    val pluginValueU: Double?,
    /** Regime id of the row: a change of id between two rows in time order is a regime event (spec 2 step 2). */
    val regimeId: Int,
    /** True when the regime of the row is not coherent with the current regime (spec 7 D7-17). */
    val regimeIncoherent: Boolean = false,
)

/** Why a sample is not in the AIMI RESIDUAL corpus. Each excluded sample is counted once, for the first reason in this order. */
enum class AimiResidualCorpusExclusion {

    /** The host of the row is not AIMI, or is unknown. */
    NOT_AIMI_HOST,

    /** The feature schema version of the row is not 1. */
    NOT_FEATURE_SCHEMA_V1,

    /** Baseline (UAM model output) unknown or not finite: no cap and no hypo veto can be computed. */
    NO_BASELINE,

    // No label: the row does not enter the corpus.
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

    /** F10. */
    SENSOR_WARMUP,

    /** F11: carbs, a normal bolus or a temporary target in the 30 minutes of the label. */
    LABEL_WINDOW_DISTURBED,
}

/** The AIMI RESIDUAL corpus: [rows] to encode, and how many samples were left out, by reason. */
data class AimiResidualCorpus(
    val rows: List<CorpusRow>,
    val excluded: Map<AimiResidualCorpusExclusion, Int>,
    val rowsInTable: Int,
) {

    val excludedTotal: Int get() = excluded.values.sum()

    /** The buffer for `aimi_ml_train_start`: schema `aimi-uam-v1`, head RESIDUAL. */
    fun encode(hostId: String): ByteArray =
        CorpusEncoder.encode(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.RESIDUAL, hostId, rowsInTable, rows)
}

/**
 * Builds the training corpus of the AIMI RESIDUAL head (spec 7 D7-18) from stored samples: the
 * label of spec 6 ([ResidualLabel], the error of the AIMI prediction at 30 minutes in U) on the 28
 * `aimi-uam-v1` features. Pure, no I/O, never throws.
 *
 * - **Here:** keep the AIMI rows of feature schema version 1, whatever head mode the row was written
 *   with (the rows written before D7-18 say VALUE; the label only reads raw fields, so they are as
 *   good); require the baseline; compute the label with [ResidualLabel] and leave out a row without
 *   label; leave out the rows of filters F1, F4, F5, F8, F10 and F11; build the 28 features with
 *   [AimiUamFeatureVector.row], the same function as the call; write the markers.
 * - **Rust (`pipeline.rs`), not here:** the window, the regime washout, out-of-domain values, the
 *   rows with a marker, the `|y| > 1.0 U` outlier rule and the balance of zeros.
 *
 * Filter F9 is not read: on an AIMI row it judges `labelSmbU`, which holds the UAM model output, not
 * this label. Filter F6 (SMB shadow) becomes the [CorpusMarker.SHADOW] marker. A tick where the
 * ACTIVE model changed the dose by more than [ResidualCorpusBuilder.ML_INFLUENCE_THRESHOLD_U] gets
 * [CorpusMarker.ML_INFLUENCED] ([isMlInfluenced]).
 */
object AimiResidualCorpusBuilder {

    /** @param rowsInTable rows of the table before this filter. Default: every sample given. */
    fun build(samples: List<AimiResidualCorpusSample>, rowsInTable: Int = samples.size): AimiResidualCorpus {
        val rows = ArrayList<CorpusRow>(samples.size)
        val excluded = LinkedHashMap<AimiResidualCorpusExclusion, Int>()
        for (sample in samples) {
            when (val check = check(sample)) {
                is Check.Excluded -> excluded[check.reason] = (excluded[check.reason] ?: 0) + 1
                is Check.Kept     -> rows += row(sample, check.label)
            }
        }
        rows.sortWith(compareBy<CorpusRow>({ it.timestampMs }, { it.rowId }))
        return AimiResidualCorpus(rows = rows, excluded = excluded, rowsInTable = rowsInTable)
    }

    /**
     * The adjustment `a(t)` the ACTIVE model applied on an AIMI tick, in U, or null when it is not
     * known. AIMI receives the whole dose (`pluginValueU`), not the adjustment, and the plugin
     * composed it as `clamp(B + a ; 0 ; maxSMB)` with `B = clamp(UAM model ; 0 ; maxSMB)`. So
     * `a = pluginValueU - B`. Only an ML tick has one; any other origin gives null.
     */
    fun appliedAdjustmentU(origin: SampleDecisionOrigin, pluginValueU: Double?, baselineSmbU: Double?, maxSmbU: Double?): Double? {
        if (origin != SampleDecisionOrigin.ML) return null
        if (pluginValueU == null || baselineSmbU == null || maxSmbU == null) return null
        if (!pluginValueU.isFinite() || !baselineSmbU.isFinite() || !maxSmbU.isFinite() || maxSmbU < 0.0) return null
        return pluginValueU - baselineSmbU.coerceIn(0.0, maxSmbU)
    }

    /** The ML-influence rule of the corpus ([ResidualCorpusBuilder.isMlInfluenced]) on the adjustment of [appliedAdjustmentU]. */
    fun isMlInfluenced(sample: AimiResidualCorpusSample): Boolean =
        ResidualCorpusBuilder.isMlInfluenced(
            sample.decisionOrigin,
            appliedAdjustmentU(sample.decisionOrigin, sample.pluginValueU, sample.baselineSmbU, sample.maxSmbU),
        )

    private sealed interface Check {

        data class Excluded(val reason: AimiResidualCorpusExclusion) : Check
        data class Kept(val label: Double) : Check
    }

    private fun check(sample: AimiResidualCorpusSample): Check {
        exclusionBeforeLabel(sample)?.let { return Check.Excluded(it) }
        val label = ResidualLabel.compute(
            outcomeBg30Mgdl = sample.outcomeBg30Mgdl,
            predBg30Mgdl = sample.predBg30Mgdl,
            sensUsedMgdlPerU = sample.tick.sensUsedMgdlPerU,
        ) ?: return Check.Excluded(AimiResidualCorpusExclusion.LABEL_NOT_COMPUTABLE)
        exclusionFromFlags(sample.exclusionFlags)?.let { return Check.Excluded(it) }
        return Check.Kept(label)
    }

    private fun exclusionBeforeLabel(sample: AimiResidualCorpusSample): AimiResidualCorpusExclusion? {
        val sens = sample.tick.sensUsedMgdlPerU
        return when {
            sample.hostId != BootstrapHosts.AIMI -> AimiResidualCorpusExclusion.NOT_AIMI_HOST
            sample.featureSchemaVersion != AimiUamFeatureSchemaV1.SCHEMA_VERSION -> AimiResidualCorpusExclusion.NOT_FEATURE_SCHEMA_V1
            sample.baselineSmbU == null || !sample.baselineSmbU.isFinite() -> AimiResidualCorpusExclusion.NO_BASELINE
            sample.outcomeBg30Mgdl == null || !sample.outcomeBg30Mgdl.isFinite() -> AimiResidualCorpusExclusion.NO_OUTCOME_BG30
            sample.predBg30Mgdl == null || !sample.predBg30Mgdl.isFinite() -> AimiResidualCorpusExclusion.NO_PREDICTION_BG30
            sens == null || !sens.isFinite() || sens <= 0.0 -> AimiResidualCorpusExclusion.NO_ISF
            else -> null
        }
    }

    /**
     * Filters F1, F4, F5, F8, F10 and F11, in that order. Also read by the silent evaluation, so the
     * model is judged on the same kind of rows it was trained on.
     */
    fun exclusionFromFlags(flags: Int): AimiResidualCorpusExclusion? = when {
        flags and ExclusionFlags.F1_CGM_GAP != 0 -> AimiResidualCorpusExclusion.CGM_GAP
        flags and ExclusionFlags.F4_OPEN_LOOP_OR_SUSPENDED != 0 -> AimiResidualCorpusExclusion.OPEN_LOOP_OR_SUSPENDED
        flags and ExclusionFlags.F5_TDD != 0 -> AimiResidualCorpusExclusion.TDD_NOT_RELIABLE
        flags and ExclusionFlags.F8_BG_RANGE != 0 -> AimiResidualCorpusExclusion.BG_OUT_OF_RANGE
        flags and ExclusionFlags.F10_SENSOR_WARMUP != 0 -> AimiResidualCorpusExclusion.SENSOR_WARMUP
        flags and ExclusionFlags.F11_LABEL_WINDOW_DISTURBED != 0 -> AimiResidualCorpusExclusion.LABEL_WINDOW_DISTURBED
        else -> null
    }

    /** A kept sample always has a finite baseline ([exclusionBeforeLabel]). */
    private fun row(sample: AimiResidualCorpusSample, label: Double): CorpusRow {
        val built = AimiUamFeatureVector.row(sample.tick)
        var presence = CorpusPresence.LABEL or CorpusPresence.BASELINE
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
            baseline = sample.baselineSmbU ?: 0.0,
            presence = presence,
            regimeId = sample.regimeId,
            markers = markers,
            baselineFormulaVersion = sample.baselineFormulaVersion,
            provenance = sample.provenance,
        )
    }
}
