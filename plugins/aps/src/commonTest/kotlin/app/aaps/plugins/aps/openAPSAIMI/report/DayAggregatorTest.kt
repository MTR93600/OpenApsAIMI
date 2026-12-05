package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.utils.glucosestats.GlucoseAccumulator
import app.aaps.core.utils.glucosestats.GlucoseBand
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Synthetic data only. Expected values are worked out by hand. */
class DayAggregatorTest {

    private val paris = TimeZone.of("Europe/Paris")
    private val day = LocalDate(2026, 6, 10)
    private val start = DayAggregator.dayBounds(day, paris).startMs
    private val tol = 1e-9

    @Test
    fun dayBounds_followTheClockChanges() {
        assertEquals(24 * 60.0, minutesOf(LocalDate(2026, 6, 10)))
        assertEquals(23 * 60.0, minutesOf(LocalDate(2026, 3, 29)))
        assertEquals(25 * 60.0, minutesOf(LocalDate(2026, 10, 25)))
    }

    @Test
    fun emptyDay_hasNoGlucoseAndNoInsulin() {
        val agg = DayAggregator.aggregate(day, paris, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), false, DayJournal.NONE, 0L)
        assertNull(GlucoseAccumulator.restore(agg.glucose).summary())
        assertEquals(0.0, agg.cgmCoverage, tol)
        assertEquals(DayInsulin(), agg.insulin)
        assertEquals(DayCarbs(), agg.carbs)
    }

    @Test
    fun fullDayOfFiveMinuteCgm_coversTheWholeDay_andUsesLocalHours() {
        // 288 readings at 100, then a reading the previous evening sets the weight of the first one.
        val readings = listOf(ReportGlucose(start - 5 * MIN, 300.0)) + List(288) { ReportGlucose(start + it * 5 * MIN, 100.0) }
        val agg = DayAggregator.aggregate(day, paris, readings, emptyList(), emptyList(), emptyList(), emptyList(), false, DayJournal.NONE, 0L)
        val summary = GlucoseAccumulator.restore(agg.glucose).summary()!!
        assertEquals(1.0, agg.cgmCoverage, tol)
        assertEquals(288, summary.readingCount)
        // The 300 of the evening before is not counted.
        assertEquals(100.0, summary.meanMgdl, tol)
        assertEquals(100.0, summary.bandPercent.getValue(GlucoseBand.IN_RANGE), tol)
        assertEquals((0..23).toList(), summary.hourly.map { it.hour })
    }

    @Test
    fun firstReadingAfterAGapAcrossMidnight_countsItsRealGap() {
        // Last reading 2 min before midnight, first of the day 1 min after: it counts 3 min, not 5.
        val readings = listOf(ReportGlucose(start - 2 * MIN, 100.0), ReportGlucose(start + 1 * MIN, 60.0))
        val agg = DayAggregator.aggregate(day, paris, readings, emptyList(), emptyList(), emptyList(), emptyList(), false, DayJournal.NONE, 0L)
        assertEquals(3.0, GlucoseAccumulator.restore(agg.glucose).minutes, tol)
    }

    @Test
    fun sensorErrors_doNotSplitAGap_andReadingsAfterTheDayAreIgnored() {
        val readings = listOf(
            ReportGlucose(start, 100.0),
            ReportGlucose(start + 1 * MIN, 38.0),
            ReportGlucose(start + 2 * MIN, Double.NaN),
            ReportGlucose(start + 3 * MIN, 100.0),
            ReportGlucose(start + 24 * 60 * MIN, 100.0)
        )
        val agg = DayAggregator.aggregate(day, paris, readings, emptyList(), emptyList(), emptyList(), emptyList(), false, DayJournal.NONE, 0L)
        // 5 (first) + 3 (gap to the previous valid reading)
        assertEquals(8.0, GlucoseAccumulator.restore(agg.glucose).minutes, tol)
    }

    @Test
    fun boluses_areSplitByKind_andSeriesAreFound() {
        val boluses = listOf(
            // a series of 3 SMBs, 5 min apart
            ReportBolus(start + 60 * MIN, 0.5, ReportBolus.Kind.SMB),
            ReportBolus(start + 65 * MIN, 0.5, ReportBolus.Kind.SMB),
            ReportBolus(start + 70 * MIN, 0.4, ReportBolus.Kind.SMB),
            // a lone SMB later
            ReportBolus(start + 200 * MIN, 0.3, ReportBolus.Kind.SMB),
            // two SMBs only: no series
            ReportBolus(start + 400 * MIN, 0.2, ReportBolus.Kind.SMB),
            ReportBolus(start + 405 * MIN, 0.2, ReportBolus.Kind.SMB),
            ReportBolus(start + 720 * MIN, 4.0, ReportBolus.Kind.USER),
            ReportBolus(start + 480 * MIN, 12.0, ReportBolus.Kind.BASAL_INSULIN),
            // outside the day, zero and not finite: ignored
            ReportBolus(start - 1, 9.0, ReportBolus.Kind.USER),
            ReportBolus(start + 800 * MIN, 0.0, ReportBolus.Kind.SMB),
            ReportBolus(start + 801 * MIN, Double.NaN, ReportBolus.Kind.SMB)
        )
        val insulin = DayAggregator.aggregate(day, paris, emptyList(), boluses, emptyList(), emptyList(), emptyList(), false, DayJournal.NONE, 0L).insulin
        assertEquals(2.1, insulin.smbUnits, 1e-9)
        assertEquals(6, insulin.smbCount)
        assertEquals(1.4, insulin.smbSeriesUnits, 1e-9)
        assertEquals(1, insulin.smbSeriesCount)
        assertEquals(4.0, insulin.userBolusUnits, tol)
        assertEquals(1, insulin.userBolusCount)
        assertEquals(12.0, insulin.basalInsulinUnits, tol)
        // long-acting insulin is not pump insulin
        assertEquals(6.1, pumpTotal(insulin), 1e-9)
    }

    @Test
    fun basalSteps_giveDeliveredAgainstProfile_zeroAndHighTemps() {
        val steps = buildList {
            // 1 h at the profile rate of 1.0 U/h
            repeat(12) { add(ReportInsulinStep(start + it * 5 * MIN, 1.0, 1.0)) }
            // 30 min zero temp
            repeat(6) { add(ReportInsulinStep(start + (60 + it * 5) * MIN, 0.0, 1.0)) }
            // 30 min at 2.5 U/h, a high temp, with an extended bolus of 1.2 U/h
            repeat(6) { add(ReportInsulinStep(start + (90 + it * 5) * MIN, 2.5, 1.0, extendedUph = 1.2)) }
            // a duplicate step and a step of the next day: ignored
            add(ReportInsulinStep(start, 1.0, 1.0))
            add(ReportInsulinStep(start + 24 * 60 * MIN, 5.0, 1.0))
        }
        val insulin = DayAggregator.aggregate(day, paris, emptyList(), emptyList(), steps, emptyList(), emptyList(), false, DayJournal.NONE, 0L).insulin
        assertEquals(1.0 + 0.0 + 1.25, insulin.basalDeliveredUnits, 1e-9)
        assertEquals(2.0, insulin.basalProfileUnits, 1e-9)
        assertEquals(0.6, insulin.extendedBolusUnits, 1e-9)
        assertEquals(120.0, insulin.basalMinutes, tol)
        assertEquals(30.0, insulin.zeroBasalMinutes, tol)
        assertEquals(30.0, insulin.highTempMinutes, tol)
    }

    @Test
    fun fakeExtendedPump_convertedExtendedIsCountedOnceAsBasal() {
        // A pump that fakes a temp basal of 3 U/h with an extended bolus: the adapter puts it into the basal rate
        // and leaves extendedUph at 0, as TddCalculatorImpl does.
        val steps = List(12) { ReportInsulinStep(start + it * 5 * MIN, basalUph = 3.0, profileBasalUph = 1.0) }
        val insulin = DayAggregator.aggregate(day, paris, emptyList(), emptyList(), steps, emptyList(), emptyList(), false, DayJournal.NONE, 0L).insulin
        assertEquals(3.0, insulin.basalDeliveredUnits, 1e-9)
        assertEquals(0.0, insulin.extendedBolusUnits, tol)
        assertEquals(3.0, pumpTotal(insulin), 1e-9)
    }

    @Test
    fun partsRebuildTheTddTotals() {
        val boluses = listOf(
            ReportBolus(start + 60 * MIN, 0.5, ReportBolus.Kind.SMB),
            ReportBolus(start + 120 * MIN, 3.0, ReportBolus.Kind.USER),
            ReportBolus(start + 180 * MIN, 10.0, ReportBolus.Kind.BASAL_INSULIN)
        )
        val steps = List(24) { ReportInsulinStep(start + it * 5 * MIN, 0.8, 1.0, extendedUph = if (it < 12) 0.6 else 0.0) }
        val insulin = DayAggregator.aggregate(day, paris, emptyList(), boluses, steps, emptyList(), emptyList(), false, DayJournal.NONE, 0L).insulin
        // TDD by hand: basal 24 steps x 0.8 U/h x 5 min = 1.6 U; bolus 0.5 + 3 + 10 + extended 12 x 0.6 x 5/60 = 0.6
        val tddBasal = 1.6
        val tddBolus = 0.5 + 3.0 + 10.0 + 0.6
        assertEquals(tddBasal, insulin.basalDeliveredUnits, 1e-9)
        assertEquals(tddBolus, insulin.smbUnits + insulin.userBolusUnits + insulin.basalInsulinUnits + insulin.extendedBolusUnits, 1e-9)
        assertEquals(tddBasal + tddBolus, pumpTotal(insulin) + insulin.basalInsulinUnits, 1e-9)
    }

    @Test
    fun highTemp_exactlyTwiceTheProfileCounts_profileZeroNever() {
        val steps = listOf(
            ReportInsulinStep(start, 0.7 * 2.0, 0.7),
            ReportInsulinStep(start + 5 * MIN, 1.39, 0.7),
            ReportInsulinStep(start + 10 * MIN, 1.0, 0.0)
        )
        val insulin = DayAggregator.aggregate(day, paris, emptyList(), emptyList(), steps, emptyList(), emptyList(), false, DayJournal.NONE, 0L).insulin
        assertEquals(5.0, insulin.highTempMinutes, tol)
    }

    @Test
    fun carbs_areSummed_withinTheDayOnly() {
        val carbs = listOf(
            ReportCarbs(start + 8 * 60 * MIN, 40.0),
            ReportCarbs(start + 12 * 60 * MIN, 60.5),
            ReportCarbs(start - MIN, 30.0),
            ReportCarbs(start + 13 * 60 * MIN, 0.0)
        )
        assertEquals(DayCarbs(grams = 100.5, entries = 2), DayAggregator.aggregate(day, paris, emptyList(), emptyList(), emptyList(), carbs, emptyList(), false, DayJournal.NONE, 0L).carbs)
    }

    @Test
    fun shortDay_coverageUsesTheRealDayLength() {
        val shortDay = LocalDate(2026, 3, 29)
        val s = DayAggregator.dayBounds(shortDay, paris).startMs
        val readings = List(23 * 12) { ReportGlucose(s + it * 5 * MIN, 120.0) }
        val agg = DayAggregator.aggregate(shortDay, paris, readings, emptyList(), emptyList(), emptyList(), emptyList(), false, DayJournal.NONE, 0L)
        assertEquals(1.0, agg.cgmCoverage, tol)
    }

    private fun minutesOf(date: LocalDate): Double {
        val bounds = DayAggregator.dayBounds(date, paris)
        return (bounds.endMs - bounds.startMs) / 60_000.0
    }

    private companion object {

        const val MIN = 60_000L
    }

    /** All pump insulin: basal, SMB, user and extended boluses. Long-acting insulin is not included. */
    private fun pumpTotal(insulin: DayInsulin): Double =
        insulin.basalDeliveredUnits + insulin.smbUnits + insulin.userBolusUnits + insulin.extendedBolusUnits
}
