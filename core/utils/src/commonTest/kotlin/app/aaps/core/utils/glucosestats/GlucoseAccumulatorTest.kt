package app.aaps.core.utils.glucosestats

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * All data here is synthetic. The expected values are worked out by hand or by a plain reference calculation in the
 * test, never copied from the class under test.
 */
class GlucoseAccumulatorTest {

    private val tol = 1e-9

    @Test
    fun readingMinutes_firstCountsFive_restCountTimeSincePrevious_capAtFive() {
        val t0 = 1_000_000L
        val times = longArrayOf(t0, t0 + MIN, t0 + 2 * MIN, t0 + 7 * MIN, t0 + 127 * MIN, t0 + 127 * MIN)
        val minutes = readingMinutes(times)
        assertEquals(listOf(5.0, 1.0, 1.0, 5.0, 5.0, 0.0), minutes.toList())
    }

    @Test
    fun empty_hasNoSummary() {
        assertNull(GlucoseAccumulator().summary())
    }

    @Test
    fun sensorErrors_nan_andZeroMinutes_areSkipped() {
        val acc = GlucoseAccumulator()
        acc.add(38.0, 5.0, 3)
        acc.add(Double.NaN, 5.0, 3)
        acc.add(120.0, 0.0, 3)
        acc.add(120.0, Double.NaN, 3)
        acc.add(120.0, Double.POSITIVE_INFINITY, 3)
        acc.add(Double.POSITIVE_INFINITY, 5.0, 3)
        assertNull(acc.summary())
        assertEquals(0, acc.readingCount)
    }

    @Test
    fun readingMinutes_rejectsUnsortedTimes() {
        assertFailsWith<IllegalArgumentException> { readingMinutes(longArrayOf(10 * MIN, 5 * MIN)) }
    }

    @Test
    fun badHour_isRejected() {
        assertFailsWith<IllegalArgumentException> { GlucoseAccumulator().add(100.0, 5.0, 24) }
    }

    @Test
    fun bands_edgesFollowTheConsensus() {
        assertEquals(GlucoseBand.VERY_LOW, GlucoseBand.of(53.9))
        assertEquals(GlucoseBand.LOW, GlucoseBand.of(54.0))
        assertEquals(GlucoseBand.LOW, GlucoseBand.of(69.9))
        assertEquals(GlucoseBand.IN_RANGE, GlucoseBand.of(70.0))
        assertEquals(GlucoseBand.IN_RANGE, GlucoseBand.of(180.0))
        assertEquals(GlucoseBand.HIGH, GlucoseBand.of(180.1))
        assertEquals(GlucoseBand.HIGH, GlucoseBand.of(250.0))
        assertEquals(GlucoseBand.VERY_HIGH, GlucoseBand.of(250.1))
    }

    @Test
    fun handWorkedDay_meanSdBandsAndRisk() {
        // 4 readings of 5 min: 50, 100, 200, 300 -> 20 min.
        val acc = GlucoseAccumulator()
        listOf(50.0, 100.0, 200.0, 300.0).forEach { acc.add(it, 5.0, 8) }
        val s = acc.summary()!!
        assertEquals(20.0, s.minutes, tol)
        assertEquals(162.5, s.meanMgdl, tol)
        // population SD of 50, 100, 200, 300
        assertEquals(sqrt(((112.5 * 112.5) + (62.5 * 62.5) + (37.5 * 37.5) + (137.5 * 137.5)) / 4), s.standardDeviationMgdl, 1e-6)
        assertEquals(25.0, s.bandPercent.getValue(GlucoseBand.VERY_LOW), tol)
        assertEquals(0.0, s.bandPercent.getValue(GlucoseBand.LOW), tol)
        assertEquals(25.0, s.bandPercent.getValue(GlucoseBand.IN_RANGE), tol)
        assertEquals(25.0, s.bandPercent.getValue(GlucoseBand.HIGH), tol)
        assertEquals(25.0, s.bandPercent.getValue(GlucoseBand.VERY_HIGH), tol)
        assertEquals(25.0, s.belowPercent, tol)
        assertEquals(50.0, s.abovePercent, tol)
        assertEquals(3.31 + 0.02392 * 162.5, s.gmiPercent, tol)
        assertEquals((162.5 + 46.7) / 28.7, s.eA1cPercent, tol)
        // Worked by hand: risk(50) = 22.5, risk(100) = 0.48 (low side); risk(200) = 11.6, risk(300) = 34.0 (high side).
        assertEquals((22.5 + 0.48) / 4, s.lbgi, 0.1)
        assertEquals((11.6 + 34.0) / 4, s.hbgi, 0.1)
        assertEquals(s.lbgi, s.hourly.single().lbgi, tol)
        assertEquals(s.hbgi, s.hourly.single().hbgi, tol)
        assertEquals(listOf(8), s.hourly.map { it.hour })
        assertEquals(25.0, s.hourly.single().belowPercent, tol)
        assertEquals(25.0, s.hourly.single().veryLowPercent, tol)
    }

