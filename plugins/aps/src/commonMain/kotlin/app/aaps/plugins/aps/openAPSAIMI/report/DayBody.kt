package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.utils.glucosestats.GlucoseAccumulator
import app.aaps.core.utils.glucosestats.readingMinutes

/**
 * The body part of one stored day: steps, heart rate, sleep, resting heart rate, HRV and declared contexts, from
 * [ReportBodySource]. Read only, for the report only.
 *
 * A value that is not known is null, never 0. On Android an hour with no step row is unknown, because the writers
 * write a row only when there were steps; see [hasStepData] for how the report reads such an hour.
 *
 * @property hours one entry per clock hour of the day (23, 24 or 25), oldest first
 * @property restingHeartRate resting heart rate of the day from the health store, in beats per minute
 * @property hrvMs mean HRV of the day in ms, of the kind [hrvMetric] names
 * @property night the night that ended on the morning of the day
 * @property contextMinutes declared minutes of each kind over the day. Null when the contexts could not be read; an
 *   empty map when they were read and nothing was declared.
 */
data class DayBody(
    val hours: List<DayBodyHour>,
    val restingHeartRate: Double?,
    val hrvMs: Double?,
    val hrvMetric: ReportHrvMetric?,
    val night: ReportNight?,
    val contextMinutes: Map<ReportContextKind, Int>?
) {

    /** Hours with a step value. */
    val hoursWithSteps: Int get() = hours.count { it.steps != null }

    /** Steps of the day: the known hours added up. Null when no hour has step data. */
    val stepsTotal: Int? get() = hours.mapNotNull { it.steps }.takeIf { it.isNotEmpty() }?.sum()

    /**
     * True when the day has step data at all. On such a day an hour with no value had no steps (the writers skip empty
     * slots), so the report reads it as 0. On a day with no step data at all, every hour stays unknown.
     */
    val hasStepData: Boolean get() = hoursWithSteps > 0

    /** Steps of [hour] as the report reads them: 0 for an empty hour of a day with step data, null on a day without. */
    fun stepsOf(hour: DayBodyHour): Int? = if (hasStepData) hour.steps ?: 0 else null
}

/**
 * One clock hour of a [DayBody].
 *
 * @property steps steps in the hour, or null when unknown
 * @property meanHeartRate mean heart rate in the hour, or null when unknown
 * @property glucoseMinutes minutes of the hour covered by CGM readings
 * @property highMinutes of those, the minutes above [DayBodyAggregator.HIGH_MGDL]
 * @property contextMinutes declared minutes of each kind in the hour; only kinds with at least one minute
 */
data class DayBodyHour(
    val startMs: Long,
    val endMs: Long,
    val localHour: Int,
    val steps: Int?,
    val meanHeartRate: Double?,
    val glucoseMinutes: Double,
    val highMinutes: Double,
    val contextMinutes: Map<ReportContextKind, Int>
)

/** Builds the [DayBody] of one day from what [ReportBodySource] read and the CGM readings. Pure. */
object DayBodyAggregator {

    /** Glucose above this, in mg/dL, counts as high in an hour (the consensus limit of time above range). */
    const val HIGH_MGDL = 180.0

    private const val MINUTE_MS = 60_000L

    /**
     * @param body what the body source read, or null when there is no source
     * @param glucose CGM readings around the day, as [DayAggregator.aggregate] gets them
     * @return null when nothing about the body is known for the day
     */
    fun of(body: ReportBodyDay?, glucose: List<ReportGlucose>): DayBody? {
        if (body == null) return null
        val nothingKnown = body.hours.all { it.hasNoData } && body.night == null && body.vitals == ReportDailyVitals.UNKNOWN && body.contexts == null
        if (nothingKnown) return null
        val dayStart = body.hours.firstOrNull()?.startMs ?: return null
        val dayEnd = body.hours.last().endMs
        val glucoseByHour = glucosePerHour(body.hours, glucose, dayStart, dayEnd)
        val contexts = body.contexts
        val hours = body.hours.mapIndexed { i, hour ->
            DayBodyHour(
                startMs = hour.startMs,
                endMs = hour.endMs,
                localHour = hour.localHour,
                steps = hour.steps,
                meanHeartRate = hour.meanHeartRate,
                glucoseMinutes = glucoseByHour[i].first,
                highMinutes = glucoseByHour[i].second,
                contextMinutes = if (contexts == null) emptyMap() else contextMinutes(contexts, hour.startMs, hour.endMs)
            )
        }
        return DayBody(
            hours = hours,
            restingHeartRate = body.vitals.restingHeartRate,
            hrvMs = body.vitals.hrvMs,
            hrvMetric = body.vitals.hrvMetric,
            night = body.night,
            contextMinutes = contexts?.let { contextMinutes(it, dayStart, dayEnd) }
        )
    }

    /** (CGM minutes, minutes above [HIGH_MGDL]) of each hour, with the weights of the glucose statistics. */
    private fun glucosePerHour(hours: List<ReportBodyHour>, readings: List<ReportGlucose>, dayStart: Long, dayEnd: Long): List<Pair<Double, Double>> {
        val minutes = DoubleArray(hours.size)
        val high = DoubleArray(hours.size)
        // Same filter and weights as the day statistics (DayAggregator), so the hours add up to the day.
        val valid = readings
            .filter { it.timeMs < dayEnd && it.valueMgdl.isFinite() && it.valueMgdl >= GlucoseAccumulator.MIN_VALID_MGDL }
            .sortedBy { it.timeMs }
        val weights = readingMinutes(LongArray(valid.size) { valid[it].timeMs })
        valid.forEachIndexed { i, reading ->
            if (reading.timeMs < dayStart) return@forEachIndexed
            val index = hours.indexOfFirst { reading.timeMs >= it.startMs && reading.timeMs < it.endMs }
            if (index < 0) return@forEachIndexed
            minutes[index] += weights[i]
            if (reading.valueMgdl > HIGH_MGDL) high[index] += weights[i]
        }
        return hours.indices.map { minutes[it] to high[it] }
    }

    /**
     * Declared minutes of each kind in `[fromMs, toMs)`. Overlapping intervals of one kind count once, so two notes of
     * the same stress never make more minutes than the clock has.
     */
    internal fun contextMinutes(contexts: List<ReportContextInterval>, fromMs: Long, toMs: Long): Map<ReportContextKind, Int> =
        contexts.groupBy { it.kind }.mapNotNull { (kind, intervals) ->
            val clipped = intervals
                .map { maxOf(it.startMs, fromMs) to minOf(it.endMs, toMs) }
                .filter { (start, end) -> end > start }
                .sortedBy { it.first }
            var covered = 0L
            var runStart = Long.MIN_VALUE
            var runEnd = Long.MIN_VALUE
            clipped.forEach { (start, end) ->
                if (start > runEnd) {
                    if (runEnd > runStart) covered += runEnd - runStart
                    runStart = start
                    runEnd = end
                } else if (end > runEnd) {
                    runEnd = end
                }
            }
            if (runEnd > runStart) covered += runEnd - runStart
            val minutes = (covered / MINUTE_MS).toInt()
            if (minutes > 0) kind to minutes else null
        }.toMap()
}
