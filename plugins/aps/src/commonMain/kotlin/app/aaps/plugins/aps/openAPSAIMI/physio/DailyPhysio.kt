package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.core.interfaces.sync.DailyPhysioSummary
import app.aaps.plugins.aps.openAPSAIMI.report.ReportBodyDay
import app.aaps.plugins.aps.openAPSAIMI.report.ReportContextInterval
import kotlin.math.roundToInt
import kotlin.time.Instant
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.offsetAt
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant

/**
 * Builds the physiology summary of one local day for Nightscout ([DailyPhysioSummary]). Pure: no
 * clock, no I/O.
 *
 * The night is the one that ended on the morning of the day: the sleep the health store recorded
 * when there is one ([ReportBodyDay.night]), else the fixed window 23:00 - 07:00.
 *
 * The night heart rate comes from the heart rate table of the loop, cut in 10-minute slots: each
 * slot gives the median of its readings, so one wrong reading cannot set the minimum or the maximum.
 * The mean, the minimum and the maximum are those of the slot medians. With fewer than
 * [MIN_HEART_RATE_SLOTS] slots (one hour) the night heart rate is unknown.
 */
object DailyPhysio {

    /** One heart rate reading: [timestampMs] is the end of the reading. */
    data class HeartRateSample(val timestampMs: Long, val bpm: Double)

    const val NIGHT_START_HOUR: Int = 23
    const val NIGHT_END_HOUR: Int = 7
    const val SLOT_MS: Long = 10L * 60L * 1000L
    const val MIN_HEART_RATE_SLOTS: Int = 6
    const val MIN_PLAUSIBLE_BPM: Double = 25.0
    const val MAX_PLAUSIBLE_BPM: Double = 220.0

    /** Noon local time of [date]: the time of the Nightscout document of that day. */
    fun documentTimeMs(date: LocalDate, zone: TimeZone): Long = date.atTime(LocalTime(12, 0)).toInstant(zone).toEpochMilliseconds()

    /** The fixed night that ends on the morning of [date]: 23:00 the day before to 07:00. */
    fun fixedNight(date: LocalDate, zone: TimeZone): Pair<Long, Long> {
        val start = date.minus(DatePeriod(days = 1)).atTime(LocalTime(NIGHT_START_HOUR, 0)).toInstant(zone).toEpochMilliseconds()
        val end = date.atTime(LocalTime(NIGHT_END_HOUR, 0)).toInstant(zone).toEpochMilliseconds()
        return start to end
    }

    /**
     * The summary of [date]. [body] is the health store view of that day; [heartRates] the readings
     * of the heart rate table around the night (any order, readings outside the night are ignored).
     */
    fun summary(date: LocalDate, zone: TimeZone, body: ReportBodyDay, heartRates: List<HeartRateSample>): DailyPhysioSummary {
        val sleep = body.night?.takeIf { it.endMs > it.startMs }
        val (nightStart, nightEnd) = if (sleep != null) sleep.startMs to sleep.endMs else fixedNight(date, zone)
        val night = nightHeartRate(heartRates, nightStart, nightEnd)
        val documentMs = documentTimeMs(date, zone)
        val steps = body.hours.mapNotNull { it.steps }.takeIf { it.isNotEmpty() }?.sumOf { it.toLong() }
        val dayStart = body.hours.firstOrNull()?.startMs ?: documentMs
        val dayEnd = body.hours.lastOrNull()?.endMs ?: documentMs
        val hrv = body.vitals.hrvMs?.takeIf { it.isFinite() && it > 0.0 }
        return DailyPhysioSummary(
            localDate = date.toString(),
            timestampMs = documentMs,
            utcOffsetMs = zone.offsetAt(Instant.fromEpochMilliseconds(documentMs)).totalSeconds * 1000L,
            nightStartMs = nightStart,
            nightEndMs = nightEnd,
            nightFromSleep = sleep != null,
            nightHeartRateMean = night?.mean,
            nightHeartRateMin = night?.min,
            nightHeartRateMax = night?.max,
            nightHeartRateMinutes = night?.minutes ?: 0,
            steps = steps,
            sleepMinutes = sleep?.minutesAsleep,
            hrvMs = hrv?.let { round1(it) },
            hrvMetric = if (hrv != null) body.vitals.hrvMetric?.name else null,
            restingHeartRate = body.vitals.restingHeartRate?.takeIf { it.isFinite() && it > 0.0 }?.let { round1(it) },
            dayHeartRateMean = body.hours.mapNotNull { it.meanHeartRate }.takeIf { it.isNotEmpty() }?.let { round1(it.average()) },
            contextMinutes = contextMinutes(body.contexts, dayStart, dayEnd),
        )
    }

