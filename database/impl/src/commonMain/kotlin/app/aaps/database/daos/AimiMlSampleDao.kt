// Plugin ML AIMI - MTRDIAB
package app.aaps.database.daos

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.aaps.database.entities.AimiMlSample
import app.aaps.database.entities.TABLE_AIMI_ML_SAMPLES

/**
 * Samples of the AIMI ML plugin (spec 1, section 2.9). No generic update: a written sample is
 * never rewritten. Queries are added with the lot that first uses them.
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
        WHERE algorithm = :algorithm AND provenance = 'NATIVE' AND timestamp >= :since
        """
    )
    suspend fun countsForAlgorithm(algorithm: String, since: Long): AimiMlSampleCounts

    /** The native samples of [algorithm] per stored context (spec 1 section 6.3). Rows with no context are left out. */
    @Query(
        """
        SELECT contextCode,
            COUNT(*) AS samples,
            COALESCE(SUM(CASE WHEN inResidualCorpus = 1 THEN 1 ELSE 0 END), 0) AS usableSamples,
            COALESCE(SUM(CASE WHEN inResidualCorpus = 1 AND labelSmbU > 0 THEN 1 ELSE 0 END), 0) AS usableLabelNonZero
        FROM $TABLE_AIMI_ML_SAMPLES
        WHERE algorithm = :algorithm AND provenance = 'NATIVE' AND contextCode IS NOT NULL
        GROUP BY contextCode
        """
    )
    suspend fun contextCountsForAlgorithm(algorithm: String): List<AimiMlContextCounts>

    /** A few columns of every sample in [from]..[to] (both included), all hosts and provenances, for the regime timeline. */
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
     * extra `timestamp >= :afterTimestamp` lets SQLite use the timestamp index.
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