    @Test
    fun kovatchevRisk_isNearZeroAt112_andSymmetricSidesAreSplit() {
        val low = GlucoseAccumulator().apply { add(112.5, 5.0, 0) }.summary()!!
        assertTrue(low.lbgi < 0.01 && low.hbgi < 0.01, "risk at 112.5 should be ~0: ${low.lbgi} ${low.hbgi}")
        val hypo = GlucoseAccumulator().apply { add(50.0, 5.0, 0) }.summary()!!
        assertEquals(0.0, hypo.hbgi, tol)
        // By hand: f(50) = 1.509 * (ln(50)^1.084 - 5.381) = -1.50, risk = 10 * f² = 22.5.
        assertEquals(22.5, hypo.lbgi, 0.2)
    }

    @Test
    fun oneMinuteSensor_doesNotOutweighFiveMinuteSensor() {
        // Hour 0: a 1-min sensor at 60 mg/dL for 30 min (30 readings). Hour 1: a 5-min sensor at 150 for 30 min
        // (6 readings). By count the low would weigh 30/36 = 83 %. By time it is 50 %.
        val acc = GlucoseAccumulator()
        val times = LongArray(30) { it * MIN } + LongArray(6) { 30 * MIN + (it + 1) * 5 * MIN }
        val values = DoubleArray(30) { 60.0 } + DoubleArray(6) { 150.0 }
        val minutes = readingMinutes(times)
        values.indices.forEach { acc.add(values[it], minutes[it], if (it < 30) 0 else 1) }
        val s = acc.summary()!!
        // first reading counts 5, the 29 others 1 -> 34 min low; the 6 five-minute readings -> 30 min in range
        assertEquals(34.0 / 64.0 * 100.0, s.belowPercent, tol)
        assertEquals(36, s.readingCount)
    }

    @Test
    fun regularFiveMinuteCgm_givesTheSameBandsAsCountingReadings() {
        // On a regular 5-min CGM, weighting by minutes must not change the time-in-range of the Stats screen,
        // which counts readings.
        val values = syntheticDay(seed = 7)
        val times = LongArray(values.size) { it * 5 * MIN }
        val minutes = readingMinutes(times)
        val acc = GlucoseAccumulator()
        values.indices.forEach { acc.add(values[it], minutes[it], (it * 5 / 60) % 24) }
        val s = acc.summary()!!
        val n = values.size.toDouble()
        assertEquals(values.count { it in 70.0..180.0 } / n * 100.0, s.bandPercent.getValue(GlucoseBand.IN_RANGE), 1e-9)
        assertEquals(values.count { it < 54.0 } / n * 100.0, s.bandPercent.getValue(GlucoseBand.VERY_LOW), 1e-9)
        assertEquals(values.average(), s.meanMgdl, 1e-9)
    }

    @Test
    fun histogramPercentiles_matchExactPercentilesWithinOneBin() {
        val values = syntheticDay(seed = 11) + syntheticDay(seed = 12) + syntheticDay(seed = 13)
        val acc = GlucoseAccumulator()
        values.forEach { acc.add(it, 5.0, 14) }
        val s = acc.summary()!!
        val sorted = values.sorted()
        val hour = s.hourly.single()
        assertNear(exactPercentile(sorted, 0.10), hour.p10Mgdl)
        assertNear(exactPercentile(sorted, 0.25), hour.p25Mgdl)
        assertNear(exactPercentile(sorted, 0.50), hour.medianMgdl)
        assertNear(exactPercentile(sorted, 0.75), hour.p75Mgdl)
        assertNear(exactPercentile(sorted, 0.90), hour.p90Mgdl)
        assertNear(exactPercentile(sorted, 0.50), s.medianMgdl)
    }

    @Test
    fun valuesOutsideTheHistogram_areClampedForPercentiles_butBandsStayExact() {
        val acc = GlucoseAccumulator()
        acc.add(39.0, 5.0, 2)
        acc.add(450.0, 5.0, 2)
        val s = acc.summary()!!
        assertEquals(50.0, s.bandPercent.getValue(GlucoseBand.VERY_LOW), tol)
        assertEquals(50.0, s.bandPercent.getValue(GlucoseBand.VERY_HIGH), tol)
        assertEquals(244.5, s.meanMgdl, tol)
        assertTrue(s.hourly.single().p10Mgdl >= GlucoseAccumulator.HISTOGRAM_LOW_MGDL)
        assertTrue(s.hourly.single().p90Mgdl <= GlucoseAccumulator.HISTOGRAM_HIGH_MGDL)
    }

