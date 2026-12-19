// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.aimi

import app.aaps.plugins.aimilearning.history.GlucoseEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The automatic stops of the AIMI direct trial (spec 7 D7-19). */
class AimiTrialRulesTest {

    private val minute = 60_000L
    private val now = 1_000_000_000_000L

    private fun readings(vararg values: Pair<Double, Int>): List<GlucoseEntry> {
        var t = 0L
        return values.flatMap { (bg, n) -> List(n) { GlucoseEntry(t++ * 5 * minute, bg) } }
    }

    // ---- (a) ---------------------------------------------------------------------------------

    @Test
    fun a_low_after_added_insulin_stops() {
        val stop = AimiTrialRules.lowStop(52.0, now - 5 * minute, listOf(now - 30 * minute to 0.2), now)
        assertEquals(AimiTrialRules.Stop.Low(52.0), stop)
    }

    @Test
    fun a_low_without_added_insulin_does_not_stop() {
        assertNull(AimiTrialRules.lowStop(52.0, now - 5 * minute, listOf(now - 30 * minute to 0.0), now))
        assertNull(AimiTrialRules.lowStop(52.0, now - 5 * minute, listOf(now - 30 * minute to -0.3), now))
        assertNull(AimiTrialRules.lowStop(52.0, now - 5 * minute, listOf(now - 30 * minute to 0.005), now))
        assertNull(AimiTrialRules.lowStop(52.0, now - 5 * minute, emptyList(), now))
    }

    @Test
    fun a_added_insulin_older_than_60_min_does_not_count() {
        assertNull(AimiTrialRules.lowStop(50.0, now - 5 * minute, listOf(now - 61 * minute to 0.5), now))
        assertNotNull(AimiTrialRules.lowStop(50.0, now - 5 * minute, listOf(now - 60 * minute to 0.5), now))
    }

    @Test
    fun a_54_or_more_does_not_stop() {
        assertNull(AimiTrialRules.lowStop(54.0, now - 5 * minute, listOf(now to 0.5), now))
        assertNull(AimiTrialRules.lowStop(Double.NaN, now - 5 * minute, listOf(now to 0.5), now))
    }

    /**
     * One reading is not a low. A sensor that read low for a few minutes ended four trials on one
     * phone while the person was never low.
     */
    @Test
    fun a_single_low_reading_does_not_stop() {
        assertNull(AimiTrialRules.lowStop(52.0, null, listOf(now - 30 * minute to 0.2), now))
    }

    @Test
    fun the_earlier_low_must_be_recent_and_not_in_the_future() {
        val added = listOf(now - 30 * minute to 0.2)
        assertNotNull(AimiTrialRules.lowStop(52.0, now - 15 * minute, added, now))
        assertNull(AimiTrialRules.lowStop(52.0, now - 16 * minute, added, now))
        // A clock that went back must not confirm anything.
        assertNull(AimiTrialRules.lowStop(52.0, now + minute, added, now))
    }

    // ---- baseline ----------------------------------------------------------------------------

    @Test
    fun baseline_needs_enough_readings() {
        assertNull(AimiTrialRules.baseline(readings(120.0 to AimiTrialRules.MIN_BASELINE_READINGS - 1)))
        val b = assertNotNull(AimiTrialRules.baseline(readings(120.0 to 1200, 60.0 to 100, 250.0 to 200)))
        assertEquals(1500, b.readings)
        assertEquals(80.0, b.timeInRangePct, 1e-9)
        assertEquals(100.0 * 100 / 1500, b.timeBelowPct, 1e-9)
        assertEquals(b, AimiTrialRules.Baseline.decode(b.encode()))
    }

    @Test
    fun baseline_decode_rejects_bad_text() {
        assertNull(AimiTrialRules.Baseline.decode(""))
        assertNull(AimiTrialRules.Baseline.decode("1;2"))
        assertNull(AimiTrialRules.Baseline.decode("a;2;3"))
    }

    // ---- (b) and (c) -------------------------------------------------------------------------

    private val base = AimiTrialRules.Baseline(timeInRangePct = 80.0, timeBelowPct = 3.0, readings = 4000)

    private val hour = 60 * minute

    /** 5-minute readings from [fromMs], in the order given: (bg, count). */
    private fun from(fromMs: Long, vararg values: Pair<Double, Int>): List<GlucoseEntry> {
        var t = 0L
        return values.flatMap { (bg, n) -> List(n) { GlucoseEntry(fromMs + t++ * 5 * minute, bg) } }
    }

    // The trial started 30 h ago, so a full 24 h window exists.
    private val start = now - 30 * hour
    private val dayAgo = now - 24 * hour

    private fun stop(readings: List<GlucoseEntry>, trialStart: Long = start) =
        AimiTrialRules.outcomeStop(base, readings, trialStartMs = trialStart, nowMs = now)

    @Test
    fun b_time_below_more_than_5_points_above_the_mean_stops() {
        // 288 readings over the last 24 h, 24 below 70 = 8.3 % > 3 + 5.
        val result = assertIs<AimiTrialRules.Stop.Below>(stop(from(dayAgo, 60.0 to 24, 120.0 to 264)))
        assertEquals(3.0, result.baselinePct, 1e-9)
    }

    @Test
    fun b_a_small_rise_of_time_below_does_not_stop() {
        // 16 of 288 = 5.6 %, only 2.6 points above the mean.
        assertNull(stop(from(dayAgo, 60.0 to 16, 120.0 to 272)))
    }

    @Test
    fun c_time_in_range_more_than_15_points_under_the_mean_stops() {
        // 60 % in range < 80 - 15.
        val result = assertIs<AimiTrialRules.Stop.Range>(stop(from(dayAgo, 120.0 to 173, 250.0 to 115)))
        assertEquals(60.0, result.pct, 0.1)
    }

    @Test
    fun c_a_bad_day_of_10_points_does_not_stop() {
        // 70 % in range, 10 points under the mean: travel or fatigue, not a stop.
        assertNull(stop(from(dayAgo, 120.0 to 202, 250.0 to 86)))
    }

    @Test
    fun hours_before_the_trial_are_not_judged() {
        // The trial started 25 h ago: only the last 24 h count, a bad hour before the start is left out.
        val s25 = now - 25 * hour
        val before = from(now - 27 * hour, 50.0 to 24)
        val during = from(dayAgo, 120.0 to 288)
        assertNull(stop(before + during, trialStart = s25))
    }

    @Test
    fun less_than_24_hours_since_the_start_is_not_judged() {
        // Started 12 h ago, everything high: not judged yet.
        val recent = now - 12 * hour
        assertNull(stop(from(recent, 250.0 to 144), trialStart = recent))
    }

    @Test
    fun a_window_with_a_long_sensor_gap_is_not_judged() {
        // 24 h window but readings only in the first 9 h: coverage under 60 %.
        assertNull(stop(from(dayAgo, 250.0 to 108)))
    }

    @Test
    fun one_minute_readings_are_judged_by_time_not_by_count() {
        // 24 h of 1-minute readings, 50 % in range: judged and stopped.
        var t = 0L
        val oneMinute = List(1440) { i -> GlucoseEntry(dayAgo + t++ * minute, if (i % 2 == 0) 120.0 else 250.0) }
        assertIs<AimiTrialRules.Stop.Range>(stop(oneMinute))
    }
}
