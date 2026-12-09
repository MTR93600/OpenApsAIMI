package app.aaps.plugins.aps.openAPSAIMI.compose

import app.aaps.plugins.aps.openAPSAIMI.compose.AimiPregnancyStatus.Kind
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The pregnancy card shows what the loop applies: same date reading, curve, stop and limits. */
class AimiPregnancyStatusTest {

    private val today = LocalDate(2027, 1, 1)

    private fun status(dueDate: String, preTdd: Double = 0.0) =
        aimiPregnancyStatus(dueDate, preTdd, maxSmbPref = 0.5, maxSmbHighBgPref = 1.2, maxIobPref = 6.0, today = today)

    @Test
    fun an_empty_date_is_not_applied() {
        val s = status("  ")
        assertEquals(Kind.NO_DATE, s.kind)
        assertFalse(s.applied)
    }

    @Test
    fun a_date_in_another_form_is_shown_as_typed_and_not_applied() {
        val s = status("15/03/2027")
        assertEquals(Kind.BAD_DATE, s.kind)
        assertEquals("15/03/2027", s.dueDateText)
        assertFalse(s.applied)
    }

    @Test
    fun week_30_shows_the_factor_and_the_limits_the_loop_uses() {
        val s = status(today.plus(DatePeriod(days = 70)).toString(), preTdd = 40.0)
        assertEquals(Kind.ACTIVE, s.kind)
        assertTrue(s.applied)
        assertEquals(30, s.week)
        assertEquals(70, s.daysUntilDue)
        assertEquals(1.5, s.factor, 1e-9)
        assertEquals(0.75, s.maxSmbU, 1e-9)
        assertEquals(1.8, s.maxSmbHighBgU, 1e-9)
        assertEquals(9.0, s.maxIobU, 1e-9)
        assertEquals(40.0, s.tddBeforePregnancy, 1e-9)
    }

    @Test
    fun past_the_due_date_it_is_applied_and_marked() {
        val s = status(today.plus(DatePeriod(days = -5)).toString())
        assertEquals(Kind.PAST_DUE, s.kind)
        assertEquals(-5, s.daysUntilDue)
        assertTrue(s.applied)
    }

    @Test
    fun after_term_and_a_date_too_far_the_limits_are_the_own_settings() {
        val stopped = status(today.plus(DatePeriod(days = -15)).toString())
        assertEquals(Kind.STOPPED, stopped.kind)
        assertFalse(stopped.applied)
        assertEquals(0.5, stopped.maxSmbU, 1e-9)
        assertEquals(6.0, stopped.maxIobU, 1e-9)
        assertEquals(Kind.TOO_FAR, status(today.plus(DatePeriod(days = 281)).toString()).kind)
    }

    // The home screen (Essential) gets the mode only while the switch is on and AIMI is the algorithm.

    @Test
    fun the_home_screen_gets_nothing_when_the_switch_is_off_or_AIMI_is_not_the_algorithm() {
        val s = status(today.plus(DatePeriod(days = 70)).toString())
        assertNull(s.toDashboard(modeOn = false, aimiActive = true))
        assertNull(s.toDashboard(modeOn = true, aimiActive = false))
    }

    @Test
    fun the_home_screen_gets_the_week_and_factor_when_applied() {
        val p = status(today.plus(DatePeriod(days = 70)).toString()).toDashboard(modeOn = true, aimiActive = true)!!
        assertTrue(p.applied)
        assertEquals(30, p.week)
        assertEquals(1.5, p.factor, 1e-9)
    }

    @Test
    fun the_home_screen_is_told_when_the_mode_is_on_but_not_applied() {
        for (due in listOf("", "15/03/2027", today.plus(DatePeriod(days = -15)).toString(), today.plus(DatePeriod(days = 281)).toString())) {
            val p = status(due).toDashboard(modeOn = true, aimiActive = true)!!
            assertFalse(p.applied, "due date '$due'")
            assertEquals(1.0, p.factor, 1e-9)
        }
    }
}
