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
        val stop = AimiTrialRules.lowStop(52.0, listOf(now - 30 * minute to 0.2), now)
        assertEquals(AimiTrialRules.Stop.Low(52.0), stop)
    }

    @Test
    fun a_low_without_added_insulin_does_not_stop() {
        assertNull(AimiTrialRules.lowStop(52.0, listOf(now - 30 * minute to 0.0), now))
        assertNull(AimiTrialRules.lowStop(52.0, listOf(now - 30 * minute to -0.3), now))
        assertNull(AimiTrialRules.lowStop(52.0, listOf(now - 30 * minute to 0.005), now))
        assertNull(AimiTrialRules.lowStop(52.0, emptyList(), now))
    }

    @Test
    fun a_added_insulin_older_than_60_min_does_not_count() {
        assertNull(AimiTrialRules.lowStop(50.0, listOf(now - 61 * minute to 0.5), now))
        assertNotNull(AimiTrialRules.lowStop(50.0, listOf(now - 60 * minute to 0.5), now))
    }

    @Test
    fun a_54_or_more_does_not_stop() {
        assertNull(AimiTrialRules.lowStop(54.0, listOf(now to 0.5), now))
        assertNull(AimiTrialRules.lowStop(Double.NaN, listOf(now to 0.5), now))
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

    // The trial started 10 h ago; the day started 12 h ago.
    private val start = now - 10 * hour
    private val midnight = now - 12 * hour

    private fun stop(readings: List<GlucoseEntry>, trialStart: Long = start) =
        AimiTrialRules.outcomeStop(base, readings, trialStartMs = trialStart, midnightMs = midnight, nowMs = now)

    @Test
    fun b_time_below_more_than_2_points_above_the_mean_stops() {
        // 120 readings over 10 h since the start, 8 below 70 = 6.7 % > 3 + 2.
        val result = assertIs<AimiTrialRules.Stop.Below>(stop(from(start, 60.0 to 8, 120.0 to 112)))
        assertEquals(3.0, result.baselinePct, 1e-9)
    }

    @Test
    fun b_exactly_2_points_above_does_not_stop() {
        // 6 of 120 = 5 % = 3 + 2.
        assertNull(stop(from(start, 60.0 to 6, 120.0 to 114)))
    }

    @Test
    fun c_time_in_range_more_than_5_points_under_the_mean_stops() {
        // 74 % in range since the start, under 80 - 5.
        val result = assertIs<AimiTrialRules.Stop.Range>(stop(from(start, 120.0 to 74, 250.0 to 26)))
        assertEquals(74.0, result.pct, 1e-9)
    }

    @Test
    fun c_exactly_5_points_under_does_not_stop() {
        assertNull(stop(from(start, 120.0 to 75, 250.0 to 25)))
    }

    @Test
    fun hours_before_the_trial_are_not_judged() {
        // A bad morning before "Use now" (2 h at 250 and 50), then a good trial: no stop.
        val before = from(midnight, 250.0 to 12, 50.0 to 12)
        val during = from(start, 120.0 to 120)
        assertNull(stop(before + during))
    }

    @Test
    fun less_than_4_hours_since_the_start_is_not_judged() {
        // Started 3 h ago, everything high: not judged yet.
        val recent = now - 3 * hour
        assertNull(stop(from(recent, 250.0 to 36), trialStart = recent))
    }

    @Test
    fun a_window_with_a_long_sensor_gap_is_not_judged() {
        // 10 h since the start but readings only in the first 3 h: coverage 30 % < 60 %.
        assertNull(stop(from(start, 250.0 to 36)))
    }

    @Test
    fun one_minute_readings_are_judged_by_time_not_by_count() {
        // 5 h of 1-minute readings since a start 5 h ago, 70 % in range: judged and stopped.
        val s5 = now - 5 * hour
        var t = 0L
        val oneMinute = List(300) { i -> GlucoseEntry(s5 + t++ * minute, if (i < 210) 120.0 else 250.0) }
        assertIs<AimiTrialRules.Stop.Range>(stop(oneMinute, trialStart = s5))
    }
}
