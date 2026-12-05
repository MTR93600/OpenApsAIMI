package app.aaps.plugins.aps.openAPSAIMI.report

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/**
 * Reads the body history of one local day for the report: steps and heart rate per hour, the night before the day,
 * resting heart rate and HRV, and the contexts the person declared.
 *
 * **Read only, and for the report only.** The loop never reads this. A binding opens its own reads and changes
 * nothing that the loop reads (the heart rate and steps writers, the physio managers and the Health Connect or
 * HealthKit caches stay as they are).
 *
 * A value that is not known is `null`, never 0: an hour with no step row is not an hour without steps.
 *
 * - Android: steps and heart rate from the database (`StepsCount`, `HeartRate`), sleep, resting heart rate and HRV
 *   (RMSSD) from Health Connect.
 * - iOS: steps, heart rate, sleep, resting heart rate and HRV (SDNN) from HealthKit, because the database holds no
 *   steps and only one heart rate row every 4 hours on iOS.
 * - Both: declared contexts from the `AIMI_CONTEXT:` notes in the database.
 * - Desktop JVM: nothing is available, every value is unknown.
 */
interface ReportBodySource {

    /** The body history of [date] in [zone]. Never throws: a part that cannot be read is unknown. */
    suspend fun day(date: LocalDate, zone: TimeZone): ReportBodyDay
}

/**
 * The body history of one local day.
 *
 * @property hours one entry per clock hour of the day, oldest first: 24 entries, or 23 or 25 on a day the clock
 *   changes. Always filled, also when nothing is known.
 * @property night the night that ended on the morning of [date], or null when unknown.
 * @property contexts the declared contexts that overlap the day, or null when they could not be read. An empty list
 *   means "read, and none declared".
 */
data class ReportBodyDay(
    val date: LocalDate,
    val hours: List<ReportBodyHour>,
    val night: ReportNight?,
    val vitals: ReportDailyVitals,
    val contexts: List<ReportContextInterval>?,
    /** True when at least one read failed (timeout, error), as opposed to "no data". The day is then read again later. */
    val readFailed: Boolean = false
) {

    companion object {

        /** A day where nothing is known. */
        fun unknown(date: LocalDate, zone: TimeZone): ReportBodyDay = ReportBodyDay(
            date = date,
            hours = ReportBodyMath.hourSlots(date, zone).map { ReportBodyHour(it.startMs, it.endMs, it.localHour, steps = null, meanHeartRate = null) },
            night = null,
            vitals = ReportDailyVitals.UNKNOWN,
            contexts = null
        )
    }
}

/**
 * One clock hour of the day.
 *
 * @property localHour the hour on the local clock at [startMs], 0 to 23. On the day the clock goes back, one value
 *   appears twice.
 * @property steps steps in the hour, or null when no step data covers it.
 * @property meanHeartRate mean heart rate in the hour (beats per minute), or null when there is no reading.
 */
data class ReportBodyHour(
    val startMs: Long,
    val endMs: Long,
    val localHour: Int,
    val steps: Int?,
    val meanHeartRate: Double?
) {

    /** True when neither steps nor heart rate are known for this hour. */
    val hasNoData: Boolean get() = steps == null && meanHeartRate == null
}

/**
 * The night that ended on the morning of a day.
 *
 * @property startMs first sleep of the night
 * @property endMs last sleep of the night
 * @property minutesAsleep time really asleep: the asleep parts added up, wakings between them not counted
 */
data class ReportNight(val startMs: Long, val endMs: Long, val minutesAsleep: Int)

/** Which HRV the platform gives: Health Connect has RMSSD, HealthKit has SDNN. The two cannot be converted. */
enum class ReportHrvMetric { RMSSD, SDNN }

/**
 * Resting heart rate and HRV of one day, each null when the platform has none.
 *
 * @property restingHeartRate mean of the resting heart rate values the health store holds for the day (beats per
 *   minute). It is the value a watch or ring wrote, not one worked out here.
 * @property hrvMs mean HRV of the day in milliseconds, of the kind [hrvMetric] names
 */
data class ReportDailyVitals(
    val restingHeartRate: Double?,
    val hrvMs: Double?,
    val hrvMetric: ReportHrvMetric?
) {

    companion object {

        val UNKNOWN = ReportDailyVitals(restingHeartRate = null, hrvMs = null, hrvMetric = null)
    }
}

/**
 * The contexts a person can declare, without the menstrual cycle: that one never leaves the phone for the report.
 * The free text of a custom context is not kept either.
 */
enum class ReportContextKind { ACTIVITY, STRESS, ILLNESS, ALCOHOL, TRAVEL, SLOW_CARB_MEAL, HYPO_RECOVERY, CUSTOM }

/** One declared context, with its real start and end (they can be outside the day it overlaps). */
data class ReportContextInterval(val kind: ReportContextKind, val startMs: Long, val endMs: Long)

/**
 * The reads of one day that failed, as opposed to reads that found no data. A missing permission or a platform without
 * a health store is not a failure: it does not change by reading again.
 */
class ReportBodyReadFailures {

    var count: Int = 0
        private set

    val any: Boolean get() = count > 0

    fun add() {
        count++
    }
}
