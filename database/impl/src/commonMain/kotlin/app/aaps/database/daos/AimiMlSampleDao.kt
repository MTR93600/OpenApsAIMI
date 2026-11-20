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
}
