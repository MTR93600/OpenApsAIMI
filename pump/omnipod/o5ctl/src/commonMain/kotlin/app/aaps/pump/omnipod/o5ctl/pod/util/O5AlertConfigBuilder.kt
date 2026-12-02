package app.aaps.pump.omnipod.o5ctl.pod.util

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.omnipod.dashctl.driver.DashActivation
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertConfiguration
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertTrigger
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertType
import app.aaps.pump.omnipod.dashctl.pod.definition.BeepRepetitionType
import app.aaps.pump.omnipod.dashctl.pod.definition.BeepType
import app.aaps.pump.omnipod.dashctl.pod.definition.PodConstants

/**
 * The expiration, expiration imminent and user reminder alerts of an Omnipod 5 pod: the math of the
 * Dash activation part 2, with two O5 rules:
 * - the USER_SET_EXPIRATION reminder is always in the list, off when the user turned it off or its time
 *   is over. ProgramAlerts only changes the slots it carries, so leaving it out would keep an old
 *   reminder beeping;
 * - an alert whose time is over goes to the pod as off with a 0 timer (a negative timer cannot be set),
 *   and the other alerts of the command are still set.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../pod/util/O5AlertConfigBuilder.kt`
 * (`buildO5ExpirationAlerts`), same values. Changes required by KMP, same results:
 * - the settings come as parameters (the hours, or null when the user turned the alert off) instead of
 *   the Android `Preferences`, and the pod end as [expiryMs] ([app.aaps.pump.omnipod.dashctl.session.DashPodStateManager.expiryMs],
 *   the same formula as milos/o5 `expiry`);
 * - `java.time.Duration` is plain milliseconds; minutes are whole minutes as `Duration.toMinutes`
 *   gives them ([DashActivation.wholeMinutes]), only taken when the delay is not negative.
 *
 * @param reminderHours hours before the end for the reminder, null when the user turned it off.
 * @param alarmHours hours before the end for the expiration alarm, null when the user turned it off.
 */
fun buildO5ExpirationAlerts(
    expiryMs: Long,
    nowMs: Long,
    reminderHours: Long?,
    alarmHours: Long?,
    aapsLogger: AAPSLogger,
): List<AlertConfiguration> {
    val podLifeLeftMs = expiryMs - nowMs

    val expirationAlarmEnabled = alarmHours != null && alarmHours > 0
    val alarmHoursOrDefault = alarmHours ?: PodConstants.POD_EXPIRATION_ALERT_HOURS_REMAINING_DEFAULT
    val expirationAlarmDelayMs = podLifeLeftMs - alarmHoursOrDefault * MS_PER_HOUR + GRACE_HOURS * MS_PER_HOUR
    val expirationImminentDelayMs =
        podLifeLeftMs - PodConstants.POD_EXPIRATION_IMMINENT_ALERT_HOURS_REMAINING * MS_PER_HOUR + GRACE_HOURS * MS_PER_HOUR

    // An alert whose time is over cannot be set: its timer would be a negative number. It goes to the pod as off,
    // as the reminder below, and the other alerts of the same command are still saved.
    val alarmActive = expirationAlarmEnabled && expirationAlarmDelayMs >= 0
    val imminentActive = expirationAlarmEnabled && expirationImminentDelayMs >= 0
    if (expirationAlarmEnabled && !(alarmActive && imminentActive)) {
        aapsLogger.warn(
            LTag.PUMPBTCOMM,
            "buildO5ExpirationAlerts negative expiryAlarmDuration=$expirationAlarmDelayMs ms expiryImminentDuration=$expirationImminentDelayMs ms"
        )
    }

    val alerts = mutableListOf(
        AlertConfiguration(
            AlertType.EXPIRATION,
            enabled = alarmActive,
            durationInMinutes = (alarmHoursOrDefault * MINUTES_PER_HOUR - 60).toShort(),
            autoOff = false,
            AlertTrigger.TimerTrigger(if (alarmActive) DashActivation.wholeMinutes(expirationAlarmDelayMs).toShort() else 0),
            BeepType.FOUR_TIMES_BIP_BEEP,
            BeepRepetitionType.XXX3
        ),
        AlertConfiguration(
            AlertType.EXPIRATION_IMMINENT,
            enabled = imminentActive,
            durationInMinutes = 0,
            autoOff = false,
            AlertTrigger.TimerTrigger(if (imminentActive) DashActivation.wholeMinutes(expirationImminentDelayMs).toShort() else 0),
            BeepType.FOUR_TIMES_BIP_BEEP,
            BeepRepetitionType.XXX4
        )
    )

    val userExpiryReminderEnabled = reminderHours != null && reminderHours > 0
    val userExpiryReminderDelayMs =
        podLifeLeftMs - (reminderHours ?: (PodConstants.MAX_POD_LIFETIME.inWholeHours + 1)) * MS_PER_HOUR
    val reminderActive = userExpiryReminderEnabled && userExpiryReminderDelayMs >= 0
    if (userExpiryReminderEnabled && userExpiryReminderDelayMs < 0) {
        aapsLogger.warn(LTag.PUMPBTCOMM, "buildO5ExpirationAlerts negative expiryAlertDuration=$userExpiryReminderDelayMs ms")
    }
    alerts.add(
        AlertConfiguration(
            AlertType.USER_SET_EXPIRATION,
            enabled = reminderActive,
            durationInMinutes = 0,
            autoOff = false,
            AlertTrigger.TimerTrigger(if (reminderActive) DashActivation.wholeMinutes(userExpiryReminderDelayMs).toShort() else 0),
            BeepType.FOUR_TIMES_BIP_BEEP,
            BeepRepetitionType.EVERY_MINUTE_AND_EVERY_15_MIN
        )
    )
    return alerts
}

private const val MS_PER_HOUR = 3_600_000L
private const val MINUTES_PER_HOUR = 60L

/** milos/o5 and Android add 8 hours to the expiration alarms "for grace period". */
private const val GRACE_HOURS = 8L
