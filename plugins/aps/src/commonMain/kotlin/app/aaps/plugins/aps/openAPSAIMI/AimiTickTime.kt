package app.aaps.plugins.aps.openAPSAIMI

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * The time of one AIMI tick: one instant and one time zone, for the whole tick.
 *
 * The caller of `determine_basal` makes it one time, before the tick, with [of]. The tick takes
 * every time and every local hour from it and reads no clock. So two reads inside one tick give the
 * same value, and a recorded tick can be run again with the same time.
 *
 * The local fields ([hour], [minute], [second], [calendarDayOfWeek], [localDate]) are worked out
 * one time, when the value is made.
 *
 * @property epochMs the instant of the tick, in milliseconds since the epoch.
 * @property zone the time zone the tick reads local time in.
 */
class AimiTickTime private constructor(
    val epochMs: Long,
    val zone: TimeZone,
) {

    internal val civil: AimiCivilClock = aimiCivilClock(epochMs, zone)

    /** The local date of the tick in [zone]. The cycle and the pregnancy code count their days from it. */
    val localDate: LocalDate = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(zone).date

    /** The id of [zone], for example `Europe/Paris`. This is what a capture stores. */
    val zoneId: String
        get() = zone.id

    /** Local hour of the day, 0 to 23. */
    val hour: Int
        get() = civil.hour

    /** Local minute of the hour, 0 to 59. */
    val minute: Int
        get() = civil.minute

    /** Local second of the minute, 0 to 59. */
    val second: Int
        get() = civil.second

    /** Local day of the week in the `java.util.Calendar` numbering: Sunday is 1, Saturday is 7. */
    val calendarDayOfWeek: Int
        get() = civil.calendarDayOfWeek

    /** True on a local Saturday or Sunday. */
    val weekend: Boolean
        get() = calendarDayOfWeek == 1 || calendarDayOfWeek == 7

    override fun equals(other: Any?): Boolean = other is AimiTickTime && other.epochMs == epochMs && other.zone == zone

    override fun hashCode(): Int = 31 * epochMs.hashCode() + zone.hashCode()

    override fun toString(): String = "AimiTickTime(epochMs=$epochMs, zoneId=$zoneId)"

    companion object {

        /**
         * The time of a tick at [epochMs] in [zone]. The default zone is the zone of the phone, read
         * here one time: this is the only place where a tick gets its zone from the system.
         */
        fun of(epochMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()): AimiTickTime = AimiTickTime(epochMs, zone)
    }
}
