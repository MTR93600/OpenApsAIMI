// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.tdd

import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.DAY
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.HOUR
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.MIDNIGHT
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.MINUTE
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.flatProfile
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.history
import app.aaps.plugins.aimilearning.history.BasalBlock
import app.aaps.plugins.aimilearning.history.BolusEntry
import app.aaps.plugins.aimilearning.history.ExtendedBolusEntry
import app.aaps.plugins.aimilearning.history.ProfileEntry
import app.aaps.plugins.aimilearning.history.PumpDailyTotal
import app.aaps.plugins.aimilearning.history.TempBasalEntry
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TreatmentTddTest {

    private val utc = TimeZone.UTC
    private val paris = TimeZone.of("Europe/Paris")
    private val eps = 1e-9

    private fun total(history: TreatmentHistory, from: Long = MIDNIGHT, to: Long = MIDNIGHT + DAY, zone: TimeZone = utc) =
        TreatmentTdd.totalU(history, from, to, zone)

    private fun utcMs(year: Int, month: Int, day: Int, hour: Int) =
        LocalDateTime(year, month, day, hour, 0).toInstant(utc).toEpochMilliseconds()

    @Test
    fun normal_and_smb_boluses_count_priming_does_not() {
        val h = history(
            profiles = listOf(flatProfile(0.0)),
            boluses = listOf(
                BolusEntry(MIDNIGHT, 2.0, BolusEntry.Kind.NORMAL), // window start is included
                BolusEntry(MIDNIGHT + HOUR, 0.5, BolusEntry.Kind.SMB),
                BolusEntry(MIDNIGHT + 2 * HOUR, 1.0, BolusEntry.Kind.PRIMING),
                BolusEntry(MIDNIGHT + DAY, 3.0, BolusEntry.Kind.NORMAL), // window end is left out
                BolusEntry(MIDNIGHT - 1, 4.0, BolusEntry.Kind.NORMAL),
            ),
        )
        assertEquals(2.5, total(h)!!, eps)
    }

    @Test
    fun extended_bolus_is_prorated_and_one_that_runs_a_temp_basal_counts_once() {
        val h = history(
            profiles = listOf(flatProfile(0.0)),
            extendedBoluses = listOf(
                ExtendedBolusEntry(MIDNIGHT - HOUR, 3 * HOUR, 3.0, emulatesTempBasal = false), // 2 of its 3 hours are in the window
                ExtendedBolusEntry(MIDNIGHT + HOUR, HOUR, 5.0, emulatesTempBasal = true), // counted by the basal part only
            ),
        )
        assertEquals(2.0 + 5.0, total(h)!!, eps)
    }

    @Test
    fun extended_bolus_that_runs_a_temp_basal_is_an_absolute_temp_basal() {
        // Dana R "use extended boluses": no temporary basal record, only the extended bolus, which
        // holds the part above the profile basal (2 U over 1 h = 2 U/h on top of 1 U/h).
        val h = history(extendedBoluses = listOf(ExtendedBolusEntry(MIDNIGHT + HOUR, HOUR, 2.0, emulatesTempBasal = true)))
        assertEquals(24.0 + 2.0, total(h)!!, eps)
        // Prorated by the window like a temporary basal: half of it is in this window.
        assertEquals(0.5 * 3.0, total(h, from = MIDNIGHT + HOUR, to = MIDNIGHT + HOUR + 30 * MINUTE)!!, eps)
    }

    @Test
    fun a_temp_basal_record_wins_over_an_extended_bolus_that_runs_a_temp_basal() {
        val h = history(
            tempBasals = listOf(TempBasalEntry(MIDNIGHT + HOUR, HOUR, 0.5, isAbsolute = true, isPumpSuspend = false)),
            extendedBoluses = listOf(ExtendedBolusEntry(MIDNIGHT + HOUR, HOUR, 2.0, emulatesTempBasal = true)),
        )
        assertEquals(23.0 + 0.5, total(h)!!, eps)
    }

    @Test
    fun extended_bolus_temp_basal_adds_the_profile_basal_at_its_start() {
        // As AAPS EB.toTemporaryBasal: one rate for the whole extended bolus, from the basal at its start.
        // Blocks: 00-01 h at 1 U/h, 01-24 h at 2 U/h. Extended bolus 00:30 to 01:30, 1 U.
        val profile = ProfileEntry(MIDNIGHT - 30 * DAY, 0L, listOf(BasalBlock(HOUR, 1.0), BasalBlock(23 * HOUR, 2.0)))
        val h = history(
            profiles = listOf(profile),
            extendedBoluses = listOf(ExtendedBolusEntry(MIDNIGHT + 30 * MINUTE, HOUR, 1.0, emulatesTempBasal = true)),
        )
        // 00:00-00:30 at 1, 00:30-01:30 at 1 + 1, 01:30-24:00 at 2.
        assertEquals(0.5 + 2.0 + 22.5 * 2.0, total(h)!!, eps)
    }

    @Test
    fun extended_bolus_temp_basal_without_profile_gives_no_basal() {
        // The profile starts 10 min after the extended bolus: as AAPS, the two steps without a
        // profile get no basal, the extended bolus included.
        val h = history(
            profiles = listOf(flatProfile(1.0, from = MIDNIGHT + 10 * MINUTE)),
            extendedBoluses = listOf(ExtendedBolusEntry(MIDNIGHT, 10 * MINUTE, 6.0, emulatesTempBasal = true)),
        )
        assertEquals((288 - 2) * 5.0 / 60.0, total(h)!!, eps)
    }

    @Test
    fun profile_basal_is_read_at_the_local_hour() {
        // Local blocks: 00-06 h at 1 U/h, 06-24 h at 2 U/h.
        val profile = ProfileEntry(MIDNIGHT - 30 * DAY, 0L, listOf(BasalBlock(6 * HOUR, 1.0), BasalBlock(18 * HOUR, 2.0)))
        val h = history(profiles = listOf(profile))
        // 00:00-06:00 UTC is 01:00-07:00 in Paris in November: 5 h at 1 U/h and 1 h at 2 U/h.
        assertEquals(6.0, total(h, to = MIDNIGHT + 6 * HOUR, zone = utc)!!, eps)
        assertEquals(7.0, total(h, to = MIDNIGHT + 6 * HOUR, zone = paris)!!, eps)
    }

    @Test
    fun absolute_temp_basal_replaces_the_profile_rate() {
        val h = history(tempBasals = listOf(TempBasalEntry(MIDNIGHT, HOUR, 0.0, isAbsolute = true, isPumpSuspend = false)))
        assertEquals(23.0, total(h)!!, eps)
    }

    @Test
    fun percent_temp_basal_scales_the_profile_rate() {
        val h = history(tempBasals = listOf(TempBasalEntry(MIDNIGHT, HOUR, 200.0, isAbsolute = false, isPumpSuspend = false)))
        assertEquals(25.0, total(h)!!, eps)
    }

    @Test
    fun up_to_five_percent_of_steps_without_profile_is_accepted() {
        // 24 h = 288 steps, 5 % = 14.4 steps. 14 steps without profile: still computed.
        val h = history(profiles = listOf(flatProfile(1.0, from = MIDNIGHT + 14 * 5 * MINUTE)))
        assertEquals((288 - 14) * 5.0 / 60.0, total(h)!!, eps)
    }

    @Test
    fun more_than_five_percent_of_steps_without_profile_gives_null() {
        val h = history(profiles = listOf(flatProfile(1.0, from = MIDNIGHT + 15 * 5 * MINUTE)))
        assertNull(total(h))
    }

    @Test
    fun an_expired_temporary_profile_falls_back_to_the_earlier_one() {
        val h = history(profiles = listOf(flatProfile(1.0), flatProfile(2.0, from = MIDNIGHT, durationMs = HOUR)))
        assertEquals(25.0, total(h)!!, eps)
    }

    @Test
    fun features_divide_each_window_by_its_hours() {
        val tick = MIDNIGHT + 10 * HOUR
        val h = history(
            boluses = listOf(
                BolusEntry(tick - HOUR, 24.0, BolusEntry.Kind.NORMAL), // in 7 d, 48 h and 24 h, not in the previous day
                BolusEntry(MIDNIGHT - 12 * HOUR, 12.0, BolusEntry.Kind.SMB), // in every window
            ),
        )
        val f = assertNotNull(TreatmentTdd.features(h, tick, utc))
        assertEquals((168.0 + 36.0) / 168.0, f.tdd7dPerHour, eps)
        assertEquals((48.0 + 36.0) / 48.0, f.tdd2dPerHour, eps)
        assertEquals((24.0 + 36.0) / 24.0, f.tdd24hPerHour, eps)
        assertEquals((24.0 + 12.0) / 24.0, f.tddDailyPerHour, eps)
    }

    @Test
    fun all_four_features_are_null_when_one_window_lacks_a_profile() {
        val tick = MIDNIGHT + 10 * HOUR
        // The only profile ends 2 h before the tick: 24 of 2016 steps (1.2 %) in 7 days,
        // but 24 of 288 steps (8.3 %) in 24 h.
        val h = history(profiles = listOf(flatProfile(1.0, from = tick - 30 * DAY, durationMs = 30 * DAY - 2 * HOUR)))
        assertNotNull(TreatmentTdd.totalU(h, tick - 7 * DAY, tick, utc))
        assertNull(TreatmentTdd.totalU(h, tick - DAY, tick, utc))
        assertNull(TreatmentTdd.features(h, tick, utc))
    }

    @Test
    fun previous_day_is_23_hours_on_the_spring_change() {
        // Paris moves to summer time on Sunday 2026-03-29.
        val tick = LocalDateTime(2026, 3, 30, 10, 0).toInstant(paris).toEpochMilliseconds()
        val day = TreatmentTdd.previousLocalDay(tick, paris)
        assertEquals(utcMs(2026, 3, 28, 23), day.startMs)
        assertEquals(utcMs(2026, 3, 29, 22), day.endMs)

        val h = history(profiles = listOf(flatProfile(1.0, from = tick - 30 * DAY)))
        assertEquals(23.0 / 24.0, TreatmentTdd.features(h, tick, paris)!!.tddDailyPerHour, eps)
    }

    @Test
    fun previous_day_is_25_hours_on_the_autumn_change() {
        // Paris moves back to winter time on Sunday 2026-10-25.
        val tick = LocalDateTime(2026, 10, 26, 10, 0).toInstant(paris).toEpochMilliseconds()
        val day = TreatmentTdd.previousLocalDay(tick, paris)
        assertEquals(utcMs(2026, 10, 24, 22), day.startMs)
        assertEquals(utcMs(2026, 10, 25, 23), day.endMs)
    }

    @Test
    fun previous_day_just_after_midnight_is_the_day_before() {
        val day = TreatmentTdd.previousLocalDay(MIDNIGHT + 1, utc)
        assertEquals(MIDNIGHT - DAY, day.startMs)
        assertEquals(MIDNIGHT, day.endMs)
    }

    @Test
    fun f5_days_are_every_full_local_day_that_overlaps_the_7_day_window() {
        val tick = MIDNIGHT + 10 * HOUR
        val days = TreatmentTdd.localDaysOfTddWindow(tick, utc)
        // tick - 7 d is at 10:00 on day J-7: days J-7 to J-1, the day of the tick is left out.
        assertEquals(7, days.size)
        assertEquals(DayWindow(MIDNIGHT - 7 * DAY, MIDNIGHT - 6 * DAY), days.first())
        assertEquals(DayWindow(MIDNIGHT - DAY, MIDNIGHT), days.last())
        for (i in 1 until days.size) assertEquals(days[i - 1].endMs, days[i].startMs)
    }

    @Test
    fun f5_days_on_a_tick_at_midnight() {
        val days = TreatmentTdd.localDaysOfTddWindow(MIDNIGHT, utc)
        assertEquals(7, days.size)
        assertEquals(MIDNIGHT - 7 * DAY, days.first().startMs)
        assertEquals(MIDNIGHT, days.last().endMs)
    }

    @Test
    fun f5_window_is_divergent_when_one_day_is() {
        val tick = MIDNIGHT + 10 * HOUR
        // Flat profile: every day gives 24 U.
        val fine = (1..7).map { PumpDailyTotal(MIDNIGHT - it * DAY, totalU = 24.0, basalU = 0.0, bolusU = 0.0) }
        assertFalse(TreatmentTdd.isTddWindowDivergent(history(pumpDailyTotals = fine), tick, utc))
        val dayJ3 = fine.map { if (it.timestamp == MIDNIGHT - 3 * DAY) it.copy(totalU = 40.0) else it }
        assertTrue(TreatmentTdd.isTddWindowDivergent(history(pumpDailyTotals = dayJ3), tick, utc))
        val dayJ7 = fine.map { if (it.timestamp == MIDNIGHT - 7 * DAY) it.copy(totalU = 40.0) else it }
        assertTrue(TreatmentTdd.isTddWindowDivergent(history(pumpDailyTotals = dayJ7), tick, utc))
        // The day of the tick is never checked (known limit).
        val today = fine + PumpDailyTotal(MIDNIGHT + HOUR, totalU = 40.0, basalU = 0.0, bolusU = 0.0)
        assertFalse(TreatmentTdd.isTddWindowDivergent(history(pumpDailyTotals = today), tick, utc))
    }

    @Test
    fun divergence_is_more_than_twenty_percent_of_the_pump_total() {
        assertFalse(TreatmentTdd.isDivergent(24.0, PumpDailyTotal(MIDNIGHT, totalU = 30.0, basalU = 0.0, bolusU = 0.0))) // exactly 20 %
        assertTrue(TreatmentTdd.isDivergent(24.0, PumpDailyTotal(MIDNIGHT, totalU = 31.0, basalU = 0.0, bolusU = 0.0)))
        // A total of 0 means basal + bolus.
        assertFalse(TreatmentTdd.isDivergent(24.0, PumpDailyTotal(MIDNIGHT, totalU = 0.0, basalU = 12.0, bolusU = 12.0)))
        // A small total is compared to at least 1 U.
        assertFalse(TreatmentTdd.isDivergent(0.6, PumpDailyTotal(MIDNIGHT, totalU = 0.5, basalU = 0.0, bolusU = 0.0)))
    }

    @Test
    fun a_day_is_divergent_only_when_the_pump_reported_it() {
        val day = DayWindow(MIDNIGHT - DAY, MIDNIGHT) // flat profile: 24 U recomputed
        assertFalse(TreatmentTdd.isDayDivergent(history(), day, utc))
        val far = history(pumpDailyTotals = listOf(PumpDailyTotal(MIDNIGHT - DAY, totalU = 40.0, basalU = 0.0, bolusU = 0.0)))
        assertTrue(TreatmentTdd.isDayDivergent(far, day, utc))
        val close = history(pumpDailyTotals = listOf(PumpDailyTotal(MIDNIGHT - DAY, totalU = 25.0, basalU = 0.0, bolusU = 0.0)))
        assertFalse(TreatmentTdd.isDayDivergent(close, day, utc))
        // A total of another day is not used.
        val otherDay = history(pumpDailyTotals = listOf(PumpDailyTotal(MIDNIGHT, totalU = 40.0, basalU = 0.0, bolusU = 0.0)))
        assertFalse(TreatmentTdd.isDayDivergent(otherDay, day, utc))
    }

    @Test
    fun a_u200_pump_total_is_turned_into_real_insulin_before_the_check() {
        val day = DayWindow(MIDNIGHT - DAY, MIDNIGHT) // flat profile: 24 U of real insulin
        val u200 = listOf(flatProfile().copy(concentration = 2.0))
        // The pump counts in its own units: 24 U of U200 insulin is 12 pump units.
        val pumpHalf = history(profiles = u200, pumpDailyTotals = listOf(PumpDailyTotal(MIDNIGHT - DAY, totalU = 12.0, basalU = 0.0, bolusU = 0.0)))
        assertFalse(TreatmentTdd.isDayDivergent(pumpHalf, day, utc))
        // 24 pump units of U200 are 48 U: a real difference is still found.
        val pumpSame = history(profiles = u200, pumpDailyTotals = listOf(PumpDailyTotal(MIDNIGHT - DAY, totalU = 24.0, basalU = 0.0, bolusU = 0.0)))
        assertTrue(TreatmentTdd.isDayDivergent(pumpSame, day, utc))
    }

    @Test
    fun a_day_with_two_concentrations_is_not_checked() {
        val day = DayWindow(MIDNIGHT - DAY, MIDNIGHT)
        // U100 until noon, U200 from noon: the pump total mixes two units.
        val profiles = listOf(flatProfile(), flatProfile(from = MIDNIGHT - 12 * HOUR).copy(concentration = 2.0))
        val h = history(profiles = profiles, pumpDailyTotals = listOf(PumpDailyTotal(MIDNIGHT - DAY, totalU = 100.0, basalU = 0.0, bolusU = 0.0)))
        assertNull(TreatmentTdd.concentrationOfDay(h, day))
        assertFalse(TreatmentTdd.isDayDivergent(h, day, utc))
        // The day after has one concentration again.
        assertEquals(2.0, TreatmentTdd.concentrationOfDay(h, DayWindow(MIDNIGHT, MIDNIGHT + DAY)))
    }

    @Test
    fun the_concentration_of_a_day_without_profile_is_unknown() {
        assertNull(TreatmentTdd.concentrationOfDay(history(profiles = emptyList()), DayWindow(MIDNIGHT - DAY, MIDNIGHT)))
        assertEquals(1.0, TreatmentTdd.concentrationOfDay(history(), DayWindow(MIDNIGHT - DAY, MIDNIGHT)))
    }
}
