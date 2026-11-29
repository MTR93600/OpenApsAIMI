package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.aps.openAPS.DeltaCalculator
import app.aaps.plugins.aps.openAPSAIMI.parity.PlainDecimalFormatter
import app.aaps.plugins.aps.openAPSAIMI.parity.SteppingDateUtil
import app.aaps.plugins.aps.openAPSAIMI.parity.StoreOnlyIobCobCalculator
import app.aaps.plugins.aps.openAPSAIMI.parity.TableOnlyStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * What [GlucoseStatusCalculatorAimi] does today, written down while it is taken apart (step C2.d).
 * Every expected number was computed by the code as it is. A number here is not a statement that
 * the value is right.
 *
 * Since step 7 of C2.d the class has no cache: every call reads the table again, and a call that
 * allows old data reads no clock. Before, a call that allowed old data got the last result again
 * for 30 seconds, also when that result was "no data".
 *
 * Since step 4 of C2.d the acceleration filter keeps no state between calls, see
 * [AimiGlucoseFeatureRules.filteredAcceleration]. Before that step the filter was shared by the
 * whole process, and the acceleration of a table depended on the calls made before: for the clean
 * rise 0.8704 on a first call, then 0.9832, 0.9978, and 0.9999999999999499 after many calls. The
 * pinned accelerations here are the values those many calls came to.
 */
class GlucoseStatusCalculatorAimiTest {

    /** The time of the newest row: 2 minutes before a point of the 5 minute grid. */
    private val headMs = 1_773_133_080_000L

    /** The calculator is asked one minute after the newest row. */
    private val askMs = headMs + 60_000L

    /** A rise that gets faster, newest first, 5 minutes apart. */
    private val riseValues = listOf(151.0, 142.0, 134.0, 127.0, 121.0, 116.0, 112.0, 109.0, 107.0, 106.0, 105.0, 105.0, 104.0)

    /** A fall after a flat top, newest first, 5 minutes apart. */
    private val fallValues = listOf(98.0, 104.0, 111.0, 117.0, 122.0, 126.0, 129.0, 131.0, 132.0, 132.0, 131.0, 130.0, 128.0)

    /** A flat trace with a little noise, newest first, 5 minutes apart. */
    private val flatValues = listOf(110.0, 111.0, 109.0, 110.0, 112.0, 110.0, 108.0, 110.0, 111.0, 110.0, 109.0, 110.0, 110.0)

    private fun row(minutesAgo: Int, value: Double, filledGap: Boolean = false, smoothed: Double? = null) = InMemoryGlucoseValue(
        timestamp = headMs - minutesAgo * 60_000L,
        value = value,
        trendArrow = TrendArrow.FLAT,
        smoothed = smoothed,
        calibrated = null,
        filledGap = filledGap,
        sourceSensor = SourceSensor.DEXCOM_G6_NATIVE,
    )

    private fun table(values: List<Double>): MutableList<InMemoryGlucoseValue> =
        values.mapIndexed { index, value -> row(minutesAgo = 5 * index, value = value) }.toMutableList()

    private class Bench(val store: TableOnlyStore, val clock: SteppingDateUtil, val calculator: GlucoseStatusCalculatorAimi)

    private fun bench(table: MutableList<InMemoryGlucoseValue>?): Bench {
        val store = TableOnlyStore(table)
        val clock = SteppingDateUtil(askMs)
        val calculator = GlucoseStatusCalculatorAimi(
            log = NoOpAapsLogger,
            iobCobCalculator = StoreOnlyIobCobCalculator(store),
            dateUtil = clock,
            fmt = PlainDecimalFormatter,
            deltaCalculator = DeltaCalculator(NoOpAapsLogger),
            preferences = MapPreferences(),
        )
        return Bench(store, clock, calculator)
    }

