package app.aaps.core.interfaces.aps.ml

/**
 * Storage of the AIMI ML plugin samples (table aimiMlSamples). Implemented by the database layer,
 * used by the ML plugin only. Writing happens off the loop tick.
 */
interface MlSampleStore {

    /** Writes the samples. One already stored for the same (timestamp, provenance) is skipped. Returns how many were new. */
    suspend fun insertSamples(samples: List<MlSample>): Int

    suspend fun countSamples(hostId: String): Int

    /**
     * Counters for the status screen of the plugin (spec 6 section 5 bis.2), over the samples of
     * [hostId] with provenance [MlSample.Provenance.NATIVE] only: the rows recorded live by this
     * phone. Imported rows (bootstrap, `MlBootstrapRunner`) are not counted here.
     * [MlHostSampleStats.recent] counts the same things over the samples taken at or after [recentSinceMs].
     */
    suspend fun hostStats(hostId: String, recentSinceMs: Long): MlHostSampleStats
}

/**
 * Counters over a set of native samples of one host.
 *
 * "Usable" means in the residual corpus (`inResidualCorpus = 1`): the sample passed every filter.
 * "Dosed" means a usable sample where the host really gave an SMB (`deliveredSmbU > 0`).
 * "Outside a declared meal" means a dosed sample with a known context that is not
 * [MlSample.ContextCode.MEAL_ANNOUNCED]. A sample with no context is never counted as outside a meal.
 * [collectionDays] is the number of different local calendar days (`timestamp + utcOffset`) that
 * have at least one sample. [firstSampleMs] and [lastSampleMs] are null when there is no sample.
 */
data class MlSampleCounts(
    val samples: Int,
    val usableSamples: Int,
    val usableDosedSamples: Int,
    val usableDosedOutsideMealSamples: Int,
    val collectionDays: Int,
    val firstSampleMs: Long?,
    val lastSampleMs: Long?,
)

/**
 * The samples of one host in one context (spec 1 section 6.3), with the numbers the coverage rule needs:
 * [usableSamples] is `corpusRows` and [usableLabelNonZero] is `corpusLabelNonZero` (`labelSmbU > 0`).
 */
data class MlContextCounts(
    val context: MlSample.ContextCode,
    val samples: Int,
    val usableSamples: Int,
    val usableLabelNonZero: Int,
)

/**
 * Everything the status screen reads for one host. [contexts] has one entry per context that has at
 * least one sample; a context that is missing has no sample at all.
 */
data class MlHostSampleStats(
    val hostId: String,
    val all: MlSampleCounts,
    val recent: MlSampleCounts,
    val contexts: List<MlContextCounts>,
)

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
