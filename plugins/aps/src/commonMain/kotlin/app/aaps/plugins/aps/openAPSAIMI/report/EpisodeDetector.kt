package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.utils.glucosestats.GlucoseAccumulator
import kotlin.math.abs
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** Something that tells the loop a meal is coming: a carb entry, a user bolus or a meal mode. */
data class ReportAnnouncement(val timeMs: Long)

/** An event of the glucose curve that the report counts. Times in ms; [startHour] is the local hour of the start. */
sealed interface Episode {

    val startMs: Long
    val endMs: Long
    val startHour: Int
}

/**
 * Glucose below 70 mg/dL for at least [EpisodeDetector.EVENT_MIN_MINUTES] in a row.
 *
 * @param severe at least [EpisodeDetector.EVENT_MIN_MINUTES] in a row below 54 mg/dL inside the episode
 * @param reboundPeakMgdl highest glucose in the [EpisodeDetector.AFTER_HYPO_WINDOW_MS] after the end, null when no data
 * @param recoveryMinutes minutes from the end until glucose reached [EpisodeDetector.RECOVERED_MGDL], null when it did
 * not in the window or there was no data
 * @param afterDataMinutes minutes from the end that the CGM covers without a gap: how far we can see
 */
data class HypoEpisode(
    override val startMs: Long,
    override val endMs: Long,
    override val startHour: Int,
    val minMgdl: Double,
    val severe: Boolean,
    val reboundPeakMgdl: Double?,
    val recoveryMinutes: Double?,
    val afterDataMinutes: Double
) : Episode {

    /** Glucose went above [EpisodeDetector.REBOUND_MGDL] after the hypo. */
    val rebound: Boolean get() = (reboundPeakMgdl ?: 0.0) > EpisodeDetector.REBOUND_MGDL

    /**
     * Glucose stayed under [EpisodeDetector.RECOVERED_MGDL] longer than [EpisodeDetector.SLOW_RECOVERY_MINUTES]. When it
     * never reached that level, this is true only if the CGM saw far enough after the hypo: missing data is not a slow
     * recovery.
     */
    val slowRecovery: Boolean
        get() = recoveryMinutes?.let { it > EpisodeDetector.SLOW_RECOVERY_MINUTES }
            ?: (afterDataMinutes > EpisodeDetector.SLOW_RECOVERY_MINUTES)
}

/** Glucose above 250 mg/dL for at least [EpisodeDetector.EVENT_MIN_MINUTES] in a row (consensus level 2). */
data class HyperEpisode(
    override val startMs: Long,
    override val endMs: Long,
    override val startHour: Int,
    val maxMgdl: Double
) : Episode

/**
 * Glucose rose at least [EpisodeDetector.RISE_MIN_MGDL] within [EpisodeDetector.RISE_WINDOW_MS]. [endMs] is the peak.
 * A rise is not always a meal: stress, a failed site or the end of a hypo also make one.
 *
 * @param afterHypo the rise starts inside a hypo or within [EpisodeDetector.AFTER_HYPO_RISE_MS] of its end. Rescue
 * carbs are rarely logged, so such a rise says nothing about meal announcements.
 * @param delayMinutes minutes from the start of the rise to the nearest announcement, negative when it came before.
 * Null when there was none.
 */
data class RiseEpisode(
    override val startMs: Long,
    override val endMs: Long,
    override val startHour: Int,
    val startMgdl: Double,
    val peakMgdl: Double,
    val afterHypo: Boolean,
    val announcement: Announcement,
    val delayMinutes: Double?
) : Episode {

    enum class Announcement {

        /** Announced before or at most [EpisodeDetector.LATE_AFTER_MINUTES] after the rise started. */
        ON_TIME,

        /** Announced, but later than [EpisodeDetector.LATE_AFTER_MINUTES] after the rise started. */
        LATE,

        /** No carbs, user bolus or meal mode around the rise. */
        NONE
    }
}

/** The episodes that start in one local day. */
data class DayEpisodes(
    val hypos: List<HypoEpisode> = emptyList(),
    val hypers: List<HyperEpisode> = emptyList(),
    val rises: List<RiseEpisode> = emptyList()
)