    /** glucose, delta, short delta, long delta, band minutes, band average, parabola minutes, deltaPl, deltaPn, acceleration, a0, a1, a2, R². */
    private fun statusNumbers(result: GlucoseStatusCalculatorAimi.Result): List<Double> = with(assertNotNull(result.gs)) {
        listOf(glucose, delta, shortAvgDelta, longAvgDelta, duraISFminutes, duraISFaverage, parabolaMinutes, deltaPl, deltaPn, bgAcceleration, a0, a1, a2, corrSqu)
    }

    /** acceleration, delta5Prev, delta5Next, R², parabola minutes, a0, a1, a2, band minutes, band average, combined delta. */
    private fun featureNumbers(result: GlucoseStatusCalculatorAimi.Result): List<Double> = with(assertNotNull(result.features)) {
        listOf(accel, delta5Prev, delta5Next, corrR2, parabolaMinutes, a0, a1, a2, stable5pctMinutes, stable5pctAverage, combinedDelta)
    }

    /** acceleration, delta5Prev, delta5Next, R², parabola minutes: what the fit gives. All 0 when there is no fit. */
    private fun fitNumbers(result: GlucoseStatusCalculatorAimi.Result): List<Double> = featureNumbers(result).take(5)

    private val noFit = listOf(0.0, 0.0, 0.0, 0.0, 0.0)

    @Test
    fun aCleanTable() {
        val result = bench(table(riseValues)).calculator.compute(allowOldData = false)

        assertEquals(PIN_RISE_STATUS, statusNumbers(result))
        assertEquals(PIN_RISE_FEATURES, featureNumbers(result))
        // The best window is 30 minutes long and "parabola minutes" is 150: 5 times the length.
        // Pinned as it is.
        assertEquals(150.0, assertNotNull(result.features).parabolaMinutes)
        // The table is an exact parabola with an acceleration of 1.0 mg/dL per 5 minutes squared,
        // and each of the 4 windows gives that acceleration, so the filtered one is 1.0 too.
        assertEquals(PIN_RISE_ACCEL, assertNotNull(result.features).accel)
        assertEquals(true, assertNotNull(result.features).isNightGrowthCandidate)
        assertEquals(headMs, assertNotNull(result.gs).date)
        assertEquals(SourceSensor.DEXCOM_G6_NATIVE, assertNotNull(result.gs).sourceSensor)
    }

    @Test
    fun theSameTableGivesTheSameResultOnAnotherCalculator() {
        val first = bench(table(riseValues)).calculator.compute(allowOldData = false)
        val second = bench(table(riseValues)).calculator.compute(allowOldData = false)

        assertEquals(featureNumbers(first), featureNumbers(second))
        assertEquals(statusNumbers(first), statusNumbers(second))
    }

    @Test
    fun repeatedCallsOnOneTableGiveTheSameResultBitForBit() {
        for (values in listOf(riseValues, fallValues, flatValues)) {
            val calculator = bench(table(values)).calculator

            val results = (1..40).map { calculator.compute(allowOldData = false) }

            val first = results.first()
            for (result in results) {
                assertEquals(featureNumbers(first).map { it.toRawBits() }, featureNumbers(result).map { it.toRawBits() })
                assertEquals(statusNumbers(first).map { it.toRawBits() }, statusNumbers(result).map { it.toRawBits() })
            }
        }
    }

    @Test
    fun theResultDoesNotDependOnTheTablesOfTheCallsBefore() {
        val alone = bench(table(riseValues)).calculator.compute(allowOldData = false)

        // Other calculators and one calculator that gets other tables first: nothing is kept.
        bench(table(fallValues)).calculator.compute(allowOldData = false)
        bench(table(flatValues)).calculator.compute(allowOldData = false)
        val shared = bench(table(fallValues))
        repeat(3) { shared.calculator.compute(allowOldData = false) }
        shared.store.table = table(riseValues)
        val afterAFall = shared.calculator.compute(allowOldData = false)

        assertEquals(PIN_RISE_FEATURES, featureNumbers(alone))
        assertEquals(featureNumbers(alone).map { it.toRawBits() }, featureNumbers(afterAFall).map { it.toRawBits() })
        assertEquals(statusNumbers(alone).map { it.toRawBits() }, statusNumbers(afterAFall).map { it.toRawBits() })
    }

