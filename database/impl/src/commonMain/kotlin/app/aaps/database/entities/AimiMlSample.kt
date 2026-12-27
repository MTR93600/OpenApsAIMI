// Plugin ML AIMI - MTRDIAB
package app.aaps.database.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import app.aaps.database.entities.interfaces.DBEntry
import app.aaps.database.entities.interfaces.DBEntryWithTime

/**
 * One training sample of the AIMI ML plugin: one loop tick of one host algorithm, with its
 * features, the host baseline, the prediction at +30 min and the BG seen at +30 min.
 * See docs/aimi-ml-plugin: spec 1 section 2, amended by spec 6 section 5.1.
 *
 * Not traceable on purpose: a sample is derived data, never synced to Nightscout, never edited.
 * The table is NOT in the AAPS cleanup or vacuum trim: the plugin purges it itself (spec 1, 2.6).
 * A null value always means "unknown", never 0.
 */
@Entity(
    tableName = TABLE_AIMI_ML_SAMPLES,
    indices = [
        Index(value = ["timestamp", "provenance"], unique = true),
        Index(value = ["inResidualCorpus", "timestamp"]),
        Index(value = ["phase", "timestamp"])
    ]
)
data class AimiMlSample(
    @PrimaryKey(autoGenerate = true)
    override var id: Long = 0,
    override var timestamp: Long,
    override var utcOffset: Long = defaultUtcOffset(timestamp),
    var apsResultId: Long? = null,
    /** Host id (spec 6, rule A1). Null only for degraded-mode rows. */
    var algorithm: String? = null,
    var schemaVersion: Int = 1,
    var provenance: Provenance,
    var reconstructionVersion: Int? = null,
    var phase: Phase,
    var decisionOrigin: DecisionOrigin,
    var contextCode: ContextCode? = null,
    var createdAtMs: Long,
    var resolvedAtMs: Long? = null,
    // Features F01..F20 (SmbFeatureSchemaV1)
    var bgMgdl: Double,
    var deltaMgdl5m: Double? = null,
    var shortAvgDeltaMgdl5m: Double? = null,
    var longAvgDeltaMgdl5m: Double? = null,
    var iobU: Double? = null,
    var cobG: Double? = null,
    var targetBgMgdl: Double? = null,
    var sensUsedMgdlPerU: Double? = null,
    var sensitivityRatio: Double? = null,
    var tdd7dPerHour: Double? = null,
    var tdd2dPerHour: Double? = null,
    var tddDailyPerHour: Double? = null,
    var tdd24hPerHour: Double? = null,
    var hourOfDay: Int,
    var isWeekend: Int,
    var lastCarbAgeMin: Int? = null,
    var profileIsfMgdlPerU: Double? = null,
    var profileIcGPerU: Double? = null,
    var profileBasalUPerH: Double? = null,
    var insulinEndHours: Double? = null,
    // Baseline, prediction, model outputs, bounds
    var eventualBgMgdl: Double? = null,
    var predBg30Mgdl: Double? = null,
    var predCurve: PredCurve? = null,
    var baselineSmbU: Double? = null,
    /** Version of the host baseline: 1 = proxy formula (imported rows), else the host version. */
    var baselineFormulaVersion: Int = 1,
    var adjustmentCapU: Double? = null,
    /** a(t) really applied by the active model. Null = no active model, never 0. */
    var predictedActiveU: Double? = null,
    var activeModelId: String? = null,
    var predictedShadowU: Double? = null,
    var shadowModelId: String? = null,
    var maxIobU: Double? = null,
    var maxSmbU: Double? = null,
    var smbIntervalMin: Int? = null,
    // Host decision (audit) and outcome
    var labelSmbU: Double? = null,
    var labelKind: LabelKind = LabelKind.DECIDED,
    var deliveredSmbU: Double? = null,
    var outcomeBg30Mgdl: Double? = null,
    var outcomeTimestampMs: Long? = null,
    // Regime, filters, corpus
    var regimeFlags: Int = 0,
    var exclusionFlags: Int = 0,
    var inResidualCorpus: Int = 0,
    // Added in version 38 (spec 7 section 6). Keep them last and in this order: the migration adds
    // them with ALTER TABLE, which appends each column at the end of the table.
    /** Head the host asked for. Rows from before version 38 are RESIDUAL. */
    var headMode: HeadMode = HeadMode.RESIDUAL,
    /** Full SMB proposed by a VALUE model on this tick, in U (spec 7 section 2.2). Null = no answer, never 0. */
    var pluginValueU: Double? = null,
    /** Steps over the last 5 ... 180 minutes. Null = unknown, never 0 steps. */
    var steps5m: Int? = null,
    var steps10m: Int? = null,
    var steps15m: Int? = null,
    var steps30m: Int? = null,
    var steps60m: Int? = null,
    var steps180m: Int? = null,
    /** 1 when a source of steps really gave the values above, else 0. */
    var stepsAvailable: Int = 0,
    /** Kind of the last meal signal of the last 120 minutes, null when there was none or it is unknown. */
    var mealSignalKind: MealSignal? = null,
    /** Name of the AIMI meal mode for [MealSignal.MEAL_MODE], else null. */
    var mealSignalTag: String? = null,
    /**
     * Minutes from the last meal signal to the tick: 0 to 119 for a signal, 120 when the host looked
     * and found none, null when unknown (rows from before version 38, or a host that does not look).
     */
    var mealSignalAgeMin: Int? = null,
    /**
     * The outcome code of the serving path on this tick, for example `answered_trial`,
     * `answered_active`, `answered_shadow` or `baseline_zero`. Null for a row written before version
     * 39, or by a host that does not report one.
     *
     * It is the only field that says WHICH WAY the plugin answered. Without it a direct-trial row
     * and an ordinary ACTIVE row are identical: both carry `phase = ACTIVE`, `decisionOrigin = ML`,
     * a `pluginValueU` and an `activeModelId`, while only the first is unbounded by the stage 0 cap.
     * Measuring a trial was impossible for exactly this reason, and so was telling a row that
     * contradicts the code from one that does not.
     */
    var tickOutcome: String? = null
) : DBEntry, DBEntryWithTime {

    // The names below are stored as text: never rename a value.
    enum class Provenance { NATIVE, RECONSTRUCTED_BDD, RECONSTRUCTED_TREATMENTS }
    enum class Phase { BASELINE, SHADOW, ACTIVE }
    enum class DecisionOrigin { HISTORICAL_LOOP, BASELINE, ML, SHADOW_BASELINE, MANUAL, UNKNOWN }
    enum class LabelKind { DECIDED, PRE_CAP }
    enum class ContextCode { POST_HYPO, MEAL_ANNOUNCED, HYPER_CORRECTION, UNANNOUNCED_RISE, NIGHT, OTHER }
    enum class PredCurve { IOB, COB, UAM, ZT, HOST_DEFINED }
    enum class HeadMode { RESIDUAL, VALUE }
    enum class MealSignal { CARBS, MEAL_MODE, UAM_DETECTED }
}