/**
 * Finds the episodes of one local day in the glucose curve. Pure: no database, no clock.
 *
 * Hypos and hypers follow the international consensus on CGM events (Battelino 2023): an event needs
 * [EVENT_MIN_MINUTES] in a row beyond the limit, and two events closer than [EVENT_MIN_MINUTES] are one. Two short
 * dips never add up to an event. The limits are fixed and named here so the report can print them in its legend.
 * They are not settings: the report must count the same way for every user.
 *
 * Known limit: a compression low (lying on the sensor at night) looks like a real hypo here.
 */
object EpisodeDetector {

    const val HYPO_MGDL = 70.0
    const val SEVERE_HYPO_MGDL = 54.0
    const val HYPER_MGDL = 250.0

    /** Minutes in a row beyond a limit to make an event, and the shortest pause that separates two events. */
    const val EVENT_MIN_MINUTES = 15.0

    /** A gap in the CGM longer than this cuts a run: no event is stretched or merged over missing data. */
    const val MAX_READING_GAP_MS = 15L * MINUTE_MS

    const val RISE_MIN_MGDL = 50.0
    const val RISE_WINDOW_MS = 60L * MINUTE_MS

    /** The rise ends when glucose falls this much below its highest value, or after [RISE_MAX_MS]. */
    const val RISE_END_DROP_MGDL = 20.0
    const val RISE_MAX_MS = 3L * 60L * MINUTE_MS

    /** An announcement counts for a rise from this long before its start ... */
    const val ANNOUNCE_BEFORE_MS = 30L * MINUTE_MS

    /** ... to this long after its start. */
    const val ANNOUNCE_AFTER_MS = 60L * MINUTE_MS
    const val LATE_AFTER_MINUTES = 10.0

    /** A rise that starts this soon after a hypo is the way out of the hypo, not a meal. */
    const val AFTER_HYPO_RISE_MS = 30L * MINUTE_MS

    const val AFTER_HYPO_WINDOW_MS = 3L * 60L * MINUTE_MS
    const val REBOUND_MGDL = 250.0
    const val RECOVERED_MGDL = 100.0
    const val SLOW_RECOVERY_MINUTES = 45.0

    /** How much data before the day the caller should pass, so an episode that starts just before midnight is seen. */
    const val LOOKBACK_MS = 6L * 60L * MINUTE_MS

    /**
     * How much data after the day the caller should pass: a hypo that starts just before midnight, plus its
     * [AFTER_HYPO_WINDOW_MS], plus a long hypo or hyper.
     */
    const val LOOKAHEAD_MS = 8L * 60L * MINUTE_MS

    /**
     * @param glucose readings from [LOOKBACK_MS] before the day to [LOOKAHEAD_MS] after it, any order, one source.
     * Readings with the same time are kept once.
     * @param announcements carbs, user boluses and meal modes over the same span
     * @return episodes whose start is inside the day. An episode that starts before midnight belongs to the day
     * before, so a 90-day report counts it once.
     */
    fun detect(
        startMs: Long,
        endMs: Long,
        zone: TimeZone,
        glucose: List<ReportGlucose>,
        announcements: List<ReportAnnouncement>
    ): DayEpisodes {
        // A sensor LOW is the deepest hypo, not missing data: keep it at the lowest valid value.
        val curve = glucose
            .filter { it.valueMgdl.isFinite() && it.valueMgdl > 0.0 }
            .map { if (it.valueMgdl < GlucoseAccumulator.MIN_VALID_MGDL) it.copy(valueMgdl = GlucoseAccumulator.MIN_VALID_MGDL) else it }
            .sortedBy { it.timeMs }
            .distinctBy { it.timeMs }
        val cadenceMs = cadenceOf(curve)
        val inDay: (Episode) -> Boolean = { it.startMs in startMs until endMs }
        val allHypos = hyposOf(curve, cadenceMs, zone)
        return DayEpisodes(
            hypos = allHypos.filter(inDay),
            hypers = events(curve, cadenceMs) { it > HYPER_MGDL }
                .map { span -> HyperEpisode(span.startMs, span.endMs, hourOf(span.startMs, zone), span.readings.maxOf { it.valueMgdl }) }
                .filter(inDay),
            rises = risesOf(curve, announcements.map { it.timeMs }.sorted(), allHypos, zone).filter(inDay)
        )
    }

