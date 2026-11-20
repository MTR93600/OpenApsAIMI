// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap


/** The curve the +30 min prediction was read on. Same names as `MlPredCurve` in core:interfaces. */
enum class RebuiltPredCurve { IOB, COB, UAM, ZT, HOST_DEFINED }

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
    /** `BOOTSTRAP_PROXY_FORMULA` (spec 1 section 3.6). Only for the cap: the label does not use it. */
    val baselineSmbU: Double?,
    val adjustmentCapU: Double?,
    val maxIobU: Double?,
    val smbIntervalMin: Int?,
    val labelSmbU: Double?,
    val labelPresent: Boolean,
    val outcomeBg30Mgdl: Double?,
    val outcomeTimestampMs: Long?,
    /** True when the deltas were computed again from the readings (no stored glucose status). */
    val deltasRecalculated: Boolean,
)

/** Why a run gives no row at all (spec 1 section 3.9). Every other gap only degrades the row. */
enum class RejectReason {

    /** `resultJson` missing or not readable: no label, no prediction, no row (`rowsRejectedNoResultJson`). */
    NO_RESULT_JSON,

    /** No BG in the result, in the glucose status, nor a reading within 2.5 min (`rowsRejectedNoBg`). */
    NO_BG,
}

/** The result of reading one run. */
sealed class ReadResult {

    data class Rebuilt(val tick: RebuiltTick) : ReadResult()

    data class Rejected(val reason: RejectReason) : ReadResult()
}
