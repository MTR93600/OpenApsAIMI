// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.history

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TreatmentHistoryTest {

    private val hour = 60 * 60_000L

    @Test
    fun lists_are_sorted_whatever_the_input_order() {
        val h = TreatmentHistory(carbs = listOf(CarbsEntry(3, 1.0), CarbsEntry(1, 1.0), CarbsEntry(2, 1.0)))
        assertEquals(listOf(1L, 2L, 3L), h.carbs.map { it.timestamp })
    }

    @Test
    fun between_includes_both_ends() {
        val list = listOf(GlucoseEntry(10, 1.0), GlucoseEntry(20, 1.0), GlucoseEntry(30, 1.0), GlucoseEntry(40, 1.0))
        assertEquals(listOf(20L, 30L), list.between(20, 30) { it.timestamp }.map { it.timestamp })
        assertTrue(list.between(41, 50) { it.timestamp }.isEmpty())
        assertTrue(list.between(30, 20) { it.timestamp }.isEmpty())
    }

    @Test
    fun profile_at_skips_an_expired_temporary_switch() {
        val permanent = ProfileEntry(0, 0, listOf(BasalBlock(24 * hour, 1.0)))
        val temporary = ProfileEntry(10 * hour, hour, listOf(BasalBlock(24 * hour, 2.0)))
        val h = TreatmentHistory(profiles = listOf(permanent, temporary))
        assertEquals(temporary, h.profileAt(10 * hour + 1))
        assertEquals(permanent, h.profileAt(11 * hour))
        assertNull(TreatmentHistory(profiles = listOf(temporary)).profileAt(11 * hour))
    }

    @Test
    fun basal_after_the_last_block_uses_the_last_block() {
        val profile = ProfileEntry(0, 0, listOf(BasalBlock(hour, 1.0), BasalBlock(hour, 2.0)))
        assertEquals(1.0, profile.basalAt(0))
        assertEquals(2.0, profile.basalAt(hour))
        assertEquals(2.0, profile.basalAt(5 * hour))
        assertNull(ProfileEntry(0, 0, emptyList()).basalAt(0))
    }

    @Test
    fun temp_basal_at_takes_the_last_started_running_one() {
        val long = TempBasalEntry(0, 80 * hour, 0.0, isAbsolute = true, isPumpSuspend = true)
        val short = TempBasalEntry(10 * hour, hour, 1.5, isAbsolute = true, isPumpSuspend = false)
        val h = TreatmentHistory(tempBasals = listOf(long, short))
        assertEquals(short, h.tempBasalAt(10 * hour))
        // The short one has ended: the long one, started earlier, still runs.
        assertEquals(long, h.tempBasalAt(12 * hour))
        assertEquals(listOf(long, short), h.tempBasalsActiveAt(10 * hour))
        assertNull(h.tempBasalAt(80 * hour))
    }

    @Test
    fun running_mode_follows_the_aaps_rule() {
        val closed = RunningModeEntry(0, 0, stopsClosedLoop = false)
        val suspend = RunningModeEntry(10 * hour, hour, stopsClosedLoop = true)
        val h = TreatmentHistory(runningModes = listOf(closed, suspend))
        assertEquals(suspend, h.runningModeAt(10 * hour + 1))
        assertEquals(closed, h.runningModeAt(11 * hour)) // the temporary mode has ended
        // A permanent mode set during a temporary one wins: it started later.
        val open = RunningModeEntry(10 * hour + 30 * 60_000L, 0, stopsClosedLoop = true)
        val h2 = TreatmentHistory(runningModes = listOf(closed, RunningModeEntry(10 * hour, 2 * hour, stopsClosedLoop = false), open))
        assertEquals(open, h2.runningModeAt(11 * hour))
        assertNull(TreatmentHistory().runningModeAt(hour))
    }

    @Test
    fun temp_target_at_needs_a_running_target() {
        val h = TreatmentHistory(tempTargets = listOf(TempTargetEntry(hour, hour), TempTargetEntry(5 * hour, 0)))
        assertEquals(TempTargetEntry(hour, hour), h.tempTargetAt(hour + 1))
        assertNull(h.tempTargetAt(2 * hour))
        assertNull(h.tempTargetAt(5 * hour))
    }

    @Test
    fun window_reads_eight_days_of_insulin_and_six_hours_of_the_rest() {
        val w = HistoryWindow.forTicks(firstTickMs = 100 * 24 * hour, lastTickMs = 101 * 24 * hour)
        // 7 days for the TDD, plus the full local day that holds tick - 7 d (F5), plus margin.
        assertEquals(100 * 24 * hour - 8 * 24 * hour - 2 * hour, w.treatmentsFromMs)
        assertEquals(100 * 24 * hour - 6 * hour, w.recentFromMs)
        assertEquals(101 * 24 * hour + 45 * 60_000L, w.toMs)
    }

    @Test
    fun emulated_temp_basal_is_only_an_extended_bolus_that_runs_a_temp_basal() {
        val h = TreatmentHistory(
            extendedBoluses = listOf(
                ExtendedBolusEntry(0, 3 * hour, 3.0, emulatesTempBasal = false),
                ExtendedBolusEntry(hour, hour, 2.0, emulatesTempBasal = true),
                ExtendedBolusEntry(hour + hour / 2, hour, 1.0, emulatesTempBasal = true),
            ),
        )
        assertNull(h.emulatedTempBasalAt(hour / 2)) // only the real extended bolus runs
        assertEquals(2.0, h.emulatedTempBasalAt(hour)?.amountU)
        assertEquals(1.0, h.emulatedTempBasalAt(hour + hour / 2)?.amountU) // the last started wins
        assertEquals(1.0, h.emulatedTempBasalAt(2 * hour)?.amountU)
        assertNull(h.emulatedTempBasalAt(2 * hour + hour / 2)) // end is left out
        assertEquals(2.0, ExtendedBolusEntry(0, hour / 2, 1.0, emulatesTempBasal = true).rateUPerH)
        assertEquals(0.0, ExtendedBolusEntry(0, 0, 1.0, emulatesTempBasal = true).rateUPerH)
    }

    @Test
    fun pump_total_of_zero_means_basal_plus_bolus() {
        assertEquals(30.0, PumpDailyTotal(0, totalU = 0.0, basalU = 10.0, bolusU = 20.0).effectiveTotalU)
        assertEquals(25.0, PumpDailyTotal(0, totalU = 25.0, basalU = 10.0, bolusU = 20.0).effectiveTotalU)
    }
}