    @Test
    fun aFall() {
        val result = bench(table(fallValues)).calculator.compute(allowOldData = false)

        assertEquals(PIN_FALL_STATUS, statusNumbers(result))
        assertEquals(PIN_FALL_FEATURES, featureNumbers(result))
        // The best window is the first one (R² 0.999) and its own acceleration is 0. The filtered
        // acceleration is -0.36, because the filter also takes in the windows after it, which curve
        // down. Pinned as it is.
        assertEquals(false, assertNotNull(result.features).isNightGrowthCandidate)
    }

    @Test
    fun aCallThatAllowsOldDataReadsTheTableAgainAndReadsNoClock() {
        val bench = bench(table(riseValues))

        val computed = bench.calculator.compute(allowOldData = true)
        val features = assertNotNull(bench.calculator.getAimiFeatures(allowOldData = true))
        val status = assertNotNull(bench.calculator.getGlucoseStatusData(allowOldData = true))

        // There is no cache: each of the three calls read the table.
        assertEquals(3, bench.store.tableReads)
        assertEquals(0, bench.clock.nowReads)
        assertEquals(computed.features, features)
        assertEquals(computed.gs, status)
    }

    @Test
    fun aCallThatDoesNotAllowOldDataReadsTheTableAndTheClockEachTime() {
        val bench = bench(table(riseValues))

        val first = assertNotNull(bench.calculator.getAimiFeatures(allowOldData = false))
        val second = assertNotNull(bench.calculator.getAimiFeatures(allowOldData = false))
        val third = assertNotNull(bench.calculator.getGlucoseStatusData(allowOldData = false))

        assertEquals(3, bench.store.tableReads)
        // One clock read per call, for the freshness test.
        assertEquals(3, bench.clock.nowReads)
        assertEquals(listOf(PIN_RISE_ACCEL, PIN_RISE_ACCEL, PIN_RISE_ACCEL), listOf(first.accel, second.accel, third.bgAcceleration))
    }

    @Test
    fun aTableThatChangesIsSeenAtOnce() {
        val bench = bench(table(fallValues))
        assertEquals(PIN_FALL_FEATURES, featureNumbers(bench.calculator.compute(allowOldData = true)))

        // A new table arrives right after. Before, a call that allowed old data got the old result
        // for 30 seconds.
        bench.store.table = table(riseValues)

        assertEquals(PIN_RISE_ACCEL, assertNotNull(bench.calculator.getAimiFeatures(allowOldData = true)).accel)
        assertEquals(PIN_RISE_STATUS, statusNumbers(bench.calculator.compute(allowOldData = true)))
        assertEquals(151.0, assertNotNull(bench.calculator.getGlucoseStatusData(allowOldData = true)).glucose)
    }

    @Test
    fun anEmptyResultIsNotRemembered() {
        val bench = bench(null)
        val empty = bench.calculator.compute(allowOldData = true)
        assertNull(empty.gs)
        assertNull(empty.features)
        assertEquals(0, bench.clock.nowReads)

        // A table arrives. Before, a call that allowed old data still got "no data" for 30 seconds.
        bench.store.table = table(riseValues)

        assertNotNull(bench.calculator.getGlucoseStatusData(allowOldData = true))
        assertNotNull(bench.calculator.getAimiFeatures(allowOldData = true))
        assertEquals(3, bench.store.tableReads)
    }

    @Test
    fun theRowsACallerGivesAreUsedAndTheStoreIsNotRead() {
        val bench = bench(table(fallValues))

        val result = bench.calculator.compute(table(riseValues), allowOldData = true)

        assertEquals(PIN_RISE_STATUS, statusNumbers(result))
        assertEquals(PIN_RISE_FEATURES, featureNumbers(result))
        assertNull(bench.calculator.compute(null, allowOldData = true).gs)
        assertNull(bench.calculator.compute(emptyList(), allowOldData = true).features)
        assertEquals(0, bench.store.tableReads)
        assertEquals(0, bench.clock.nowReads)
    }