    private fun hyposOf(curve: List<ReportGlucose>, cadenceMs: Long, zone: TimeZone): List<HypoEpisode> {
        val severeCores = cores(curve, cadenceMs) { it < SEVERE_HYPO_MGDL }
        return events(curve, cadenceMs) { it < HYPO_MGDL }.map { span ->
            val end = span.endMs
            val after = curve.filter { it.timeMs > end && it.timeMs <= end + AFTER_HYPO_WINDOW_MS }
            HypoEpisode(
                startMs = span.startMs,
                endMs = end,
                startHour = hourOf(span.startMs, zone),
                minMgdl = span.readings.minOf { it.valueMgdl },
                severe = severeCores.any { it.startMs >= span.startMs && it.startMs < end },
                reboundPeakMgdl = after.maxOfOrNull { it.valueMgdl },
                recoveryMinutes = after.firstOrNull { it.valueMgdl >= RECOVERED_MGDL }?.let { (it.timeMs - end) / MINUTE_MS.toDouble() },
                afterDataMinutes = (seenUntil(after, end) - end) / MINUTE_MS.toDouble()
            )
        }
    }

    /** The time of the last reading after [fromMs] reached without a CGM gap. [fromMs] when there is none. */
    private fun seenUntil(after: List<ReportGlucose>, fromMs: Long): Long {
        var seen = fromMs
        for (reading in after) {
            if (reading.timeMs - seen > MAX_READING_GAP_MS) break
            seen = reading.timeMs
        }
        return seen
    }

    /** A stretch of the curve, with the time it ends. */
    private class Span(val readings: List<ReportGlucose>, val endMs: Long) {

        val startMs: Long get() = readings.first().timeMs
    }

    /**
     * Events: the cores (see [cores]) of `inside`, then cores closer than [EVENT_MIN_MINUTES] joined into one, never
     * across a CGM gap. A joined event holds every reading between its first and its last core, so its min and max
     * cover the whole event.
     */
    private fun events(curve: List<ReportGlucose>, cadenceMs: Long, inside: (Double) -> Boolean): List<Span> {
        val joined = mutableListOf<IntRange>()
        for (core in coreRanges(curve, cadenceMs, inside)) {
            val last = joined.lastOrNull()
            val close = last != null && curve[core.first].timeMs - endOf(curve, last, cadenceMs) < EVENT_MIN_MINUTES * MINUTE_MS
            if (last != null && close && !hasGap(curve, last.last, core.first)) joined[joined.lastIndex] = last.first..core.last
            else joined += core
        }
        return joined.map { Span(curve.subList(it.first, it.last + 1), endOf(curve, it, cadenceMs)) }
    }

    private fun cores(curve: List<ReportGlucose>, cadenceMs: Long, inside: (Double) -> Boolean): List<Span> =
        coreRanges(curve, cadenceMs, inside).map { Span(curve.subList(it.first, it.last + 1), endOf(curve, it, cadenceMs)) }

    /** Runs of readings where `inside` is true, cut at CGM gaps, that last at least [EVENT_MIN_MINUTES] on their own. */
    private fun coreRanges(curve: List<ReportGlucose>, cadenceMs: Long, inside: (Double) -> Boolean): List<IntRange> {
        val runs = mutableListOf<IntRange>()
        var first = -1
        for (i in curve.indices) {
            val gapBefore = i > 0 && curve[i].timeMs - curve[i - 1].timeMs > MAX_READING_GAP_MS
            if (first >= 0 && (gapBefore || !inside(curve[i].valueMgdl))) {
                runs += first until i
                first = -1
            }
            if (first < 0 && inside(curve[i].valueMgdl)) first = i
        }
        if (first >= 0) runs += first until curve.size
        return runs.filter { (endOf(curve, it, cadenceMs) - curve[it.first].timeMs) >= EVENT_MIN_MINUTES * MINUTE_MS }
    }

    /**
     * The end of a run: the first reading after it when that reading follows without a gap. Else, at a gap or at the
     * end of the data, the last reading plus one usual reading interval of this sensor.
     */
    private fun endOf(curve: List<ReportGlucose>, range: IntRange, cadenceMs: Long): Long {
        val lastTime = curve[range.last].timeMs
        val next = curve.getOrNull(range.last + 1)
        return if (next != null && next.timeMs - lastTime <= MAX_READING_GAP_MS) next.timeMs else lastTime + cadenceMs
    }

