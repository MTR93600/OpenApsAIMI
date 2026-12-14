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

    @Test
    fun b_time_below_more_than_2_points_above_the_mean_stops() {
        // 6 of 100 below 70 = 6 % > 3 + 2.
        val day = readings(60.0 to 6, 120.0 to 94)
        val stop = assertIs<AimiTrialRules.Stop.Below>(AimiTrialRules.outcomeStop(base, day, emptyList()))
        assertEquals(6.0, stop.pct, 1e-9)
        assertEquals(3.0, stop.baselinePct, 1e-9)
    }

    @Test
    fun b_exactly_2_points_above_does_not_stop() {
        assertNull(AimiTrialRules.outcomeStop(base, readings(60.0 to 5, 120.0 to 95), emptyList()))
    }

    @Test
    fun c_time_in_range_more_than_5_points_under_the_mean_stops() {
        // 74 of 100 in range = 74 % < 80 - 5.
        val today = readings(120.0 to 74, 250.0 to 26)
        val stop = assertIs<AimiTrialRules.Stop.Range>(AimiTrialRules.outcomeStop(base, today, today))
        assertEquals(74.0, stop.pct, 1e-9)
    }

    @Test
    fun c_exactly_5_points_under_does_not_stop() {
        val today = readings(120.0 to 75, 250.0 to 25)
        assertNull(AimiTrialRules.outcomeStop(base, today, today))
    }

    @Test
    fun a_short_window_is_not_judged() {
        val few = readings(60.0 to AimiTrialRules.MIN_WINDOW_READINGS - 1)
        assertNull(AimiTrialRules.outcomeStop(base, few, few))
    }
}