    @Test
    fun anEmptyTableGivesAnEmptyResult() {
        val result = bench(mutableListOf()).calculator.compute(allowOldData = true)

        assertNull(result.gs)
        assertNull(result.features)
    }

    @Test
    fun dataOlderThan7MinutesIsRefusedUnlessOldDataIsAllowed() {
        val sevenMinutesMs = 7 * 60_000L

        // Exactly 7 minutes old: still fresh.
        val atTheLimit = bench(table(riseValues))
        atTheLimit.clock.nextNow = headMs + sevenMinutesMs
        assertNotNull(atTheLimit.calculator.compute(allowOldData = false).gs)

        // One millisecond more: refused.
        val tooOld = bench(table(riseValues))
        tooOld.clock.nextNow = headMs + sevenMinutesMs + 1
        val refused = tooOld.calculator.compute(allowOldData = false)
        assertNull(refused.gs)
        assertNull(refused.features)

        // The same old table with old data allowed: the full result.
        tooOld.clock.nextNow = headMs + sevenMinutesMs + 1
        val allowed = tooOld.calculator.compute(allowOldData = true)
        assertEquals(PIN_RISE_STATUS, statusNumbers(allowed))
    }

    @Test
    fun aRefusedOldTableIsNotRemembered() {
        val bench = bench(table(riseValues))
        bench.clock.nextNow = headMs + 7 * 60_000L + 1
        assertNull(bench.calculator.getGlucoseStatusData(allowOldData = false))

        // A call that allows old data comes right after. Before, it got the stored "no data".
        val allowed = assertNotNull(bench.calculator.getGlucoseStatusData(allowOldData = true))

        assertEquals(151.0, allowed.glucose)
        assertEquals(2, bench.store.tableReads)
    }

    @Test
    fun aTableOf3RowsGetsNoFit() {
        val result = bench(table(riseValues.take(3))).calculator.compute(allowOldData = false)

        assertEquals(noFit, fitNumbers(result))
        assertEquals(PIN_THREE_ROWS_STATUS, statusNumbers(result))
        assertEquals(false, assertNotNull(result.features).isNightGrowthCandidate)
    }

    @Test
    fun fewerThan4ValidRowsGetNoFit() {
        // Six rows, but only the three newest are valid.
        val rows = table(riseValues.take(6))
        rows[3] = row(minutesAgo = 15, value = 39.0)
        rows[4] = row(minutesAgo = 20, value = 127.0, filledGap = true)
        rows[5] = row(minutesAgo = 25, value = 20.0)
        val result = bench(rows).calculator.compute(allowOldData = false)

        assertEquals(noFit, fitNumbers(result))
        assertEquals(PIN_THREE_VALID_ROWS_STATUS, statusNumbers(result))
    }

    @Test
    fun oneFilledGapRowNearTheHeadEndsTheFitWindow() {
        // The row of 10 minutes ago is a filled gap. The next valid row is 10 minutes after its
        // neighbour, more than the 9 minutes the fit allows, so the fit stops with 2 rows.
        val rows = table(riseValues)
        rows[2] = row(minutesAgo = 10, value = 134.0, filledGap = true)
        val result = bench(rows).calculator.compute(allowOldData = false)

        assertEquals(noFit, fitNumbers(result))
        assertEquals(PIN_FILLED_AT_10_STATUS, statusNumbers(result))
    }

    @Test
    fun aFilledGapRow20MinutesBackLeavesOneFitWindow() {
        val rows = table(riseValues)
        rows[4] = row(minutesAgo = 20, value = 121.0, filledGap = true)
        val result = bench(rows).calculator.compute(allowOldData = false)

        assertEquals(PIN_FILLED_AT_20_FEATURES, featureNumbers(result))
        assertEquals(PIN_FILLED_AT_20_STATUS, statusNumbers(result))
    }

