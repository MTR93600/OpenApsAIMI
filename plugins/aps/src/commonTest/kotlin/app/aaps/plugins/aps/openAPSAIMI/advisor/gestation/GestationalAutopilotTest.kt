package app.aaps.plugins.aps.openAPSAIMI.advisor.gestation

import app.aaps.plugins.aps.openAPSAIMI.advisor.gestation.GestationalAutopilot.Companion.factorForWeek
import app.aaps.plugins.aps.openAPSAIMI.advisor.gestation.GestationalAutopilot.Status
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The pregnancy curve and the rules that stop it. */
class GestationalAutopilotTest {

    private val autopilot = GestationalAutopilot()
    private val today = LocalDate(2027, 1, 1)

    /** The state on [today] for a pregnancy at [days] days (0 = first day of the last period). */
    private fun stateAtDay(days: Int) =
        autopilot.calculateState(today.plus(DatePeriod(days = GestationalAutopilot.PREGNANCY_DAYS - days)), today)

    @Test
    fun the_curve_keeps_the_values_of_each_period() {
        assertEquals(0.95, factorForWeek(4.0), 1e-9)
        assertEquals(0.85, factorForWeek(10.0), 1e-9)
        assertEquals(1.0, factorForWeek(14.0), 1e-9)
        assertEquals(1.2, factorForWeek(21.0), 1e-9)
        assertEquals(1.4, factorForWeek(28.0), 1e-9)
        assertEquals(1.8, factorForWeek(36.0), 1e-9)
        assertEquals(1.7, factorForWeek(40.0), 1e-9)
    }

    @Test
    fun the_factor_never_jumps_from_one_day_to_the_next() {
        // Before: -10 % overnight at 8 SA and +10 % at 12 SA. A day now moves the curve by about 1 % at
        // most (12 -> 14 SA is the steepest part: 0.15 over 14 days). The applied value is rounded to
        // 0.01, so it moves by 0.02 at most.
        for (day in 1..294) {
            val curveStep = abs(factorForWeek(day / 7.0) - factorForWeek((day - 1) / 7.0))
            assertTrue(curveStep <= 0.011, "day $day moves the curve by $curveStep")
            val appliedStep = abs(stateAtDay(day).resistanceFactor - stateAtDay(day - 1).resistanceFactor)
            assertTrue(appliedStep <= 0.0201, "day $day moves the applied factor by $appliedStep")
        }
    }

    @Test
    fun the_basal_rises_week_after_week_in_the_second_and_third_trimester() {
        var previous = stateAtDay(14 * 7).resistanceFactor
        for (week in 15..36) {
            val now = stateAtDay(week * 7).resistanceFactor
            assertTrue(now > previous, "week $week: $now is not above $previous")
            previous = now
        }
    }

    @Test
    fun a_pregnancy_before_the_due_date_is_applied() {
        val state = stateAtDay(30 * 7)
        assertEquals(Status.ACTIVE, state.status)
        assertTrue(state.applied)
        assertEquals(30.0, state.gestationalWeek, 1e-9)
        assertEquals(1.5, state.resistanceFactor, 1e-9)
    }

    @Test
    fun past_the_due_date_it_is_still_applied_but_marked() {
        val state = stateAtDay(GestationalAutopilot.PREGNANCY_DAYS + 5)
        assertEquals(Status.ACTIVE_PAST_DUE_DATE, state.status)
        assertTrue(state.applied)
        assertEquals(1.7, state.resistanceFactor, 1e-9)
    }

    @Test
    fun two_weeks_after_the_due_date_the_mode_stops_by_itself() {
        val lastDay = stateAtDay(GestationalAutopilot.PREGNANCY_DAYS + GestationalAutopilot.POST_TERM_STOP_DAYS)
        assertTrue(lastDay.applied)
        val after = stateAtDay(GestationalAutopilot.PREGNANCY_DAYS + GestationalAutopilot.POST_TERM_STOP_DAYS + 1)
        assertEquals(Status.STOPPED_POST_TERM, after.status)
        assertFalse(after.applied)
        assertEquals(1.0, after.resistanceFactor, 1e-9)
        // Months later it stays stopped: a forgotten switch never keeps x1.7 after birth.
        assertFalse(stateAtDay(GestationalAutopilot.PREGNANCY_DAYS + 200).applied)
    }

