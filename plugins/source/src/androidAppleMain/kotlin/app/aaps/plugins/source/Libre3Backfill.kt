package app.aaps.plugins.source

import app.aaps.plugins.libre3.Libre3GlucoseSample
import kotlin.math.abs

/**
 * What a sensor's stored history is allowed to add to the database, and what it is not.
 *
 * A Libre 3 keeps its own readings. After a lost link, a phone that asks for them can fill the gap
 * instead of leaving the loop with a hole. The asking is the easy part; this is the part that
 * decides what may be written, and it exists because a mistake here does not look like a bug, it
 * looks like glucose.
 *
 * Two rules carry the safety, and neither is a detail:
 *
 * 1. **A backfilled reading can never be read as the current glucose.** The live gate
 *    (`Libre3Ingest.shouldAccept`) refuses anything whose life counter is not newer than the last
 *    one accepted, which is exactly what protects the loop from a stale value. History is older by
 *    definition, so it must never go through that gate, and it must never move that counter. It
 *    goes in here instead, keeps its own past timestamp, and the loop keeps reading the newest row
 *    as it always did.
 * 2. **Only the gap is filled.** Anything at or after the newest reading the phone already took
 *    live is refused, so the sensor's own copy of a reading never competes with the one already
 *    stored.
 */
object Libre3Backfill {

    /** Below or above this, the number is not a glucose a sensor may report. Same bounds as the live gate. */
    private const val MIN_MGDL = 39.0
    private const val MAX_MGDL = 400.0

    /** Two readings closer than this are the same reading. A Libre 3 sends one a minute. */
    private const val SAME_READING_MS = 30_000L

    /** Nothing older than this is worth filling: the loop has long moved on. */
    const val MAX_AGE_MS = 24L * 60 * 60 * 1000

    /**
     * The samples of [candidates] that may be inserted as history.
     *
     * @param candidates what the sensor sent back, any order
     * @param newestLiveLifeCount the newest life counter already taken live, or -1 when none
     * @param storedTimestampsMs timestamps already in the database for this sensor
     * @param nowMs current time
     * @return the samples to insert, oldest first
     */
    fun samplesToInsert(
        candidates: List<Libre3GlucoseSample>,
        newestLiveLifeCount: Int,
        storedTimestampsMs: List<Long>,
        nowMs: Long,
    ): List<Libre3GlucoseSample> {
        val kept = mutableListOf<Libre3GlucoseSample>()
        val taken = storedTimestampsMs.toMutableList()
        for (sample in candidates.sortedBy { it.lifeCount }) {
            if (sample.mgdl < MIN_MGDL || sample.mgdl > MAX_MGDL) continue
            // Not history: the live path owns everything from here on, and owns it with a fresher
            // copy than the sensor's stored one.
            if (newestLiveLifeCount >= 0 && sample.lifeCount >= newestLiveLifeCount) continue
            // A reading dated in the future is not a reading. It would also be read as current.
            if (sample.timestampMs > nowMs) continue
            if (nowMs - sample.timestampMs > MAX_AGE_MS) continue
            if (taken.any { abs(it - sample.timestampMs) < SAME_READING_MS }) continue
            taken += sample.timestampMs
            kept += sample
        }
        return kept
    }

    /**
     * The life counter to ask the sensor to start from, or null when there is nothing to fill.
     *
     * One more than the newest reading already stored, so the sensor does not resend it. Null when
     * no reading was ever taken: there is no gap then, only a sensor that has not started feeding
     * the loop yet, and the first live reading is the right place to begin.
     */
    fun askFromLifeCount(newestStoredLifeCount: Int): Int? =
        if (newestStoredLifeCount < 0) null else newestStoredLifeCount + 1
}
