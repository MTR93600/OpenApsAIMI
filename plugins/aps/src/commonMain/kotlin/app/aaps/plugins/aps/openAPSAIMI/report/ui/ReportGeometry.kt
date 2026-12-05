package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.core.utils.glucosestats.GlucoseHourSummary
import kotlin.math.ceil
import kotlin.math.max

/** A point of a chart, in pixels, with y going down. */
data class ChartPoint(val x: Float, val y: Float)

/** One part of a stacked bar: it starts at [start] and is [length] long, in pixels. */
data class BarSegment(val start: Float, val length: Float)

/** The value range of the glucose axis, in mg/dL. */
data class GlucoseAxis(val minMgdl: Double, val maxMgdl: Double)

/**
 * The pure geometry of the report charts: no Compose, no canvas. The screen draws with it, and the PDF of the report
 * can use the same numbers. Sizes are in pixels; values are in mg/dL or in per cent.
 */
object ReportGeometry {

    /**
     * The glucose axis starts at 0 and ends at the highest 90th percentile rounded up to [AXIS_STEP_MGDL], from
     * [AXIS_LOWEST_TOP_MGDL] to [AXIS_HIGHEST_TOP_MGDL]. So the target lines are always on it and the ticks are round.
     */
    const val AXIS_MIN_MGDL = 0.0
    const val AXIS_LOWEST_TOP_MGDL = 300.0
    const val AXIS_HIGHEST_TOP_MGDL = 400.0
    const val AXIS_STEP_MGDL = 100.0

    /** The hypo risk axis is rounded up to this step, in per cent, and is never lower than it. */
    const val RISK_STEP_PERCENT = 5.0

    /** Hours of a day, the width of the hourly charts. */
    const val HOURS = 24

    /** The glucose axis for [hours]. */
    fun glucoseAxis(hours: List<GlucoseHourSummary>): GlucoseAxis {
        val highest = hours.maxOfOrNull { it.p90Mgdl } ?: AXIS_LOWEST_TOP_MGDL
        val top = (ceil(highest / AXIS_STEP_MGDL) * AXIS_STEP_MGDL).coerceIn(AXIS_LOWEST_TOP_MGDL, AXIS_HIGHEST_TOP_MGDL)
        return GlucoseAxis(AXIS_MIN_MGDL, top)
    }

    /** The values of the axis ticks, from the top down, one every [AXIS_STEP_MGDL]. */
    fun ticks(axis: GlucoseAxis): List<Double> {
        val count = ((axis.maxMgdl - axis.minMgdl) / AXIS_STEP_MGDL).toInt()
        return (count downTo 0).map { axis.minMgdl + it * AXIS_STEP_MGDL }
    }

    /** The y of [valueMgdl] in a chart [height] high. Values off the axis are put on its edge. */
    fun yOf(valueMgdl: Double, axis: GlucoseAxis, height: Float): Float {
        val share = ((valueMgdl - axis.minMgdl) / (axis.maxMgdl - axis.minMgdl)).coerceIn(0.0, 1.0)
        return (height * (1.0 - share)).toFloat()
    }

    /** The x of the middle of [hour] in a chart [width] wide. */
    fun xOfHour(hour: Int, width: Float): Float = width * (hour + 0.5f) / HOURS

    /** The x where [hour] starts, for the hour grid lines and the bars. */
    fun xOfHourStart(hour: Int, width: Float): Float = width * hour / HOURS

    /**
     * The hours of [hours] cut into runs of hours that follow each other. An hour without data is a gap: a band
     * drawn over it would show values that do not exist. Hour 23 and hour 0 are not joined: the chart is one day.
     */
    fun consecutiveRuns(hours: List<GlucoseHourSummary>): List<List<GlucoseHourSummary>> {
        val runs = mutableListOf<MutableList<GlucoseHourSummary>>()
        hours.sortedBy { it.hour }.forEach { hour ->
            val last = runs.lastOrNull()
            if (last != null && last.last().hour == hour.hour - 1) last.add(hour) else runs.add(mutableListOf(hour))
        }
        return runs
    }

    /** The line through [value] of each hour of [run]. */
    fun line(run: List<GlucoseHourSummary>, value: (GlucoseHourSummary) -> Double, axis: GlucoseAxis, width: Float, height: Float): List<ChartPoint> =
        run.map { ChartPoint(xOfHour(it.hour, width), yOf(value(it), axis, height)) }

    /** The closed outline of the band between [lower] and [upper] over [run]: the upper line left to right, then the lower line back. */
    fun band(
        run: List<GlucoseHourSummary>,
        lower: (GlucoseHourSummary) -> Double,
        upper: (GlucoseHourSummary) -> Double,
        axis: GlucoseAxis,
        width: Float,
        height: Float
    ): List<ChartPoint> = line(run, upper, axis, width, height) + line(run, lower, axis, width, height).asReversed()

    /**
     * The parts of a stacked bar [length] long, one per value, in the order given. Each part is as long as its share of
     * the sum, so shares that do not add up to exactly 100 still fill the bar. Negative values count as 0. All parts
     * have length 0 when the sum is 0.
     */
    fun stack(values: List<Double>, length: Float): List<BarSegment> {
        val positive = values.map { max(it, 0.0) }
        val total = positive.sum()
        var start = 0f
        return positive.map { value ->
            val part = if (total > 0.0) (value / total * length).toFloat() else 0f
            BarSegment(start, part).also { start += part }
        }
    }

    /** The top of the hypo risk axis: the highest hourly share rounded up to [RISK_STEP_PERCENT]. */
    fun riskAxisTop(percents: List<Double>): Double {
        val highest = percents.maxOrNull() ?: 0.0
        return max(RISK_STEP_PERCENT, ceil(highest / RISK_STEP_PERCENT) * RISK_STEP_PERCENT)
    }

    /**
     * The hours of the day that have no entry in [hours]. An hourly bar chart marks them, so an hour without data does
     * not look like an hour at 0 %.
     */
    fun hoursWithoutData(hours: List<GlucoseHourSummary>): List<Int> {
        val present = hours.map { it.hour }.toSet()
        return (0 until HOURS).filterNot { it in present }
    }

    /** The height of a bar for [value] on an axis from 0 to [top], in a chart [height] high. */
    fun barHeight(value: Double, top: Double, height: Float): Float =
        if (top <= 0.0) 0f else (value / top).coerceIn(0.0, 1.0).toFloat() * height
}
