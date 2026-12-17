package app.aaps.plugins.source

import app.aaps.plugins.libre3.Libre3GlucoseSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the sensor's stored history may add to the database.
 *
 * These are safety rules, not formatting. A backfilled reading that slipped into the live path
 * would be read as the current glucose and the loop would dose on a value from hours ago.
 */
class Libre3BackfillTest {

    private val nowMs = 1_700_000_000_000L

    private fun sample(lifeCount: Int, mgdl: Double, agoMinutes: Long) =
        Libre3GlucoseSample(
            mgdl = mgdl,
            timestampMs = nowMs - agoMinutes * 60_000L,
            lifeCount = lifeCount,
        )

    @Test
    fun aReadingTheLoopAlreadyTookLiveIsNotFilledAgain() {
        val candidates = listOf(
            sample(lifeCount = 100, mgdl = 120.0, agoMinutes = 20),
            sample(lifeCount = 120, mgdl = 125.0, agoMinutes = 1),
            sample(lifeCount = 130, mgdl = 130.0, agoMinutes = 0),
        )

        val kept = Libre3Backfill.samplesToInsert(
            candidates = candidates,
            newestLiveLifeCount = 120,
            storedTimestampsMs = emptyList(),
            nowMs = nowMs,
        )

        // Only the one before the live reading. 120 and 130 belong to the live path, which has a
        // fresher copy, and letting the sensor's own copy in would make it compete with it.
        assertEquals(listOf(100), kept.map { it.lifeCount })
    }

    @Test
    fun aReadingAlreadyInTheDatabaseIsNotInsertedTwice() {
        val already = nowMs - 10 * 60_000L
        val kept = Libre3Backfill.samplesToInsert(
            candidates = listOf(sample(lifeCount = 110, mgdl = 120.0, agoMinutes = 10)),
            newestLiveLifeCount = 200,
            storedTimestampsMs = listOf(already),
            nowMs = nowMs,
        )

        assertTrue(kept.isEmpty())
    }

    @Test
    fun aValueNoSensorCanReportIsRefused() {
        val kept = Libre3Backfill.samplesToInsert(
            candidates = listOf(
                sample(lifeCount = 100, mgdl = 20.0, agoMinutes = 30),
                sample(lifeCount = 101, mgdl = 600.0, agoMinutes = 29),
                sample(lifeCount = 102, mgdl = 120.0, agoMinutes = 28),
            ),
            newestLiveLifeCount = 200,
            storedTimestampsMs = emptyList(),
            nowMs = nowMs,
        )

        assertEquals(listOf(102), kept.map { it.lifeCount })
    }

    @Test
    fun aReadingDatedInTheFutureIsRefused() {
        // It would also be the newest row in the database, which is the row the loop reads.
        val future = Libre3GlucoseSample(mgdl = 120.0, timestampMs = nowMs + 60_000L, lifeCount = 50)

        val kept = Libre3Backfill.samplesToInsert(
            candidates = listOf(future),
            newestLiveLifeCount = 200,
            storedTimestampsMs = emptyList(),
            nowMs = nowMs,
        )

        assertTrue(kept.isEmpty())
    }

    @Test
    fun nothingOlderThanADayIsFilled() {
        val kept = Libre3Backfill.samplesToInsert(
            candidates = listOf(sample(lifeCount = 10, mgdl = 120.0, agoMinutes = 25 * 60)),
            newestLiveLifeCount = 2000,
            storedTimestampsMs = emptyList(),
            nowMs = nowMs,
        )

        assertTrue(kept.isEmpty())
    }

    @Test
    fun theKeptSamplesComeBackOldestFirst() {
        val kept = Libre3Backfill.samplesToInsert(
            candidates = listOf(
                sample(lifeCount = 103, mgdl = 123.0, agoMinutes = 27),
                sample(lifeCount = 101, mgdl = 121.0, agoMinutes = 29),
                sample(lifeCount = 102, mgdl = 122.0, agoMinutes = 28),
            ),
            newestLiveLifeCount = 200,
            storedTimestampsMs = emptyList(),
            nowMs = nowMs,
        )

        assertEquals(listOf(101, 102, 103), kept.map { it.lifeCount })
    }

    @Test
    fun aPhoneThatNeverReadAnythingAsksForNothing() {
        // No reading taken means no gap: the first live reading is where this sensor starts.
        assertNull(Libre3Backfill.askFromLifeCount(newestStoredLifeCount = -1))
        assertEquals(121, Libre3Backfill.askFromLifeCount(newestStoredLifeCount = 120))
    }
}
