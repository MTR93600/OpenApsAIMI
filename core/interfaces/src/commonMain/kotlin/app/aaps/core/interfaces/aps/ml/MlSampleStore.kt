package app.aaps.core.interfaces.aps.ml

/**
 * Storage of the AIMI ML plugin samples (table aimiMlSamples). Implemented by the database layer,
 * used by the ML plugin only. Writing happens off the loop tick.
 */
interface MlSampleStore {

    /** Writes the samples. One already stored for the same (timestamp, provenance) is skipped. Returns how many were new. */
    suspend fun insertSamples(samples: List<MlSample>): Int

    /**
     * Writes the samples as pending rows: the tick is known, its result is not (`resolvedAtMs` null).
     * Returns the row id of each sample, in the same order, or null for a sample that was skipped
     * because a row with the same (timestamp, provenance) is already stored. A pending row is
     * completed later, once, with [completeSamples].
     */
    suspend fun insertPendingSamples(samples: List<MlSample>): List<Long?>

    /**
     * Completes pending rows, each once: only the result fields of [MlSampleCompletion] are written,
     * and only on a row that is still pending. A row that is already resolved, or that does not
     * exist, is left as it is. All in one transaction. Returns how many rows were completed.
     */
    suspend fun completeSamples(completions: List<MlSampleCompletion>): Int

    /**
     * Clears [bit] of `exclusionFlags` on the resolved rows [rowIds]. Nothing else of the row is
     * changed, and a pending row is left as it is. For a filter that was wrong when the rows were
     * completed: the rows are kept and only the wrong bit goes. All in one transaction. Returns how
     * many rows were updated.
     */
    suspend fun clearExclusionBit(rowIds: List<Long>, bit: Int): Int

    /**
     * One page of the pending native rows (`resolvedAtMs` null, provenance NATIVE) of every host,
     * sorted by timestamp, then by row id: at most [limit] rows, all after [after] in that order
     * (from the start when [after] is null). For the capture, which completes the rows it lost from
     * memory. Off the loop tick.
     */
    suspend fun loadPendingSamples(after: MlSampleRow?, limit: Int): List<MlSampleRow>

    /** The time of the oldest pending native row of [hostId], or null when none is pending. */
    suspend fun oldestPendingMs(hostId: String): Long?

    /**
     * Counters for the status screen of the plugin (spec 6 section 5 bis.2), over the samples of
     * [hostId] with provenance [MlSample.Provenance.NATIVE] only: the rows recorded live by this
     * phone. Imported rows (bootstrap, `MlBootstrapRunner`) are not counted here. Pending rows
     * (`resolvedAtMs` null) are not counted either: they are only in [MlHostSampleStats.pendingSamples].
     * [MlHostSampleStats.recent] counts the same things over the samples taken at or after [recentSinceMs].
     */
    suspend fun hostStats(hostId: String, recentSinceMs: Long): MlHostSampleStats

    /**
     * A few columns of every stored sample with a timestamp in [fromMs]..[toMs] (both included), of
     * every host and every provenance, sorted by timestamp, then by row id. For the regime timeline
     * of the training, which must see the rows of every host. Only small rows: a window of 90 days
     * can hold more than 100 000 of them.
     */
    suspend fun loadRegimeRows(fromMs: Long, toMs: Long): List<MlSampleRegimeRow>

    /**
     * One page of the samples of [hostId] with a timestamp in [fromMs]..[toMs] (both included),
     * sorted by timestamp, then by row id: at most [limit] rows, all after [after] in that order
     * (from the start of the window when [after] is null). Give the last row of a page as [after] to
     * read the next page. A page with fewer than [limit] rows is the last one. For the training,
     * off the loop tick, so the whole window is never in memory at once.
     */
    suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow>
}

/** A stored sample with the `id` of its row. The row id is the second sort key of the training corpus. */
data class MlSampleRow(val rowId: Long, val sample: MlSample)

/** The columns of a stored sample that the regime timeline needs, with the `id` of its row. */
data class MlSampleRegimeRow(
    val rowId: Long,
    val timestamp: Long,
    val hostId: String?,
    val baselineFormulaVersion: Int,
    val provenance: MlSample.Provenance,
)

