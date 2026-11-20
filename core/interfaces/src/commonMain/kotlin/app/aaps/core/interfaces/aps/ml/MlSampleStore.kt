package app.aaps.core.interfaces.aps.ml

/**
 * Storage of the AIMI ML plugin samples (table aimiMlSamples). Implemented by the database layer,
 * used by the ML plugin only. Writing happens off the loop tick.
 */
interface MlSampleStore {

    /** Writes the samples. One already stored for the same (timestamp, provenance) is skipped. Returns how many were new. */
    suspend fun insertSamples(samples: List<MlSample>): Int

    suspend fun countSamples(hostId: String): Int
}

/**
 * One stored sample. Same fields and same meaning as the database entity
 * (docs/aimi-ml-plugin: spec 1 section 2.2, amended by spec 6 section 5.1).
 * A null value always means "unknown", never 0.
 */
data class MlSample(
    val timestamp: Long,
    val utcOffset: Long,
    val apsResultId: Long? = null,
    val hostId: String?,
    val schemaVersion: Int = 1,
    val provenance: Provenance,
    val reconstructionVersion: Int? = null,
    val phase: Phase,
    val decisionOrigin: DecisionOrigin,
    val contextCode: ContextCode? = null,
    val createdAtMs: Long,
    val resolvedAtMs: Long? = null,
    val bgMgdl: Double,
    val deltaMgdl5m: Double? = null,
    val shortAvgDeltaMgdl5m: Double? = null,
    val longAvgDeltaMgdl5m: Double? = null,
    val iobU: Double? = null,
    val cobG: Double? = null,
    val targetBgMgdl: Double? = null,
    val sensUsedMgdlPerU: Double? = null,
    val sensitivityRatio: Double? = null,
    val tdd7dPerHour: Double? = null,
    val tdd2dPerHour: Double? = null,
    val tddDailyPerHour: Double? = null,
    val tdd24hPerHour: Double? = null,
    val hourOfDay: Int,
    val isWeekend: Int,
    val lastCarbAgeMin: Int? = null,
    val profileIsfMgdlPerU: Double? = null,
    val profileIcGPerU: Double? = null,
    val profileBasalUPerH: Double? = null,
    val insulinEndHours: Double? = null,
    val eventualBgMgdl: Double? = null,
    val predBg30Mgdl: Double? = null,
    val predCurve: MlPredCurve? = null,
    val baselineSmbU: Double? = null,
    val baselineFormulaVersion: Int,
    val adjustmentCapU: Double? = null,
    val predictedActiveU: Double? = null,
    val activeModelId: String? = null,
    val predictedShadowU: Double? = null,
    val shadowModelId: String? = null,
    val maxIobU: Double? = null,
    val maxSmbU: Double? = null,
    val smbIntervalMin: Int? = null,
    val labelSmbU: Double? = null,
    val labelKind: LabelKind,
    val deliveredSmbU: Double? = null,
    val outcomeBg30Mgdl: Double? = null,
    val outcomeTimestampMs: Long? = null,
    val regimeFlags: Int = 0,
    val exclusionFlags: Int = 0,
    val inResidualCorpus: Int = 0,
) {

    enum class Provenance { NATIVE, RECONSTRUCTED_BDD, RECONSTRUCTED_TREATMENTS }
    enum class Phase { BASELINE, SHADOW, ACTIVE }
    enum class DecisionOrigin { HISTORICAL_LOOP, BASELINE, ML, SHADOW_BASELINE, MANUAL, UNKNOWN }
    enum class LabelKind { DECIDED, PRE_CAP }
    enum class ContextCode { POST_HYPO, MEAL_ANNOUNCED, HYPER_CORRECTION, UNANNOUNCED_RISE, NIGHT, OTHER }
}
