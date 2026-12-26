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

    /**
     * The defect this fixes, from a real phone on 2026-12-26. A profile change six days earlier had
     * started a new regime, so every row of it still sat inside the held-out window and nothing had
     * crossed the cut. The screen said the first training was possible the NEXT DAY.
     *
     * A row is usable only once it sits before the held-out cut, and it takes HELDOUT_DAYS to get
     * there, so no date under that span can ever be right while the pool is short. The old projection
     * counted `missing / rate` from now, which assumed a row was usable the moment it was written.
     */
    @Test
    fun theDateIsNeverSoonerThanARowCanCrossTheHeldOutCut() {
        val split = TrainingSplit.estimate(rows(10), tEnd)

        val readyAt = assertNotNull(split.readyAtMs)
        assertTrue(
            readyAt - tEnd <= TrainRunConstants.HELDOUT_DAYS * DAY_MS,
            "with a full window the rows already recorded carry the date, so it stays inside the span",
        )

        // A young regime: two days of rows (576), the whole of it inside the window, nothing matured.
        // The 576 cross the cut over the next 7 days; everything beyond them has to be recorded first
        // and then cross in its turn. The old projection divided the whole shortfall by the rate from
        // now and answered 7.1 days; the truth is 12.1, and the gap is the bug.
        val young = TrainingSplit.estimate(rows(2), tEnd)
        val youngReady = assertNotNull(young.readyAtMs)
        val youngDays = (youngReady - tEnd).toDouble() / DAY_MS
        // The old projection answered 7.1 days here. The window can supply only its own 576 rows, and
        // the ~1470 beyond them must be recorded first and then cross, which is a further five days.
        assertTrue(
            youngDays > TrainRunConstants.HELDOUT_DAYS + 4,
            "a young regime cannot be ready in $youngDays days: no row of it has crossed the cut yet",
        )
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
        // older rows, 72 washout, 12 purge, 1220 current rows. Since OLD_REGIME_VALIDATION the older
        // blocks give validation rows too, so every 5th block is enough and the fallback to every 3rd
        // does not fire: the current regime keeps the blocks it used to give up.
        val times = rows(15)
        val split = TrainingSplit.estimate(times, tEnd, regimeIds = regimes(times.size, 1_000))

        assertTrue(split.enough)
        assertEquals(432, split.validationRows)
        assertEquals(1_788, split.trainRows)
        assertEquals(808, split.oldRegimeTrainRows)
        // Zero, like the kernel's `rows_old_regime_capped_excluded`: the 192 older rows that are not
        // in train went to validation, so they are used, not left out.
        assertEquals(0, split.oldRegimeLeftOutRows)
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
    fun aProfileChangeNoLongerStopsTrainingAndThePromotionCheckStaysCurrent() {
        // Kernel test `a_profile_change_no_longer_stops_training_and_the_promotion_check_stays_current`.
        // This is the shape a profile change leaves behind: not one current row before the held-out
        // cut. It used to give no validation set, no train set and no model, for as long as it took
        // the new regime to grow past the cut - weeks on a real phone, and the reason this was done.
        val times = rows(15)
        val split = TrainingSplit.estimate(times, tEnd, regimeIds = regimes(times.size, times.size - 3 * 288))

        assertTrue(split.enough)
        assertTrue(split.validationRows >= TrainRunConstants.MIN_VALIDATION_ROWS)
        assertEquals(TrainRunConstants.MIN_TRAIN_ROWS, split.trainRows)
        assertEquals(TrainRunConstants.MIN_TRAIN_ROWS, split.oldRegimeTrainRows)
        // The promotion check is not loosened: the held-out days stay the current regime only, so the
        // model is still judged on the regime it will run in before it can be promoted.
        assertEquals(3 * 288 - 72, split.heldoutRows)
    }
}
