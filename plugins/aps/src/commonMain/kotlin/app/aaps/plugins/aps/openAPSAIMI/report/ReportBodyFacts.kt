package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.utils.glucosestats.GlucoseAccumulator
import app.aaps.core.utils.glucosestats.GlucoseBand
import kotlinx.datetime.LocalDate

/**
 * The "Lifestyle and body" facts of a period. Each fact holds its own coverage (how many days, nights, hypos or hours
 * it rests on) and is shown only when that coverage reaches [ReportBodyFacts.MIN_COUNT]; else the report says "not
 * enough data". These are things that happened at the same time, never a proof of a cause.
 *
 * @property days days of the period
 */
data class ReportBody(
    val days: Int,
    val steps: BodySteps,
    val hyposAfterSteps: BodyHyposAfterSteps,
    val sleep: BodySleep,
    val nextDay: BodyNextDay,
    val declaredStress: BodyDeclaredStress,
    val possibleStress: BodyPossibleStress
)

/**
 * Steps per day.
 *
 * @property daysKnown days of the period with step data
 * @property meanPerDay mean steps over those days, null when there is none
 * @property activeDays of those days, the ones with at least [ReportBodyFacts.ACTIVE_DAY_MIN_STEPS]
 */
data class BodySteps(val daysKnown: Int, val meanPerDay: Double?, val activeDays: Int) {

    val enough: Boolean get() = daysKnown >= ReportBodyFacts.MIN_COUNT
}

/**
 * Hypos after many steps.
 *
 * @property hypos hypos of the period
 * @property known hypos whose [ReportBodyFacts.HIGH_STEPS_WINDOW_MINUTES] before the start have known steps
 * @property afterHighSteps of those, the ones with at least [ReportBodyFacts.HIGH_STEPS_MIN] steps in that time
 */
data class BodyHyposAfterSteps(val hypos: Int, val known: Int, val afterHighSteps: Int) {

    val enough: Boolean get() = known >= ReportBodyFacts.MIN_COUNT
    val percent: Double get() = if (known > 0) afterHighSteps * 100.0 / known else 0.0
}

/**
 * Sleep of the nights before the days of the period.
 *
 * @property nightsKnown nights with sleep data
 * @property meanMinutesAsleep mean minutes asleep over those nights, null when there is none
 * @property shortNights nights with less than [ReportBodyFacts.SHORT_NIGHT_MAX_MINUTES] asleep
 */
data class BodySleep(val nightsKnown: Int, val meanMinutesAsleep: Double?, val shortNights: Int) {

    val enough: Boolean get() = nightsKnown >= ReportBodyFacts.MIN_COUNT
}

/**
 * The day after a short night against the day after a normal night. Only days with enough CGM data count.
 *
 * @property afterShort null when no such day
 * @property afterNormal null when no such day
 */
data class BodyNextDay(val shortNights: Int, val normalNights: Int, val afterShort: BodyDayResult?, val afterNormal: BodyDayResult?) {

    val enough: Boolean
        get() = shortNights >= ReportBodyFacts.MIN_COUNT && normalNights >= ReportBodyFacts.MIN_COUNT && afterShort != null && afterNormal != null
}

/** Time in range (per cent) and hypos per day over a group of days. */
data class BodyDayResult(val inRangePercent: Double, val hyposPerDay: Double)

/**
 * Hours above 180 mg/dL during a declared stress, against the other hours. Only hours with CGM data on days whose
 * contexts could be read count.
 *
 * @property stressHours hours covered by a declared stress (see [ReportBodyFacts.CONTEXT_HOUR_MIN_MINUTES])
 * @property stressHoursHigh of those, the hours above 180 mg/dL (see [ReportBodyFacts.isHighHour])
 * @property otherHours the other hours
 * @property otherHoursHigh of those, the hours above 180 mg/dL
 */
data class BodyDeclaredStress(val stressHours: Int, val stressHoursHigh: Int, val otherHours: Int, val otherHoursHigh: Int) {

