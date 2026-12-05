package app.aaps.pump.omnipod.o5ctl.pod.util

import app.aaps.pump.omnipod.dashctl.pod.definition.AlertType
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import app.aaps.pump.omnipod.o5ctl.util.WarningRecorder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Port of milos/o5 `O5AlertConfigBuilderTest`: the expiry alerts of a pod near its end and past it. An
 * alert whose time is over cannot be set: its timer would be a negative number. It must go to the pod
 * as off, with the other alerts of the same command still set. The pod end comes as a time here (the
 * milos/o5 test sets the pod life and the minutes since activation; `expiry` makes the same time of
 * them). Runs on the JVM and on the iOS simulator.
 */
class O5AlertConfigBuilderTest {

    /** What the pod gets for one alert: whether it is on, and its timer in minutes. */
    private class SentAlert(val on: Boolean, val minutes: Int)

    private val nowMs = 1_764_633_600_000L

    /**
     * The alerts for a pod with [hoursLeft] until its end, with the reminder 4 hours and the alert 8 hours before it.
     * A pod runs 80 hours and its end is 8 hours before that: the end is [hoursLeft] hours from now.
     */
    private fun alertsOfAPodWith(hoursLeft: Int, reminderHours: Long? = 4, alarmHours: Long? = 8): Map<Int, SentAlert> =
        buildO5ExpirationAlerts(nowMs + hoursLeft * HOUR_MS, nowMs, reminderHours, alarmHours, NoLogger).map { it.encoded }.associate { bytes ->
            val first = bytes[0].toInt() and 0xff
            val minutes = (((bytes[2].toInt() and 0xff) shl 8) or (bytes[3].toInt() and 0xff)).toShort().toInt()
            (first shr 4) to SentAlert(first and 0x08 != 0, minutes)
        }

    private fun Map<Int, SentAlert>.of(type: AlertType) = getValue(type.index.toInt())

    @Test
    fun `a pod with days left gets every alert with a time ahead`() {
        val alerts = alertsOfAPodWith(hoursLeft = 60)

        assertTrue(alerts.values.all { it.on && it.minutes > 0 })
    }

    @Test
    fun `a reminder whose time is over goes to the pod as off and the alert is still set`() {
        val alerts = alertsOfAPodWith(hoursLeft = 3)

        assertFalse(alerts.of(AlertType.USER_SET_EXPIRATION).on)
        assertEquals(0, alerts.of(AlertType.USER_SET_EXPIRATION).minutes)
        assertTrue(alerts.of(AlertType.EXPIRATION).on)
        assertTrue(alerts.of(AlertType.EXPIRATION).minutes > 0)
    }

    /** In the 8 hours a pod runs after its end the alert at its end was sent as a negative timer. */
    @Test
    fun `a pod past its end gets no negative timer`() {
        val alerts = alertsOfAPodWith(hoursLeft = -1)

        assertFalse(alerts.of(AlertType.EXPIRATION).on)
        assertEquals(0, alerts.of(AlertType.EXPIRATION).minutes)
        assertTrue(alerts.of(AlertType.EXPIRATION_IMMINENT).on)
        assertTrue(alerts.of(AlertType.EXPIRATION_IMMINENT).minutes > 0)
        assertTrue(alerts.values.none { it.minutes < 0 })
    }

    // Not in milos/o5: the exact timers, and the reminder slot when the user turned the reminder off.

    @Test
    fun `the timers are the minutes before each alert plus the 8 hours of grace`() {
        val alerts = alertsOfAPodWith(hoursLeft = 60)
        // Alarm: 60 h left - 8 h before + 8 h grace = 60 h. Imminent: 60 - 1 + 8 = 67 h. Reminder: 60 - 4 = 56 h.
        assertEquals(60 * 60, alerts.of(AlertType.EXPIRATION).minutes)
        assertEquals(67 * 60, alerts.of(AlertType.EXPIRATION_IMMINENT).minutes)
        assertEquals(56 * 60, alerts.of(AlertType.USER_SET_EXPIRATION).minutes)
    }

    @Test
    fun `the reminder slot is always sent and is off when the user turned it off`() {
        val alerts = alertsOfAPodWith(hoursLeft = 60, reminderHours = null)
        assertEquals(3, alerts.size)
        assertFalse(alerts.of(AlertType.USER_SET_EXPIRATION).on)
        assertEquals(0, alerts.of(AlertType.USER_SET_EXPIRATION).minutes)
    }

    @Test
    fun `with the alarm turned off both expiration alerts are off`() {
        val alerts = alertsOfAPodWith(hoursLeft = 60, alarmHours = null)
        assertFalse(alerts.of(AlertType.EXPIRATION).on)
        assertFalse(alerts.of(AlertType.EXPIRATION_IMMINENT).on)
    }

    @Test
    fun `a timer that is over is logged as a warning`() {
        val logger = WarningRecorder()
        buildO5ExpirationAlerts(nowMs - HOUR_MS, nowMs, 4, 8, logger)
        assertEquals(2, logger.warnings.size)
    }

    private companion object {

        const val HOUR_MS = 3_600_000L
    }
}
