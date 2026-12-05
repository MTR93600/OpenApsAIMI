package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.core.utils.glucosestats.GlucoseHourSummary
import kotlin.test.Test
import kotlin.test.assertEquals

class ReportGeometryTest {

    private fun hour(hour: Int, p10: Double = 80.0, p25: Double = 100.0, median: Double = 130.0, p75: Double = 160.0, p90: Double = 200.0) =
        GlucoseHourSummary(
            hour = hour, minutes = 60.0, p10Mgdl = p10, p25Mgdl = p25, medianMgdl = median, p75Mgdl = p75, p90Mgdl = p90,
            belowPercent = 0.0, veryLowPercent = 0.0, lbgi = 0.0, hbgi = 0.0
        )

    @Test
    fun `the glucose axis is rounded up and kept within its bounds`() {
        assertEquals(GlucoseAxis(0.0, 300.0), ReportGeometry.glucoseAxis(emptyList()))
        assertEquals(GlucoseAxis(0.0, 300.0), ReportGeometry.glucoseAxis(listOf(hour(0, p90 = 180.0))))
        assertEquals(GlucoseAxis(0.0, 400.0), ReportGeometry.glucoseAxis(listOf(hour(0, p90 = 301.0))))
        assertEquals(GlucoseAxis(0.0, 400.0), ReportGeometry.glucoseAxis(listOf(hour(0, p90 = 520.0))))
    }

    @Test
    fun `ticks go from the top down every 100 mg per dL`() {
        assertEquals(listOf(300.0, 200.0, 100.0, 0.0), ReportGeometry.ticks(GlucoseAxis(0.0, 300.0)))
        assertEquals(listOf(400.0, 300.0, 200.0, 100.0, 0.0), ReportGeometry.ticks(GlucoseAxis(0.0, 400.0)))
    }

    @Test
    fun `y goes down as glucose goes up and stays on the chart`() {
        val axis = GlucoseAxis(0.0, 400.0)
        assertEquals(200f, ReportGeometry.yOf(0.0, axis, 200f))
        assertEquals(100f, ReportGeometry.yOf(200.0, axis, 200f))
        assertEquals(0f, ReportGeometry.yOf(400.0, axis, 200f))
        assertEquals(0f, ReportGeometry.yOf(600.0, axis, 200f))
        assertEquals(200f, ReportGeometry.yOf(-10.0, axis, 200f))
    }

    @Test
    fun `hours are placed in the middle of their slot`() {
        assertEquals(5f, ReportGeometry.xOfHour(0, 240f))
        assertEquals(235f, ReportGeometry.xOfHour(23, 240f))
        assertEquals(60f, ReportGeometry.xOfHourStart(6, 240f))
    }

    @Test
    fun `hours without data cut the band into runs`() {
        val runs = ReportGeometry.consecutiveRuns(listOf(hour(5), hour(0), hour(1), hour(2), hour(23)))
        assertEquals(listOf(listOf(0, 1, 2), listOf(5), listOf(23)), runs.map { run -> run.map { it.hour } })
        assertEquals(emptyList(), ReportGeometry.consecutiveRuns(emptyList()))
    }

    @Test
    fun `a band is the upper line then the lower line back`() {
        val axis = GlucoseAxis(0.0, 400.0)
        val run = listOf(hour(0, p10 = 100.0, p90 = 300.0), hour(1, p10 = 200.0, p90 = 400.0))
        val band = ReportGeometry.band(run, { it.p10Mgdl }, { it.p90Mgdl }, axis, width = 240f, height = 400f)
        assertEquals(
            listOf(ChartPoint(5f, 100f), ChartPoint(15f, 0f), ChartPoint(15f, 200f), ChartPoint(5f, 300f)),
            band
        )
    }

    @Test
    fun `a stack fills the bar in the order given`() {
        val parts = ReportGeometry.stack(listOf(10.0, 30.0, 60.0), 200f)
        assertEquals(listOf(BarSegment(0f, 20f), BarSegment(20f, 60f), BarSegment(80f, 120f)), parts)
    }

    @Test
    fun `a stack that does not add up to 100 still fills the bar`() {
        val parts = ReportGeometry.stack(listOf(1.0, 1.0, -3.0), 100f)
        assertEquals(listOf(BarSegment(0f, 50f), BarSegment(50f, 50f), BarSegment(100f, 0f)), parts)
    }

    @Test
    fun `an empty stack has no length`() {
        assertEquals(listOf(BarSegment(0f, 0f), BarSegment(0f, 0f)), ReportGeometry.stack(listOf(0.0, 0.0), 100f))
    }

    @Test
    fun `the hypo risk axis is rounded up to 5 per cent`() {
        assertEquals(5.0, ReportGeometry.riskAxisTop(emptyList()))
        assertEquals(5.0, ReportGeometry.riskAxisTop(listOf(0.0, 1.2)))
        assertEquals(15.0, ReportGeometry.riskAxisTop(listOf(3.0, 12.5)))
        assertEquals(10.0, ReportGeometry.riskAxisTop(listOf(10.0)))
    }

    @Test
    fun `hours without data are the hours missing from the summary`() {
        assertEquals((3 until 24).toList(), ReportGeometry.hoursWithoutData(listOf(hour(0), hour(2), hour(1))))
        assertEquals((0 until 24).toList(), ReportGeometry.hoursWithoutData(emptyList()))
        assertEquals(emptyList(), ReportGeometry.hoursWithoutData((0 until 24).map { hour(it) }))
    }

    @Test
    fun `bar heights follow the axis and stay on the chart`() {
        assertEquals(50f, ReportGeometry.barHeight(5.0, 10.0, 100f))
        assertEquals(100f, ReportGeometry.barHeight(20.0, 10.0, 100f))
        assertEquals(0f, ReportGeometry.barHeight(-1.0, 10.0, 100f))
        assertEquals(0f, ReportGeometry.barHeight(5.0, 0.0, 100f))
    }
}