    /**
     * What the person declared on the day, as `KIND=minutes` pairs ordered by kind.
     *
     * Only the minutes inside [dayStartMs]..[dayEndMs] are counted: a context that runs over midnight belongs to
     * both days, for the part that falls in each. Two contexts of one kind are added together, so a reader sees how
     * long the day was spent that way, not how many times it was entered.
     *
     * @return null when the contexts could not be read, an empty string when none were declared.
     */
    fun contextMinutes(contexts: List<ReportContextInterval>?, dayStartMs: Long, dayEndMs: Long): String? {
        if (contexts == null) return null
        return contexts
            .mapNotNull { context ->
                val from = maxOf(context.startMs, dayStartMs)
                val to = minOf(context.endMs, dayEndMs)
                if (to <= from) null else context.kind.name to ((to - from) / 60_000L).toInt()
            }
            .filter { it.second > 0 }
            .groupBy({ it.first }, { it.second })
            // sortedBy on the entries, not toSortedMap: that one is on the JVM only and does not compile for iOS.
            .entries
            .sortedBy { it.key }
            .joinToString(",") { "${it.key}=${it.value.sum()}" }
    }

    /** Mean, minimum and maximum of the 10-minute medians, and the minutes with a reading. */
    data class NightHeartRate(val mean: Double, val min: Double, val max: Double, val minutes: Int)

    /** The night heart rate in [startMs]..[endMs], or null with fewer than [MIN_HEART_RATE_SLOTS] slots. */
    fun nightHeartRate(samples: List<HeartRateSample>, startMs: Long, endMs: Long): NightHeartRate? {
        val inNight = samples.filter {
            it.timestampMs in startMs until endMs && it.bpm.isFinite() && it.bpm in MIN_PLAUSIBLE_BPM..MAX_PLAUSIBLE_BPM
        }
        val slots = inNight.groupBy { (it.timestampMs - startMs) / SLOT_MS }.values.map { slot -> median(slot.map { it.bpm }) }
        if (slots.size < MIN_HEART_RATE_SLOTS) return null
        val minutes = inNight.map { it.timestampMs / 60_000L }.distinct().size
        return NightHeartRate(
            mean = round1(slots.average()),
            min = round1(slots.min()),
            max = round1(slots.max()),
            minutes = minutes,
        )
    }

    /** The days to look at on [today]: the last [days] days before it, oldest first. */
    fun previousDays(today: LocalDate, days: Int): List<LocalDate> = (days downTo 1).map { today.minus(DatePeriod(days = it)) }

    /** True when the summary of [date] may be sent at [nowMs]: from 10:00 local on the day after. */
    fun isReady(date: LocalDate, zone: TimeZone, nowMs: Long): Boolean =
        nowMs >= date.plus(DatePeriod(days = 1)).atTime(LocalTime(SEND_FROM_HOUR, 0)).toInstant(zone).toEpochMilliseconds()

    const val SEND_FROM_HOUR: Int = 10

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2.0
    }

    private fun round1(value: Double): Double = (value * 10.0).roundToInt() / 10.0
}