    @Test
    fun aSensorGapOf30MinutesWithFilledRows() {
        // Three new readings after a gap: the rows of 15 to 40 minutes ago are filled.
        val rows = table(riseValues)
        for (index in 3..8) rows[index] = row(minutesAgo = 5 * index, value = riseValues[index], filledGap = true)
        val result = bench(rows).calculator.compute(allowOldData = false)

        assertEquals(noFit, fitNumbers(result))
        // The deltas come from every row, filled or not. The stable band skips the filled rows.
        assertEquals(PIN_GAP_STATUS, statusNumbers(result))
        assertEquals(PIN_GAP_FEATURES, featureNumbers(result))
    }

    @Test
    fun aValueOf39InTheHistoryEndsTheFitWindow() {
        val rows = table(riseValues)
        rows[4] = row(minutesAgo = 20, value = 39.0)
        val result = bench(rows).calculator.compute(allowOldData = false)

        // The same fit as with a filled row at that place: one window of 4 rows. With one window the
        // filtered acceleration is the acceleration of that window.
        assertEquals(PIN_FILLED_AT_20_FEATURES.take(8), featureNumbers(result).take(8))
        assertEquals(PIN_LOW_AT_20_STATUS, statusNumbers(result))
    }

    @Test
    fun aHeadOf39IsStillTheGlucoseOfTheStatus() {
        val rows = table(riseValues)
        rows[0] = row(minutesAgo = 0, value = 39.0)
        val result = bench(rows).calculator.compute(allowOldData = false)

        // The head is not tested: the status holds 39, and the deltas and the band start from it.
        // The fit leaves the head out, but R² is counted over every row of the window, the head
        // too, so it is negative here (-0.44). Pinned as it is.
        assertEquals(PIN_HEAD_39_STATUS, statusNumbers(result))
        assertEquals(PIN_HEAD_39_FEATURES, featureNumbers(result))
    }

    @Test
    fun aFlatNoisyTable() {
        val result = bench(table(flatValues)).calculator.compute(allowOldData = false)

        // The stable band covers the whole table here: 60 minutes.
        assertEquals(PIN_FLAT_STATUS, statusNumbers(result))
        assertEquals(PIN_FLAT_FEATURES, featureNumbers(result))
        // The newest delta is -1 mg/dL, and the fit of the best window (20 minutes, R² 0.52) gives a
        // rise: +0.77 before, +1.49 after, acceleration +0.28. Pinned as it is.
        assertEquals(true, assertNotNull(result.features).isNightGrowthCandidate)
    }

    @Test
    fun aRawValueOf39WithASmoothedValueAboveIsUsedByTheFitButNotByTheBand() {
        // The fit and the deltas look at the smoothed value, the stable band looks at the raw value.
        val rows = table(flatValues)
        rows[1] = row(minutesAgo = 5, value = 39.0, smoothed = 111.0)
        val result = bench(rows).calculator.compute(allowOldData = false)

        // The fit and the combined delta are those of the clean table. The band average is not.
        assertEquals(PIN_FLAT_FEATURES.take(8), featureNumbers(result).take(8))
        assertEquals(PIN_FLAT_FEATURES[10], featureNumbers(result)[10])
        assertEquals(PIN_RAW_39_FEATURES, featureNumbers(result))
        assertNotEquals(PIN_FLAT_FEATURES[9], featureNumbers(result)[9])
    }

