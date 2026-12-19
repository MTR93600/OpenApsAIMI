package app.aaps.database.daos

import androidx.room.Dao
import androidx.room.Query
import androidx.room.SkipQueryVerification
import app.aaps.database.entities.APSResult
import app.aaps.database.entities.TABLE_APS_RESULTS

@Dao
internal interface APSResultDao : TraceableDao<APSResult> {

    @Query("SELECT * FROM $TABLE_APS_RESULTS WHERE id = :id")
    override suspend fun findById(id: Long): APSResult?

    @Query("DELETE FROM $TABLE_APS_RESULTS")
    override suspend fun deleteAllEntries()

    @Query("DELETE FROM $TABLE_APS_RESULTS WHERE timestamp < :than")
    override suspend fun deleteOlderThan(than: Long): Int

    @Query("DELETE FROM $TABLE_APS_RESULTS WHERE referenceId IS NOT NULL")
    override suspend fun deleteTrackedChanges(): Int

    @Query("SELECT * FROM $TABLE_APS_RESULTS WHERE dateCreated > :since AND dateCreated <= :until LIMIT :limit OFFSET :offset")
    suspend fun getNewEntriesSince(since: Long, until: Long, limit: Int, offset: Int): List<APSResult>

    @Query("SELECT * FROM $TABLE_APS_RESULTS WHERE timestamp > :since AND timestamp <= :until ORDER BY timestamp DESC LIMIT 1")
    suspend fun getApsResult(since: Long, until: Long): APSResult?

    @Query("SELECT * FROM $TABLE_APS_RESULTS WHERE timestamp >= :start AND timestamp <= :end ORDER BY timestamp ASC")
    suspend fun getApsResults(start: Long, end: Long): List<APSResult>

    /** The time of the oldest result, null when there is none. */
    @Query("SELECT MIN(timestamp) FROM $TABLE_APS_RESULTS")
    suspend fun getOldestTimestamp(): Long?

    /** The time of the newest result, null when there is none. */
    @Query("SELECT MAX(timestamp) FROM $TABLE_APS_RESULTS")
    suspend fun getNewestTimestamp(): Long?

    /**
     * The stored results of [start, end) with their JSON as it is stored, oldest first (same time:
     * smallest id first). For the AIMI ML bootstrap. Only valid rows that are not an old version of
     * another row. Nothing is decoded here, so a row with broken JSON does not stop the read.
     */
    @Query(
        "SELECT id, timestamp, utcOffset, algorithm, glucoseStatusJson, iobDataJson, profileJson, mealDataJson, autosensDataJson, resultJson " +
            "FROM $TABLE_APS_RESULTS WHERE timestamp >= :start AND timestamp < :end AND isValid = 1 AND referenceId IS NULL " +
            "ORDER BY timestamp ASC, id ASC"
    )
    suspend fun getRawApsResults(start: Long, end: Long): List<ApsResultRaw>

    /** For each algorithm: the first and last time and the number of stored results. Same rows as [getRawApsResults]. */
    @Query(
        "SELECT algorithm, MIN(timestamp) AS firstMs, MAX(timestamp) AS lastMs, COUNT(*) AS runCount " +
            "FROM $TABLE_APS_RESULTS WHERE isValid = 1 AND referenceId IS NULL GROUP BY algorithm"
    )
    suspend fun getApsResultSpans(): List<ApsResultSpanRow>

    /**
     * Only the time and the variable sensitivity of each result, for the graph.
     *
     * The value is a field of `resultJson`, and SQLite reads it there. Loading whole rows and decoding
     * them in Kotlin decodes all seven JSON columns of about 288 rows on every calculation. In a desktop
     * benchmark that was about 29 times slower (#5248). `json_extract` gives NULL when the field is
     * missing and when it is `NaN`.
     *
     * A row that is not JSON gives NULL too. `json_extract` would fail the whole query on it, and the
     * graph phase of every calculation with it. Such rows were written when a text was cut in the middle
     * of an emoji. `json_valid` flag 2 means JSON5, so `NaN` and `Infinity` still pass.
     *
     * Room checks queries with an older SQLite that knows only `json_valid` with one argument, which is
     * strict JSON and would drop every row with a `NaN` in it. So the check is skipped here, and
     * `ApsResultVariableSensTest` runs the query on the bundled SQLite instead.
     */
    @SkipQueryVerification
    @Query("SELECT timestamp, CASE WHEN json_valid(resultJson, 2) THEN json_extract(resultJson, '\$.variable_sens') END AS variableSens FROM $TABLE_APS_RESULTS WHERE timestamp >= :start AND timestamp <= :end ORDER BY timestamp ASC")
    suspend fun getVariableSens(start: Long, end: Long): List<ApsResultVariableSens>
}

/** One row of [APSResultDao.getVariableSens]. [variableSens] is in mg/dL, null when the result has no value. */
data class ApsResultVariableSens(
    val timestamp: Long,
    val variableSens: Double?
)

/** One row of [APSResultDao.getRawApsResults]: an APS result with its JSON as stored. */
data class ApsResultRaw(
    val id: Long,
    val timestamp: Long,
    val utcOffset: Long,
    val algorithm: APSResult.Algorithm,
    val glucoseStatusJson: String?,
    val iobDataJson: String?,
    val profileJson: String?,
    val mealDataJson: String?,
    val autosensDataJson: String?,
    val resultJson: String
)

/** One row of [APSResultDao.getApsResultSpans]. */
data class ApsResultSpanRow(
    val algorithm: APSResult.Algorithm,
    val firstMs: Long,
    val lastMs: Long,
    val runCount: Int
)