    @Test
    fun mergingDays_equalsOneAccumulatorForAllReadings() {
        val days = (1..5).map { syntheticDay(seed = it) }
        val all = GlucoseAccumulator()
        val merged = GlucoseAccumulator()
        days.forEach { day ->
            val oneDay = GlucoseAccumulator()
            day.forEachIndexed { i, v ->
                all.add(v, 5.0, (i * 5 / 60) % 24)
                oneDay.add(v, 5.0, (i * 5 / 60) % 24)
            }
            merged.merge(oneDay)
        }
        val a = all.summary()!!
        val m = merged.summary()!!
        assertEquals(a.minutes, m.minutes, 1e-6)
        assertEquals(a.readingCount, m.readingCount)
        assertEquals(a.meanMgdl, m.meanMgdl, 1e-9)
        assertEquals(a.standardDeviationMgdl, m.standardDeviationMgdl, 1e-6)
        assertEquals(a.medianMgdl, m.medianMgdl, 1e-9)
        assertEquals(a.lbgi, m.lbgi, 1e-9)
        GlucoseBand.entries.forEach { assertEquals(a.bandPercent.getValue(it), m.bandPercent.getValue(it), 1e-9) }
        // Sums are added in another order, so the risk can differ in the last digit.
        assertEquals(a.hourly.size, m.hourly.size)
        a.hourly.zip(m.hourly).forEach { (x, y) ->
            assertEquals(x.copy(lbgi = 0.0, hbgi = 0.0), y.copy(lbgi = 0.0, hbgi = 0.0))
            assertEquals(x.lbgi, y.lbgi, 1e-9)
            assertEquals(x.hbgi, y.hbgi, 1e-9)
        }
    }

    @Test
    fun snapshotAndRestore_giveTheSameSummary_andAreIndependentCopies() {
        val acc = GlucoseAccumulator()
        syntheticDay(seed = 3).forEachIndexed { i, v -> acc.add(v, 5.0, (i * 5 / 60) % 24) }
        val state = acc.snapshot()
        val restored = GlucoseAccumulator.restore(state)
        assertEquals(acc.summary(), restored.summary())
        acc.add(300.0, 5.0, 0)
        assertEquals(GlucoseAccumulator.restore(state).summary(), restored.summary())
    }

    @Test
    fun restore_rejectsAnotherLayout() {
        val badSizes = GlucoseAccumulatorState(GlucoseAccumulator.LAYOUT_VERSION, DoubleArray(3), DoubleArray(3), DoubleArray(24), DoubleArray(24), 0.0, 0.0, 0)
        assertFailsWith<IllegalArgumentException> { GlucoseAccumulator.restore(badSizes) }
        val good = GlucoseAccumulator().apply { add(100.0, 5.0, 0) }.snapshot()
        val oldLayout = GlucoseAccumulatorState(
            0, good.bandMinutes, good.histogram, good.lbgiSum, good.hbgiSum, good.weightedSum, good.weightedSquareSum, good.readingCount
        )
        assertFailsWith<IllegalArgumentException> { GlucoseAccumulator.restore(oldLayout) }
    }

    @Test
    fun percentile_isWeightedByMinutes() {
        // 100 mg/dL for 1 min, 200 mg/dL for 3 min: by time the median is 200. By count it would be 150.
        val acc = GlucoseAccumulator()
        acc.add(100.0, 1.0, 5)
        acc.add(200.0, 3.0, 5)
        val median = acc.summary()!!.hourly.single().medianMgdl
        assertTrue(median >= 200.0 && median < 202.0, "median was $median")
    }

    private fun assertNear(expected: Double, actual: Double) =
        assertTrue(abs(expected - actual) <= GlucoseAccumulator.BIN_WIDTH_MGDL, "expected ~$expected, was $actual")

    /** (n-1)*p rank with linear interpolation, like the AGP card of the Stats screen. */
    private fun exactPercentile(sorted: List<Double>, p: Double): Double {
        val pos = p * sorted.lastIndex
        val lo = pos.toInt()
        val hi = (lo + 1).coerceAtMost(sorted.lastIndex)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
    }

    /** 288 five-minute values of a made-up day, from a fixed seed, between 45 and 330 mg/dL. */
    private fun syntheticDay(seed: Int): List<Double> {
        var x = seed.toLong() * 2654435761L + 12345L
        var bg = 120.0
        return List(288) {
            x = (x * 6364136223846793005L + 1442695040888963407L)
            val step = ((x ushr 33) % 21L).toDouble() - 10.0
            bg = (bg + step).coerceIn(45.0, 330.0)
            // whole and half mg/dL, as from a mmol/L sensor
            (bg * 2).toInt() / 2.0
        }
    }

    private companion object {

        const val MIN = 60_000L
    }
}
