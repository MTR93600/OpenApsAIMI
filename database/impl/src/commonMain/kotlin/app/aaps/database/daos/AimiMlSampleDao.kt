// Plugin ML AIMI - MTRDIAB
package app.aaps.database.daos

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.aaps.database.entities.AimiMlSample
import app.aaps.database.entities.TABLE_AIMI_ML_SAMPLES

/**
 * Samples of the AIMI ML plugin (spec 1, section 2.9). No generic update. A native tick is first
 * written as a pending row (`resolvedAtMs` null); a pending row is completed once, on its result
 * fields only ([complete]). A resolved row is never rewritten. The counters below leave pending rows
 * out. Queries are added with the lot that first uses them.
 */
@Dao
internal interface AimiMlSampleDao {

    /** Idempotent: a sample with the same (timestamp, provenance) is ignored and returns -1. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(samples: List<AimiMlSample>): List<Long>

    @Query("SELECT COUNT(*) FROM $TABLE_AIMI_ML_SAMPLES WHERE algorithm = :algorithm")
    suspend fun countForAlgorithm(algorithm: String): Int

    /**
     * Counters of the native samples of [algorithm] taken at or after [since], for the status screen.
     * Always one row: with no sample the counts are 0 and the times are null.
     * A day is a local calendar day: (timestamp + utcOffset) divided by one day, in whole numbers.
     *
     * "Outside a meal" (spec 7 section 5): no meal signal in the 120 minutes before the tick. A row
     * that knows its meal signal (`mealSignalAgeMin` not null) is outside a meal when the age is 120
     * or more. A row that does not know it (written before version 38, or by a host that does not
     * send the signal yet) keeps the old rule: a known context that is not MEAL_ANNOUNCED. A null age
     * is never read as "no meal", because then every old row would count as outside a meal.
     */
    @Query(
        """
        SELECT COUNT(*) AS samples,
            COALESCE(SUM(CASE WHEN inResidualCorpus = 1 THEN 1 ELSE 0 END), 0) AS usableSamples,
            COALESCE(SUM(CASE WHEN inResidualCorpus = 1 AND deliveredSmbU > 0 THEN 1 ELSE 0 END), 0) AS usableDosedSamples,
            COALESCE(SUM(CASE WHEN inResidualCorpus = 1 AND deliveredSmbU > 0 AND (
                CASE WHEN mealSignalAgeMin IS NOT NULL THEN mealSignalAgeMin >= 120
                ELSE contextCode IS NOT NULL AND contextCode != 'MEAL_ANNOUNCED' END
            ) THEN 1 ELSE 0 END), 0) AS usableDosedOutsideMealSamples,
            COUNT(DISTINCT (timestamp + utcOffset) / 86400000) AS collectionDays,
            MIN(timestamp) AS firstSampleMs,
            MAX(timestamp) AS lastSampleMs
        FROM $TABLE_AIMI_ML_SAMPLES
        WHERE algorithm = :algorithm AND provenance = 'NATIVE' AND resolvedAtMs IS NOT NULL AND timestamp >= :since
        """
    )
    suspend fun countsForAlgorithm(algorithm: String, since: Long): AimiMlSampleCounts

    /** The resolved native samples of [algorithm] per stored context (spec 1 section 6.3). Rows with no context are left out. */
    @Query(
        """
        SELECT contextCode,
            COUNT(*) AS samples,
            COALESCE(SUM(CASE WHEN inResidualCorpus = 1 THEN 1 ELSE 0 END), 0) AS usableSamples,
            COALESCE(SUM(CASE WHEN inResidualCorpus = 1 AND labelSmbU > 0 THEN 1 ELSE 0 END), 0) AS usableLabelNonZero
        FROM $TABLE_AIMI_ML_SAMPLES
        WHERE algorithm = :algorithm AND provenance = 'NATIVE' AND resolvedAtMs IS NOT NULL AND contextCode IS NOT NULL
        GROUP BY contextCode
        """
    )
    suspend fun contextCountsForAlgorithm(algorithm: String): List<AimiMlContextCounts>

    /**
     * A few columns of every sample in [from]..[to] (both included), all hosts and provenances, for
     * the regime timeline. Pending rows are in it: host and baseline version are known from the tick.
     */
    @Query(
        """
        SELECT id, timestamp, algorithm, baselineFormulaVersion, provenance
        FROM $TABLE_AIMI_ML_SAMPLES
        WHERE timestamp >= :from AND timestamp <= :to
        ORDER BY timestamp ASC, id ASC
        """
    )
    suspend fun regimeRowsBetween(from: Long, to: Long): List<AimiMlRegimeRow>

    /**
     * One page of the samples of [algorithm] up to [to] (included) that come after
     * ([afterTimestamp], [afterId]) in the order (timestamp, id), for the training corpus. The
     * extra `timestamp >= :afterTimestamp` lets SQLite use the timestamp index. Pending rows are in
     * the page: every reader checks `resolvedAtMs` itself.
     */
    @Query(
        """
        SELECT * FROM $TABLE_AIMI_ML_SAMPLES
        WHERE algorithm = :algorithm AND timestamp >= :afterTimestamp AND timestamp <= :to
            AND (timestamp > :afterTimestamp OR id > :afterId)
        ORDER BY timestamp ASC, id ASC
        LIMIT :limit
        """
    )
    suspend fun hostSamplesAfter(algorithm: String, afterTimestamp: Long, afterId: Long, to: Long, limit: Int): List<AimiMlSample>