    val enough: Boolean get() = stressHours >= ReportBodyFacts.MIN_COUNT && otherHours > 0
    val stressPercent: Double get() = if (stressHours > 0) stressHoursHigh * 100.0 / stressHours else 0.0
    val otherPercent: Double get() = if (otherHours > 0) otherHoursHigh * 100.0 / otherHours else 0.0
}

/**
 * "Possible stress": hours above 180 mg/dL with a high heart rate and few steps. Only a possible sign: the heart rate
 * also rises with a fever, coffee or a hot day.
 *
 * @property highHours hours above 180 mg/dL on days with body data
 * @property checked of those, the hours with heart rate, resting heart rate and steps known
 * @property possible of those, the hours that match the rule of [ReportBodyFacts]
 */
data class BodyPossibleStress(val highHours: Int, val checked: Int, val possible: Int) {

    val enough: Boolean get() = checked >= ReportBodyFacts.MIN_COUNT
    val percent: Double get() = if (checked > 0) possible * 100.0 / checked else 0.0
}

/** Builds [ReportBody] from stored days. Pure: no database, no clock. */
object ReportBodyFacts {

    /** A fact is shown only when it rests on at least this many days, nights, hypos or hours. */
    const val MIN_COUNT = 5

    /** At least this many steps in the [HIGH_STEPS_WINDOW_MINUTES] before a hypo are "high steps". */
    const val HIGH_STEPS_MIN = 1000

    /** The time before the start of a hypo where the steps are added up. */
    const val HIGH_STEPS_WINDOW_MINUTES = 120

    /** A day with at least this many steps is an active day. */
    const val ACTIVE_DAY_MIN_STEPS = 7500

    /** A night with less than this many minutes asleep is a short night (6 hours). */
    const val SHORT_NIGHT_MAX_MINUTES = 360

    /** An hour needs at least this many minutes of CGM data to be read as high or not. */
    const val HOUR_MIN_CGM_MINUTES = 30.0

    /** An hour is high when at least this share of its CGM time is above 180 mg/dL. */
    const val HIGH_HOUR_MIN_SHARE = 0.5

    /** A declared context counts for an hour when it covers at least this many minutes of it. */
    const val CONTEXT_HOUR_MIN_MINUTES = 30

    /** "Possible stress": mean heart rate of the hour at least this much over the resting heart rate of the day... */
    const val POSSIBLE_STRESS_HR_ABOVE_RESTING_BPM = 15

    /** ... and fewer steps than this in the hour. */
    const val POSSIBLE_STRESS_MAX_STEPS = 100

    /** Days below this CGM coverage do not count for the day after a night, as in the rest of the report. */
    private const val NEXT_DAY_MIN_CGM = ReportEngine.VALID_DAY_MIN_CGM

    private const val MINUTE_MS = 60_000L

    /** True when [hour] has enough CGM data and at least [HIGH_HOUR_MIN_SHARE] of it above 180 mg/dL. */
    fun isHighHour(hour: DayBodyHour): Boolean =
        hour.glucoseMinutes >= HOUR_MIN_CGM_MINUTES && hour.highMinutes >= hour.glucoseMinutes * HIGH_HOUR_MIN_SHARE

    /**
     * The facts of a period.
     *
     * @param dates the days of the period
     * @param days the stored days of the period
     * @param before stored days before the period, to see the steps before a hypo just after midnight of the first day
     * @return null when no day of the period has a body block
     */
    fun of(dates: List<LocalDate>, days: List<DayAggregate>, before: List<DayAggregate> = emptyList()): ReportBody? {
        val inPeriod = days.filter { it.date in dates }
        val bodyDays = inPeriod.filter { it.body != null }
        if (bodyDays.isEmpty()) return null
        return ReportBody(
            days = dates.size,
            steps = steps(bodyDays),
            hyposAfterSteps = hyposAfterSteps(inPeriod, (before + inPeriod).filter { it.body != null }),
            sleep = sleep(bodyDays),
            nextDay = nextDay(bodyDays),
            declaredStress = declaredStress(bodyDays),
            possibleStress = possibleStress(bodyDays)
        )
    }

