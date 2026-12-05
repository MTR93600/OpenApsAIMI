package app.aaps.plugins.aps.openAPSAIMI.report

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus

/**
 * The periods the report offers. A period is made of whole local days and ends with yesterday: today is not over, so
 * it would make every share look different from one hour to the next.
 */
enum class ReportPeriod(val days: Int) {

    WEEK_1(7),
    WEEKS_2(14),
    WEEKS_4(28),
    MONTHS_2(61),
    MONTHS_3(91);

    /** The days of this period, oldest first, ending the day before [today]. */
    fun dates(today: LocalDate): List<LocalDate> = (days downTo 1).map { today.minus(DatePeriod(days = it)) }

    /** The same number of days just before [dates], to show the change against the previous period. */
    fun previousDates(today: LocalDate): List<LocalDate> = (2 * days downTo days + 1).map { today.minus(DatePeriod(days = it)) }

    companion object {

        /** The period shown when the report opens. */
        val DEFAULT = WEEKS_4
    }
}