    /** The native rows of [algorithm] that wait for their result (`resolvedAtMs` null), for the status screen. */
    @Query("SELECT COUNT(*) FROM $TABLE_AIMI_ML_SAMPLES WHERE algorithm = :algorithm AND provenance = 'NATIVE' AND resolvedAtMs IS NULL")
    suspend fun countPendingForAlgorithm(algorithm: String): Int

    /** The time of the oldest pending native row of [algorithm], or null when none is pending. */
    @Query("SELECT MIN(timestamp) FROM $TABLE_AIMI_ML_SAMPLES WHERE algorithm = :algorithm AND provenance = 'NATIVE' AND resolvedAtMs IS NULL")
    suspend fun oldestPendingForAlgorithm(algorithm: String): Long?

    /**
     * One page of the pending native rows of every host that come after ([afterTimestamp], [afterId])
     * in the order (timestamp, id). The capture completes from it the rows it lost from memory.
     */
    @Query(
        """
        SELECT * FROM $TABLE_AIMI_ML_SAMPLES
        WHERE provenance = 'NATIVE' AND resolvedAtMs IS NULL AND timestamp >= :afterTimestamp
            AND (timestamp > :afterTimestamp OR id > :afterId)
        ORDER BY timestamp ASC, id ASC
        LIMIT :limit
        """
    )
    suspend fun pendingAfter(afterTimestamp: Long, afterId: Long, limit: Int): List<AimiMlSample>

    /**
     * Completes the pending row [id], once: the result fields only, and only while the row is still
     * pending (`resolvedAtMs IS NULL`), so a second call is a no-op. A null [deliveredSmbU] keeps the
     * stored value. [contextCode] is the stored name of `AimiMlSample.ContextCode`, or null.
     * Returns 1 when the row was completed, else 0.
     */
    @Query(
        """
        UPDATE $TABLE_AIMI_ML_SAMPLES SET
            resolvedAtMs = :resolvedAtMs,
            deliveredSmbU = COALESCE(:deliveredSmbU, deliveredSmbU),
            outcomeBg30Mgdl = :outcomeBg30Mgdl,
            outcomeTimestampMs = :outcomeTimestampMs,
            labelSmbU = :labelSmbU,
            tdd7dPerHour = :tdd7dPerHour,
            tdd2dPerHour = :tdd2dPerHour,
            tddDailyPerHour = :tddDailyPerHour,
            tdd24hPerHour = :tdd24hPerHour,
            lastCarbAgeMin = :lastCarbAgeMin,
            contextCode = :contextCode,
            regimeFlags = :regimeFlags,
            exclusionFlags = :exclusionFlags,
            inResidualCorpus = :inResidualCorpus
        WHERE id = :id AND resolvedAtMs IS NULL
        """
    )
    suspend fun complete(
        id: Long,
        resolvedAtMs: Long,
        deliveredSmbU: Double?,
        outcomeBg30Mgdl: Double?,
        outcomeTimestampMs: Long?,
        labelSmbU: Double?,
        tdd7dPerHour: Double?,
        tdd2dPerHour: Double?,
        tddDailyPerHour: Double?,
        tdd24hPerHour: Double?,
        lastCarbAgeMin: Int?,
        contextCode: String?,
        regimeFlags: Int,
        exclusionFlags: Int,
        inResidualCorpus: Int,
    ): Int

    /** Clears [bit] of `exclusionFlags` on the resolved rows [ids]. Returns how many rows were updated. */
    @Query("UPDATE $TABLE_AIMI_ML_SAMPLES SET exclusionFlags = exclusionFlags & ~:bit WHERE id IN (:ids) AND resolvedAtMs IS NOT NULL")
    suspend fun clearExclusionBit(ids: List<Long>, bit: Int): Int
}

/** One row of [AimiMlSampleDao.regimeRowsBetween]. [provenance] is the stored name of `AimiMlSample.Provenance`. */
data class AimiMlRegimeRow(
    val id: Long,
    val timestamp: Long,
    val algorithm: String?,
    val baselineFormulaVersion: Int,
    val provenance: String
)

/** One row of [AimiMlSampleDao.countsForAlgorithm]. Same meaning as `MlSampleCounts` in core:interfaces. */
data class AimiMlSampleCounts(
    val samples: Int,
    val usableSamples: Int,
    val usableDosedSamples: Int,
    val usableDosedOutsideMealSamples: Int,
    val collectionDays: Int,
    val firstSampleMs: Long?,
    val lastSampleMs: Long?
)

/** One row of [AimiMlSampleDao.contextCountsForAlgorithm]. [contextCode] is the stored name of `AimiMlSample.ContextCode`. */
data class AimiMlContextCounts(
    val contextCode: String,
    val samples: Int,
    val usableSamples: Int,
    val usableLabelNonZero: Int
)

/**
 * The result fields of one pending row, for [AimiMlSampleDao.complete]. [contextCode] is the stored
 * name of `AimiMlSample.ContextCode`, or null. A null [deliveredSmbU] keeps the stored value.
 */
data class AimiMlSampleCompletion(
    val id: Long,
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
    val contextCode: String?,
    val regimeFlags: Int,
    val exclusionFlags: Int,
    val inResidualCorpus: Int
)