    private fun hasGap(curve: List<ReportGlucose>, from: Int, to: Int): Boolean =
        (from + 1..to).any { curve[it].timeMs - curve[it - 1].timeMs > MAX_READING_GAP_MS }

    /** The usual time between two readings of this sensor: the median gap, 5 minutes when it cannot be told. */
    private fun cadenceOf(curve: List<ReportGlucose>): Long {
        val gaps = curve.zipWithNext { a, b -> b.timeMs - a.timeMs }.filter { it in MINUTE_MS..MAX_READING_GAP_MS }.sorted()
        return gaps.getOrNull(gaps.size / 2) ?: (5 * MINUTE_MS)
    }

    private fun risesOf(curve: List<ReportGlucose>, announceTimes: List<Long>, hypos: List<HypoEpisode>, zone: TimeZone): List<RiseEpisode> {
        val rises = mutableListOf<RiseEpisode>()
        var i = 0
        while (i < curve.size) {
            val top = topWithin(curve, i)
            if (top == null || curve[top].valueMgdl - curve[i].valueMgdl < RISE_MIN_MGDL) {
                i++
                continue
            }
            // The start is the lowest point between here and the top: the curve may still fall a little first. On a
            // flat bottom it is the last of the lowest points, where the climb begins.
            val start = (i..top).reversed().minBy { curve[it].valueMgdl }
            val peak = peakAfter(curve, start)
            val startMs = curve[start].timeMs
            // The announcement nearest to the start of the rise.
            val nearest = announceTimes
                .filter { it >= startMs - ANNOUNCE_BEFORE_MS && it <= startMs + ANNOUNCE_AFTER_MS }
                .minByOrNull { abs(it - startMs) }
            val delay = nearest?.let { (it - startMs) / MINUTE_MS.toDouble() }
            rises += RiseEpisode(
                startMs = startMs,
                endMs = curve[peak].timeMs,
                startHour = hourOf(startMs, zone),
                startMgdl = curve[start].valueMgdl,
                peakMgdl = curve[peak].valueMgdl,
                afterHypo = curve[start].valueMgdl < HYPO_MGDL || hypos.any { startMs >= it.startMs && startMs <= it.endMs + AFTER_HYPO_RISE_MS },
                announcement = when {
                    delay == null              -> RiseEpisode.Announcement.NONE
                    delay > LATE_AFTER_MINUTES -> RiseEpisode.Announcement.LATE
                    else                       -> RiseEpisode.Announcement.ON_TIME
                },
                delayMinutes = delay
            )
            i = peak + 1
        }
        return rises
    }

    /** Index of the highest reading in the [RISE_WINDOW_MS] after [from], without crossing a CGM gap. */
    private fun topWithin(curve: List<ReportGlucose>, from: Int): Int? {
        var top: Int? = null
        var j = from + 1
        while (j < curve.size && curve[j].timeMs - curve[from].timeMs <= RISE_WINDOW_MS && curve[j].timeMs - curve[j - 1].timeMs <= MAX_READING_GAP_MS) {
            if (top == null || curve[j].valueMgdl > curve[top].valueMgdl) top = j
            j++
        }
        return top
    }

    /** Follows the rise from [start] to its highest point: it ends on a drop of [RISE_END_DROP_MGDL], a CGM gap or after [RISE_MAX_MS]. */
    private fun peakAfter(curve: List<ReportGlucose>, start: Int): Int {
        var peak = start
        var j = start + 1
        while (j < curve.size && curve[j].timeMs - curve[start].timeMs <= RISE_MAX_MS && curve[j].timeMs - curve[j - 1].timeMs <= MAX_READING_GAP_MS) {
            if (curve[j].valueMgdl > curve[peak].valueMgdl) peak = j
            else if (curve[peak].valueMgdl - curve[j].valueMgdl >= RISE_END_DROP_MGDL) break
            j++
        }
        return peak
    }

    private fun hourOf(timeMs: Long, zone: TimeZone): Int = Instant.fromEpochMilliseconds(timeMs).toLocalDateTime(zone).hour
}

private const val MINUTE_MS = 60_000L