    private fun steps(days: List<DayAggregate>): BodySteps {
        val totals = days.mapNotNull { it.body?.stepsTotal }
        return BodySteps(
            daysKnown = totals.size,
            meanPerDay = if (totals.isEmpty()) null else totals.average(),
            activeDays = totals.count { it >= ACTIVE_DAY_MIN_STEPS }
        )
    }

    private fun hyposAfterSteps(inPeriod: List<DayAggregate>, bodyDays: List<DayAggregate>): BodyHyposAfterSteps {
        val hypos = inPeriod.flatMap { it.episodes.hypos }
        val hours = bodyDays.mapNotNull { it.body }.flatMap { body -> body.hours.map { it to body } }.sortedBy { it.first.startMs }
        val steps = hypos.mapNotNull { stepsBefore(it.startMs, hours) }
        return BodyHyposAfterSteps(hypos = hypos.size, known = steps.size, afterHighSteps = steps.count { it >= HIGH_STEPS_MIN })
    }

    /**
     * Steps in the [HIGH_STEPS_WINDOW_MINUTES] before [startMs]. An hour only partly in that time counts for its part.
     * Null when any part of that time has no known steps.
     */
    internal fun stepsBefore(startMs: Long, hours: List<Pair<DayBodyHour, DayBody>>): Double? {
        val from = startMs - HIGH_STEPS_WINDOW_MINUTES * MINUTE_MS
        var covered = 0L
        var steps = 0.0
        hours.forEach { (hour, day) ->
            val overlap = minOf(hour.endMs, startMs) - maxOf(hour.startMs, from)
            if (overlap <= 0L) return@forEach
            val known = day.stepsOf(hour) ?: return null
            covered += overlap
            steps += known * overlap.toDouble() / (hour.endMs - hour.startMs)
        }
        return if (covered >= startMs - from) steps else null
    }

    private fun sleep(days: List<DayAggregate>): BodySleep {
        val nights = days.mapNotNull { it.body?.night }
        return BodySleep(
            nightsKnown = nights.size,
            meanMinutesAsleep = if (nights.isEmpty()) null else nights.map { it.minutesAsleep }.average(),
            shortNights = nights.count { it.minutesAsleep < SHORT_NIGHT_MAX_MINUTES }
        )
    }

    private fun nextDay(days: List<DayAggregate>): BodyNextDay {
        val counted = days.filter { it.cgmCoverage >= NEXT_DAY_MIN_CGM }.mapNotNull { day -> day.body?.night?.let { day to it } }
        val (short, normal) = counted.partition { (_, night) -> night.minutesAsleep < SHORT_NIGHT_MAX_MINUTES }.let { (s, n) -> s.map { it.first } to n.map { it.first } }
        return BodyNextDay(short.size, normal.size, resultOf(short), resultOf(normal))
    }

    private fun resultOf(days: List<DayAggregate>): BodyDayResult? {
        if (days.isEmpty()) return null
        val summary = GlucoseAccumulator().also { acc -> days.forEach { acc.merge(GlucoseAccumulator.restore(it.glucose)) } }.summary() ?: return null
        return BodyDayResult(
            inRangePercent = summary.bandPercent[GlucoseBand.IN_RANGE] ?: 0.0,
            hyposPerDay = days.sumOf { it.episodes.hypos.size }.toDouble() / days.size
        )
    }

    private fun declaredStress(days: List<DayAggregate>): BodyDeclaredStress {
        var stress = 0
        var stressHigh = 0
        var other = 0
        var otherHigh = 0
        days.mapNotNull { it.body }.filter { it.contextMinutes != null }.forEach { body ->
            body.hours.filter { it.glucoseMinutes >= HOUR_MIN_CGM_MINUTES }.forEach { hour ->
                val high = isHighHour(hour)
                if ((hour.contextMinutes[ReportContextKind.STRESS] ?: 0) >= CONTEXT_HOUR_MIN_MINUTES) {
                    stress++
                    if (high) stressHigh++
                } else {
                    other++
                    if (high) otherHigh++
                }
            }
        }
        return BodyDeclaredStress(stress, stressHigh, other, otherHigh)
    }