/**
 * Counters over a set of native samples of one host.
 *
 * "Usable" means in the residual corpus (`inResidualCorpus = 1`): the sample passed every filter.
 * "Dosed" means a usable sample where the host really gave an SMB (`deliveredSmbU > 0`).
 * "Outside a meal" (spec 7 section 5) means a dosed sample with no meal signal in the 120 minutes
 * before the tick: [MlSample.mealSignalAgeMin] is 120 or more. A sample whose meal signal is unknown
 * (null, for example a row written before database 38) keeps the old rule: a known context that is
 * not [MlSample.ContextCode.MEAL_ANNOUNCED]. A sample with neither is never counted as outside a meal.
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
 * least one sample; a context that is missing has no sample at all. [pendingSamples] is the number
 * of native rows of the host that wait for their result (the BG 30 minutes later): they are in no
 * other counter.
 */
data class MlHostSampleStats(
    val hostId: String,
    val all: MlSampleCounts,
    val recent: MlSampleCounts,
    val contexts: List<MlContextCounts>,
    val pendingSamples: Int = 0,
)

/**
 * The result fields of a pending row (see [MlSampleStore.completeSamples]). Every other column keeps
 * what was written with the tick. A null value means "unknown", like in [MlSample], with one
 * exception: a null [deliveredSmbU] keeps the value already stored, so a delivered SMB written with
 * the tick is never erased by a completion that does not know it.
 */
data class MlSampleCompletion(
    val rowId: Long,
    val resolvedAtMs: Long,
    val deliveredSmbU: Double?,
    val outcomeBg30Mgdl: Double?,
    val outcomeTimestampMs: Long?,
    val labelSmbU: Double?,
    val tdd7dPerHour: Double?,
    val tdd2dPerHour: Double?,
    val tddDailyPerHour: Double?,
    val tdd24hPerHour: Double?,
    val lastCarbAgeMin: Int?,
    val contextCode: MlSample.ContextCode?,
    val regimeFlags: Int,
    val exclusionFlags: Int,
    val inResidualCorpus: Int,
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
    /** When the result of the tick was written. Null = pending row: the tick is stored, its result is not known yet. */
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
    // Spec 7 section 6 (database 38).
    val headMode: MlHeadMode = MlHeadMode.RESIDUAL,
    /** Full SMB proposed by a VALUE model on this tick (shadow or active), in U. null = no answer. */
    val pluginValueU: Double? = null,
    /**
     * The outcome code of the serving path on this tick, for example `answered_trial`,
     * `answered_active` or `baseline_zero`. Null when the host does not report one.
     *
     * The only field that says which way the path went. A direct trial and an ordinary ACTIVE run
     * write the same phase, the same decision origin, a value and a model id; nothing else tells
     * them apart, and the trial is the one the stage 0 cap does not bound.
     */
    val tickOutcome: String? = null,
    val steps5m: Int? = null,
    val steps10m: Int? = null,
    val steps15m: Int? = null,
    val steps30m: Int? = null,
    val steps60m: Int? = null,
    val steps180m: Int? = null,
    /** 1 when a source of steps really gave the values above, else 0. */
    val stepsAvailable: Int = 0,
    val mealSignalKind: MlMealSignal? = null,
    val mealSignalTag: String? = null,
    /** Same meaning as [MlSmbRequest.mealSignalAgeMin]: 0 to 119, 120 = none in the window, null = unknown. */
    val mealSignalAgeMin: Int? = null,
) {

    enum class Provenance { NATIVE, RECONSTRUCTED_BDD, RECONSTRUCTED_TREATMENTS }
    enum class Phase { BASELINE, SHADOW, ACTIVE }
    enum class DecisionOrigin { HISTORICAL_LOOP, BASELINE, ML, SHADOW_BASELINE, MANUAL, UNKNOWN }
    enum class LabelKind { DECIDED, PRE_CAP }
    enum class ContextCode { POST_HYPO, MEAL_ANNOUNCED, HYPER_CORRECTION, UNANNOUNCED_RISE, NIGHT, OTHER }
}
