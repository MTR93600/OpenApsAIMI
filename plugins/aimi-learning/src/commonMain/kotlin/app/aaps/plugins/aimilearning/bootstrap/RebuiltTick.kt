// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import app.aaps.plugins.aimilearning.training.TrainRunConstants

/** The curve the +30 min prediction was read on. Same names as `MlPredCurve` in core:interfaces. */
enum class RebuiltPredCurve { IOB, COB, UAM, ZT, HOST_DEFINED }

/**
 * What the ML plugin did to the dose of a stored run (spec 6 section 4.3). The native row of the same
 * tick says the same with `decisionOrigin`, `phase` and `predictedActiveU`.
 */
sealed interface RebuiltMlUse {

    /** No plugin answer changed the dose: the historical loop decided alone. */
    data object None : RebuiltMlUse

    /**
     * The host added the adjustment [adjustmentU] of the ACTIVE model [modelId] to its baseline.
     * [adjustmentU] is null when the logged value cannot be read: the corpus then counts the row as
     * influenced, on the safe side.
     */
    data class Applied(val adjustmentU: Double?, val modelId: String?) : RebuiltMlUse

    /** The run cannot tell if a plugin answer was used. The corpus counts the row as influenced. */
    data object Unknown : RebuiltMlUse
}

/**
 * One loop run rebuilt from the database, before the plugin rules (TDD, context, filters, corpus)
 * are added by `NativeSampleEnricher`. Same meaning as the native sample of the same host
 * (spec 6 section 3.2), with the differences of spec 6 section 4.5 (deltas from raw values, TDD
 * computed again). A null value always means "unknown", never 0.
 *
 * [labelSmbU] is the SMB the loop decided (`resultJson.units`, spec 1 section 5), as it is stored:
 * it can be NaN or out of range, so that filter F9 sees it. [labelPresent] is false when the field
 * was missing from the JSON.
 */
data class RebuiltTick(
    val apsResultId: Long,
    val hostId: String,
    val timestamp: Long,
    val utcOffset: Long,
    val bgMgdl: Double,
    /** Time of the reading behind [bgMgdl]. The outcome is matched on this time (spec 6 section 3.2). */
    val bgTimestampMs: Long,
    val deltaMgdl5m: Double?,
    val shortAvgDeltaMgdl5m: Double?,
    val longAvgDeltaMgdl5m: Double?,
    val iobU: Double?,
    val cobG: Double?,
    val targetBgMgdl: Double?,
    val sensUsedMgdlPerU: Double?,
    val sensitivityRatio: Double?,
    /** Local hour from `timestamp + utcOffset` of the run (spec 1 section 3.3, F14). */
    val hourOfDay: Int,
    /** 1 on a local Saturday or Sunday, else 0 (F15). */
    val isWeekend: Int,
    val profileIsfMgdlPerU: Double?,
    val profileIcGPerU: Double?,
    val profileBasalUPerH: Double?,
    val insulinEndHours: Double?,
    val eventualBgMgdl: Double?,
    val predBg30Mgdl: Double?,
    val predCurve: RebuiltPredCurve?,
    /**
     * The baseline of the row, with its version in [baselineFormulaVersion]: the exact host baseline
     * for OpenAPS SMB ([TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION]), the proxy formula of
     * spec 1 section 3.6 for AIMI ([BootstrapVersions.PROXY_BASELINE_FORMULA_VERSION]). The RESIDUAL
     * label does not use it: it is for the cap and the hypo veto.
     */
    val baselineSmbU: Double?,
    val baselineFormulaVersion: Int,
    val adjustmentCapU: Double?,
    val maxIobU: Double?,
    val smbIntervalMin: Int?,
    val labelSmbU: Double?,
    val labelPresent: Boolean,
    val outcomeBg30Mgdl: Double?,
    val outcomeTimestampMs: Long?,
    /** True when the deltas were computed again from the readings (no stored glucose status). */
    val deltasRecalculated: Boolean,
    val mlUse: RebuiltMlUse,
)

/** Why a run gives no row at all (spec 1 section 3.9). Every other gap only degrades the row. */
enum class RejectReason {

    /** `resultJson` missing or not readable: no label, no prediction, no row (`rowsRejectedNoResultJson`). */
    NO_RESULT_JSON,

    /** No BG in the result, in the glucose status, nor a reading within 2.5 min (`rowsRejectedNoBg`). */
    NO_BG,

    /**
     * The host baseline of this run cannot be rebuilt exactly (`rowsRejectedNoHostBaseline`). Only for a
     * host whose rows carry the host baseline version ([TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION]).
     * The row is dropped, not given the proxy formula: a row of another baseline version in the
     * middle of the host rows would cut the regime (D7-16) at every such row, and the training drops
     * it anyway.
     */
    NO_EXACT_HOST_BASELINE,
}

/** The result of reading one run. */
sealed class ReadResult {

    data class Rebuilt(val tick: RebuiltTick) : ReadResult()

    data class Rejected(val reason: RejectReason) : ReadResult()
}