    @Test
    fun a_due_date_more_than_280_days_away_is_a_wrong_date() {
        val state = autopilot.calculateState(today.plus(DatePeriod(days = 281)), today)
        assertEquals(Status.DATE_TOO_FAR, state.status)
        assertFalse(state.applied)
        assertEquals(1.0, state.resistanceFactor, 1e-9)
    }

    @Test
    fun the_dynamic_isf_gets_only_the_rise_the_tdd_does_not_show_yet() {
        // Curve x1.5, TDD 40 -> 48 U/day (x1.2 already in the dynamic ISF): 1.5 / 1.2 = 1.25 left.
        assertEquals(1.25, GestationalAutopilot.dynamicIsfFactor(1.5, tddNow = 48.0, tddBeforePregnancy = 40.0), 1e-9)
    }

    @Test
    fun the_dynamic_isf_gets_nothing_more_when_the_tdd_already_rose_as_much() {
        assertEquals(1.0, GestationalAutopilot.dynamicIsfFactor(1.5, tddNow = 60.0, tddBeforePregnancy = 40.0), 1e-9)
        // TDD rose more than the curve: it never goes the other way (no ISF raised by the mode).
        assertEquals(1.0, GestationalAutopilot.dynamicIsfFactor(1.5, tddNow = 80.0, tddBeforePregnancy = 40.0), 1e-9)
    }

    @Test
    fun the_dynamic_isf_never_gets_more_than_the_curve() {
        // TDD fell (loop delivered less): still the curve at most, never more.
        assertEquals(1.5, GestationalAutopilot.dynamicIsfFactor(1.5, tddNow = 30.0, tddBeforePregnancy = 40.0), 1e-9)
    }

    @Test
    fun in_the_first_trimester_the_dynamic_isf_stays_between_the_curve_and_one() {
        // Curve x0.85 (more sensitive). TDD 40 -> 36 (x0.9 already): 0.85 / 0.9 = 0.944 left.
        assertEquals(0.85 / 0.9, GestationalAutopilot.dynamicIsfFactor(0.85, tddNow = 36.0, tddBeforePregnancy = 40.0), 1e-9)
        assertEquals(1.0, GestationalAutopilot.dynamicIsfFactor(0.85, tddNow = 30.0, tddBeforePregnancy = 40.0), 1e-9)
        assertEquals(0.85, GestationalAutopilot.dynamicIsfFactor(0.85, tddNow = 50.0, tddBeforePregnancy = 40.0), 1e-9)
    }

    @Test
    fun without_the_tdd_before_pregnancy_the_full_curve_is_used() {
        assertEquals(1.5, GestationalAutopilot.dynamicIsfFactor(1.5, tddNow = 48.0, tddBeforePregnancy = 0.0), 1e-9)
        assertEquals(1.5, GestationalAutopilot.dynamicIsfFactor(1.5, tddNow = Double.NaN, tddBeforePregnancy = 40.0), 1e-9)
        assertEquals(1.0, GestationalAutopilot.dynamicIsfFactor(Double.NaN, tddNow = 48.0, tddBeforePregnancy = 40.0), 1e-9)
    }

    @Test
    fun the_multipliers_raise_basal_and_lower_isf_and_cr() {
        val m = autopilot.getProfileMultipliers(stateAtDay(30 * 7))
        assertEquals(1.5, m.getValue("basal"), 1e-9)
        assertEquals(1.0 / 1.5, m.getValue("isf"), 1e-9)
        assertEquals(1.0 / 1.5, m.getValue("cr"), 1e-9)
    }
}
