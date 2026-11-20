// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.progress

import app.aaps.plugins.aimilearning.progress.SlowPathProgress.DAY_MS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LearningProgressTest {

    private val now = 1_795_219_200_000L
    private val hour = 60 * 60_000L

    private fun counts(samples: Int = 0, usable: Int = 0, dosed: Int = 0, outsideMeal: Int = 0, days: Int = 0) =
        CollectionCounts(samples, usable, dosed, outsideMeal, days)

    @Test
    fun no_data_is_collecting_with_zero_counters_and_no_date() {
        val progress = SlowPathProgress.of(counts(), counts(), firstSampleMs = null, nowMs = now)

        assertEquals(LearningStage.COLLECTING, progress.stage)
        assertEquals(ProgressCounter(0, 7), progress.collectionDays)
        assertEquals(ProgressCounter(0, 2_000), progress.usableSamples)
        assertEquals(ProgressCounter(0, 50), progress.dosedSamples)
        assertEquals(ProgressCounter(0, 15), progress.dosedOutsideMealSamples)
        assertFalse(progress.collectionTargetsMet)
        assertNull(progress.nextStageEstimateMs)
    }

    @Test
    fun counters_are_the_real_counts() {
        val all = counts(samples = 900, usable = 700, dosed = 30, outsideMeal = 9, days = 3)

        val progress = SlowPathProgress.of(all, all, firstSampleMs = now - 3 * DAY_MS, nowMs = now)

        assertEquals(ProgressCounter(3, 7), progress.collectionDays)
        assertEquals(ProgressCounter(700, 2_000), progress.usableSamples)
        assertEquals(ProgressCounter(30, 50), progress.dosedSamples)
        assertEquals(ProgressCounter(9, 15), progress.dosedOutsideMealSamples)
    }

    @Test
    fun the_slowest_counter_gives_the_date() {
        // 3 days of data. Usable: 600 in 3 days, 1 400 missing -> 7 days. Days: 4 missing -> 4 days.
        // Dosed: 30 in 3 days, 20 missing -> 2 days. Outside meal: 9 in 3 days, 6 missing -> 2 days.
        val all = counts(samples = 800, usable = 600, dosed = 30, outsideMeal = 9, days = 3)

        val progress = SlowPathProgress.of(all, all, firstSampleMs = now - 3 * DAY_MS, nowMs = now)

        assertEquals(now + 7 * DAY_MS, progress.nextStageEstimateMs)
    }

    @Test
    fun the_rate_uses_the_last_three_days_only() {
        // 10 days of data, but only 300 usable in the last 3 days: 1 000 missing -> 10 days.
        val all = counts(samples = 2_000, usable = 1_000, dosed = 60, outsideMeal = 20, days = 10)
        val recent = counts(samples = 400, usable = 300, dosed = 10, outsideMeal = 3, days = 3)

        val progress = SlowPathProgress.of(all, recent, firstSampleMs = now - 10 * DAY_MS, nowMs = now)

        assertEquals(now + 10 * DAY_MS, progress.nextStageEstimateMs)
    }

    @Test
    fun a_counter_with_no_recent_progress_gives_no_date() {
        val all = counts(samples = 900, usable = 700, dosed = 30, outsideMeal = 9, days = 3)
        val recent = counts(samples = 900, usable = 700, dosed = 30, outsideMeal = 0, days = 3)

        val progress = SlowPathProgress.of(all, recent, firstSampleMs = now - 3 * DAY_MS, nowMs = now)

        assertNull(progress.nextStageEstimateMs)
    }

    @Test
    fun no_recent_sample_gives_no_date() {
        val all = counts(samples = 900, usable = 700, dosed = 30, outsideMeal = 9, days = 3)

        val progress = SlowPathProgress.of(all, counts(), firstSampleMs = now - 5 * DAY_MS, nowMs = now)

        assertNull(progress.nextStageEstimateMs)
    }

    @Test
    fun less_than_one_day_of_data_gives_no_date() {
        val all = counts(samples = 200, usable = 150, dosed = 5, outsideMeal = 2, days = 1)

        val progress = SlowPathProgress.of(all, all, firstSampleMs = now - 20 * hour, nowMs = now)

        assertNull(progress.nextStageEstimateMs)
    }

    @Test
    fun a_young_collection_uses_its_real_span() {
        // Started 1.5 days ago: 300 usable in 1.5 days, 1 700 missing -> 8.5 days.
        val all = counts(samples = 400, usable = 300, dosed = 40, outsideMeal = 12, days = 2)

        val progress = SlowPathProgress.of(all, all, firstSampleMs = now - 36 * hour, nowMs = now)

        assertEquals(now + 204 * hour, progress.nextStageEstimateMs)
    }

    @Test
    fun only_the_days_missing_gives_one_day_per_missing_day() {
        val all = counts(samples = 3_000, usable = 2_500, dosed = 80, outsideMeal = 20, days = 5)

        val progress = SlowPathProgress.of(all, all, firstSampleMs = now - 5 * DAY_MS, nowMs = now)

        assertEquals(now + 2 * DAY_MS, progress.nextStageEstimateMs)
    }

    @Test
    fun a_user_who_collects_on_some_days_only_gets_a_later_date() {
        // Samples on only 1 of the last 3 days: each missing day takes 3 calendar days.
        val all = counts(samples = 3_000, usable = 2_500, dosed = 80, outsideMeal = 20, days = 5)
        val recent = counts(samples = 300, usable = 250, dosed = 8, outsideMeal = 2, days = 1)

        val progress = SlowPathProgress.of(all, recent, firstSampleMs = now - 20 * DAY_MS, nowMs = now)

        assertEquals(now + 6 * DAY_MS, progress.nextStageEstimateMs)
    }

    @Test
    fun all_targets_met_stays_collecting_and_gives_no_date() {
        val all = counts(samples = 3_000, usable = 2_000, dosed = 50, outsideMeal = 15, days = 7)

        val progress = SlowPathProgress.of(all, all, firstSampleMs = now - 7 * DAY_MS, nowMs = now)

        assertTrue(progress.collectionTargetsMet)
        assertEquals(LearningStage.COLLECTING, progress.stage)
        assertNull(progress.nextStageEstimateMs)
    }

    @Test
    fun remaining_is_never_negative() {
        assertEquals(0, ProgressCounter(2_400, 2_000).remaining)
        assertTrue(ProgressCounter(2_400, 2_000).isMet)
        assertEquals(1, ProgressCounter(14, 15).remaining)
    }
}