    private companion object {

        val PIN_RISE_STATUS: List<Double> = listOf(151.0, 9.0, 8.5, 6.5, 0.0, 151.0, 150.0, 9.000000000000139, 10.00000000000007, 0.9999999999999498, 151.0, 9.5, 0.5, 1.0)
        val PIN_RISE_FEATURES: List<Double> =
            listOf(0.9999999999999498, 9.000000000000139, 10.00000000000007, 1.0, 150.0, 151.00000000000017, 9.500000000000105, 0.49999999999996503, 0.0, 151.0, 8.0)
        const val PIN_RISE_ACCEL: Double = 0.9999999999999498
        val PIN_FALL_STATUS: List<Double> =
            listOf(98.0, -6.0, -6.28, -5.15, 0.0, 98.0, 75.0, -6.400000000000006, -6.400000000000147, -0.35898109243702037, 97.9, -6.4, 0.0, 0.999)
        val PIN_FALL_FEATURES: List<Double> = listOf(
            -0.35898109243702037, -6.400000000000006, -6.400000000000147, 0.9990243902439024, 75.0, 97.89999999999978, -6.400000000000077, -7.105427357601002E-14,
            0.0, 98.0, -5.807989417989418,
        )
        val PIN_FLAT_STATUS: List<Double> =
            listOf(110.0, -1.0, -0.17, -0.06, 60.0, 110.0, 100.0, 0.7714285714286433, 1.4857142857144223, 0.28059348739504303, 110.5, 1.13, 0.36, 0.5165)
        val PIN_FLAT_FEATURES: List<Double> = listOf(
            0.28059348739504303, 0.7714285714286433, 1.4857142857144223, 0.516483516483519, 100.0, 110.51428571428694, 1.128571428571533, 0.3571428571428896,
            60.0, 110.0, -0.4083333333333334,
        )
        val PIN_THREE_ROWS_STATUS: List<Double> = listOf(151.0, 9.0, 8.75, 0.0, 0.0, 151.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val PIN_THREE_VALID_ROWS_STATUS: List<Double> = listOf(151.0, 9.0, 8.75, 6.0, 0.0, 151.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val PIN_FILLED_AT_10_STATUS: List<Double> = listOf(151.0, 9.0, 8.5, 6.5, 0.0, 151.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val PIN_FILLED_AT_20_FEATURES: List<Double> =
            listOf(1.0000000000000142, 9.000000000000057, 10.000000000000071, 1.0, 75.0, 151.00000000000009, 9.500000000000064, 0.5000000000000071, 0.0, 151.0, 8.0)
        val PIN_FILLED_AT_20_STATUS: List<Double> = listOf(151.0, 9.0, 8.5, 6.5, 0.0, 151.0, 75.0, 9.000000000000057, 10.000000000000071, 1.0000000000000142, 151.0, 9.5, 0.5, 1.0)
        val PIN_GAP_STATUS: List<Double> = listOf(151.0, 9.0, 8.5, 6.5, 0.0, 151.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        val PIN_GAP_FEATURES: List<Double> = listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 151.0, 8.0)
        val PIN_LOW_AT_20_STATUS: List<Double> = listOf(151.0, 9.0, 8.5, 6.25, 0.0, 151.0, 75.0, 9.000000000000057, 10.000000000000071, 1.0000000000000142, 151.0, 9.5, 0.5, 1.0)
        val PIN_HEAD_39_STATUS: List<Double> = listOf(39.0, -103.0, -59.94, -13.31, 0.0, 39.0, 100.0, 8.999999999998352, 9.99999999999801, 0.9999999999997935, 151.0, 9.5, 0.5, -0.4402)
        val PIN_HEAD_39_FEATURES: List<Double> = listOf(
            0.9999999999997935, 8.999999999998352, 9.99999999999801, -0.4401836969004138, 100.0, 151.0000000000116, 9.499999999998181, 0.49999999999982947,
            0.0, 39.0, -58.7525925925926,
        )
        val PIN_RAW_39_FEATURES: List<Double> = listOf(
            0.28059348739504303, 0.7714285714286433, 1.4857142857144223, 0.516483516483519, 100.0, 110.51428571428694, 1.128571428571533, 0.3571428571428896,
            60.0, 109.91666666666667, -0.4083333333333334,
        )
    }
}
