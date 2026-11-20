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
     */
    @Query(
        """
        SELECT COUNT(*) AS samples,
            COALESCE(SUM(CASE WHEN inResidualCorpus = 1 THEN 1 ELSE 0 END), 0) AS usableSamples,
            COALESCE(SUM(CASE WHEN inResidualCorpus = 1 AND deliveredSmbU > 0 THEN 1 ELSE 0 END), 0) AS usableDosedSamples,
            COALESCE(SUM(CASE WHEN inResidualCorpus = 1 AND deliveredSmbU > 0 AND contextCode IS NOT NULL AND contextCode != 'MEAL_ANNOUNCED' THEN 1 ELSE 0 END), 0) AS usableDosedOutsideMealSamples,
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
}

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