    private fun possibleStress(days: List<DayAggregate>): BodyPossibleStress {
        var high = 0
        var checked = 0
        var possible = 0
        days.mapNotNull { it.body }.forEach { body ->
            body.hours.filter { isHighHour(it) }.forEach { hour ->
                high++
                val resting = body.restingHeartRate
                val heartRate = hour.meanHeartRate
                val steps = body.stepsOf(hour)
                if (resting != null && heartRate != null && steps != null) {
                    checked++
                    if (heartRate >= resting + POSSIBLE_STRESS_HR_ABOVE_RESTING_BPM && steps < POSSIBLE_STRESS_MAX_STEPS) possible++
                }
            }
        }
        return BodyPossibleStress(high, checked, possible)
    }

    // ═══════════════════════════════════════════════════════════════════════
    // READING AIDS
    // ═══════════════════════════════════════════════════════════════════════

    /** A body reading aid needs at least this many cases, like the other reading aids. */
    const val AID_MIN_COUNT = 2

    /** The hypos after high steps are worth a line when at least this share of the known hypos came after them. */
    const val AID_STEPS_MIN_SHARE = 0.5

    /** A short night is worth a line when the next day has this many points less in range... */
    const val AID_NIGHT_IN_RANGE_POINTS = 5.0

    /** ... or this many times the hypos per day, and at least [AID_NIGHT_MIN_HYPO_GAP] more. */
    const val AID_NIGHT_HYPO_FACTOR = 1.5
    const val AID_NIGHT_MIN_HYPO_GAP = 0.2

    /** Declared stress is worth a line when its hours are high this many points more often than the others. */
    const val AID_STRESS_POINTS = 15.0

    /** Possible stress is worth a line from this share of the checked hours on. */
    const val AID_POSSIBLE_STRESS_MIN_SHARE = 0.25

    /** The reading aids of [body]: only the clearest facts, and only those with enough data. */
    fun highlights(body: ReportBody?): List<Highlight> = buildList {
        if (body == null) return@buildList
        body.hyposAfterSteps.takeIf { it.enough && it.afterHighSteps >= AID_MIN_COUNT && it.afterHighSteps >= it.known * AID_STEPS_MIN_SHARE }
            ?.let { add(Highlight.HyposAfterHighSteps(it.afterHighSteps, it.known)) }
        val next = body.nextDay
        val short = next.afterShort
        val normal = next.afterNormal
        if (next.enough && short != null && normal != null) {
            val lessInRange = normal.inRangePercent - short.inRangePercent >= AID_NIGHT_IN_RANGE_POINTS
            val moreHypos = short.hyposPerDay >= normal.hyposPerDay * AID_NIGHT_HYPO_FACTOR && short.hyposPerDay - normal.hyposPerDay >= AID_NIGHT_MIN_HYPO_GAP
            if (lessInRange || moreHypos) add(Highlight.AfterShortNights(short.inRangePercent, short.hyposPerDay, normal.inRangePercent, normal.hyposPerDay))
        }
        body.declaredStress.takeIf { it.enough && it.stressHoursHigh >= AID_MIN_COUNT && it.stressPercent - it.otherPercent >= AID_STRESS_POINTS }
            ?.let { add(Highlight.HighDuringDeclaredStress(it.stressHoursHigh, it.stressHours, it.stressPercent, it.otherPercent)) }
        body.possibleStress.takeIf { it.enough && it.possible >= AID_MIN_COUNT && it.possible >= it.checked * AID_POSSIBLE_STRESS_MIN_SHARE }
            ?.let { add(Highlight.PossibleStress(it.possible, it.checked)) }
    }
}
