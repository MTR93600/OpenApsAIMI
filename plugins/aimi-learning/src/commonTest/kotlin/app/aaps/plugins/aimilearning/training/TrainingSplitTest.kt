// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.training

import app.aaps.plugins.aimilearning.registry.DAY_MS
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [TrainingSplit] cuts the rows like step 8 of the kernel (`pipeline.rs`): last 7 days kept aside,
 * 12 rows purged, blocks of 12 with every 5th block for validation.
 */
class TrainingSplitTest {

    private val tEnd = 1_800_000_000_000L
    private val fiveMinutes = 5L * 60_000L

    /** [days] of rows, one every 5 minutes (288 a day), the newest at [tEnd]. Oldest first. */
    private fun rows(days: Int): LongArray {
        val count = days * 288
        return LongArray(count) { i -> tEnd - (count - 1 - i) * fiveMinutes }
    }

    @Test
    fun tenDaysOfDataAreNotEnoughEvenWithMoreThan2000Rows() {
        // 2880 rows: 2016 in the last 7 days, 864 before them. 864 - 12 = 852 rows in 71 blocks,
        // 14 of them for validation (168 rows), 684 to learn.
        val split = TrainingSplit.estimate(rows(10), tEnd)

        assertFalse(split.enough)
        assertEquals(2016, split.heldoutRows)
        assertEquals(684, split.trainRows)
        assertEquals(168, split.validationRows)
    }

    @Test
    fun theMissingRowsAndTheDateAreCounted() {
        // 400 validation rows need 33 full validation blocks and 4 rows of the 34th (block 169):
        // 169 x 12 + 4 = 2032 rows after the purge, 2044 before the 7 days. 2044 - 864 = 1180 missing.
        val split = TrainingSplit.estimate(rows(10), tEnd)

        assertEquals(1180, split.missingRows)
        // 288 rows a day: 1180 / 288 = 4.1 days.
        val readyAt = assertNotNull(split.readyAtMs)
        assertEquals(tEnd + ceil(1180.0 / 288.0 * DAY_MS).toLong(), readyAt)
    }

    @Test
    fun fifteenDaysOfDataAreEnough() {
        // 4320 rows, 2304 before the 7 days: 2292 after the purge, 191 blocks, 38 for validation.
        val split = TrainingSplit.estimate(rows(15), tEnd)

        assertTrue(split.enough)
        assertEquals(456, split.validationRows)
        assertEquals(1836, split.trainRows)
        assertEquals(0, split.missingRows)
        assertNull(split.readyAtMs)
    }

    @Test
    fun rowsThatAreNotLiveAreDroppedFromValidationWhenThereAreEnoughLiveRows() {
        // 15 days, the rows before the 7 days are imported, the last 7 days are live (2016 >= 500):
        // the kernel keeps only live rows for validation, so there is none.
        val times = rows(15)
        val heldoutStart = tEnd - 7 * DAY_MS
        val native = BooleanArray(times.size) { times[it] > heldoutStart }

        val split = TrainingSplit.estimate(times, tEnd, native)

        assertFalse(split.enough)
        assertEquals(0, split.validationRows)
        assertEquals(1836, split.trainRows)
    }

    @Test
    fun noRowGivesNoDate() {
        val split = TrainingSplit.estimate(LongArray(0), tEnd)

        assertFalse(split.enough)
        assertEquals(2044, split.missingRows)
        assertNull(split.readyAtMs)
    }

    // ------------------------------------------------------------------ spec 7 D7-17: older regimes

    /** Regime 7 for the first [older] rows, then regime 8. */
    private fun regimes(count: Int, older: Int) = IntArray(count) { if (it < older) 7 else 8 }

    @Test
    fun rowsOfAnOlderCoherentProfileAreLearnedFrom() {
        // The kernel test `an_older_coherent_regime_is_trained_on_after_a_washout`: 15 days, 1000
        // older rows, 72 washout, 12 purge, 1220 current rows. Every 3rd block gives 404 validation
        // rows, 816 current train rows, and the older rows are capped at 816.
        val times = rows(15)
        val split = TrainingSplit.estimate(times, tEnd, regimeIds = regimes(times.size, 1_000))

        assertTrue(split.enough)
        assertEquals(404, split.validationRows)
        assertEquals(1_632, split.trainRows)
        assertEquals(816, split.oldRegimeTrainRows)
        assertEquals(184, split.oldRegimeLeftOutRows)
        assertEquals(72, split.washoutRows)
        assertEquals(times[1_000], split.currentRegimeSinceMs)
        assertEquals(2, split.regimeCount)
        assertEquals(times.size - 1_000, split.currentRegimeRows)
    }

    /** With one profile the window holds one, and every labelled row belongs to it. */
    @Test
    fun oneProfileIsCountedAsOneWithEveryRowInIt() {
        val times = rows(15)

        val without = TrainingSplit.estimate(times, tEnd)
        assertEquals(1, without.regimeCount)
        assertEquals(times.size, without.currentRegimeRows)

        val oneId = TrainingSplit.estimate(times, tEnd, regimeIds = IntArray(times.size) { 3 })
        assertEquals(1, oneId.regimeCount)
        assertEquals(times.size, oneId.currentRegimeRows)
    }

    @Test
    fun rowsOfAnIncoherentProfileAreNotUsedButStillGiveTheWashout() {
        val times = rows(15)
        val incoherent = BooleanArray(times.size) { it < 1_000 }
        val split = TrainingSplit.estimate(times, tEnd, regimeIds = regimes(times.size, 1_000), incoherent = incoherent)

        assertFalse(split.enough)
        assertEquals(0, split.oldRegimeTrainRows)
        assertEquals(1_000, split.oldRegimeLeftOutRows)
        assertEquals(72, split.washoutRows)
        // 1220 current rows, every 5th block: 240 validation, 980 to learn.
        assertEquals(240, split.validationRows)
        assertEquals(980, split.trainRows)
    }

    @Test
    fun theOldRuleWithoutRegimesIsUnchanged() {
        val times = rows(15)
        assertEquals(TrainingSplit.estimate(times, tEnd), TrainingSplit.estimate(times, tEnd, regimeIds = IntArray(times.size) { 3 }))
    }

    @Test
    fun olderRowsInsideTheLastSevenDaysAreNeitherHeldOutNorLearnedFrom() {
        // Kernel test `older_rows_in_the_held_out_days_are_neither_held_out_nor_trained_on`.
        val times = rows(15)
        val split = TrainingSplit.estimate(times, tEnd, regimeIds = regimes(times.size, times.size - 3 * 288))

        assertFalse(split.enough)
        assertEquals(0, split.validationRows)
        assertEquals(3 * 288 - 72, split.heldoutRows)
    }
}
