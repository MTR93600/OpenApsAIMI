package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.utils.glucosestats.GlucoseAccumulator
import app.aaps.core.utils.glucosestats.GlucoseAccumulatorState
import kotlinx.datetime.LocalDate

/**
 * Everything the AIMI report needs from one local day, in a form that can be stored and added up.
 *
 * A report over a period merges the days of that period. So a 3-month report reads about 90 of these instead of all
 * glucose values, boluses and basal steps again.
 */
data class DayAggregate(
    val date: LocalDate,
    /** Start of the local day, in ms. */
    val startMs: Long,
    /** Start of the next local day, in ms. A day is 23 or 25 hours long when the clock changes. */
    val endMs: Long,
    val glucose: GlucoseAccumulatorState,
    val insulin: DayInsulin,
    val carbs: DayCarbs
) {

    /** Share of the day covered by valid CGM readings, 0..1. Days below a limit are not valid days in the report. */
    internal val cgmCoverage: Double
        get() = (GlucoseAccumulator.restore(glucose).minutes / ((endMs - startMs) / 60_000.0)).coerceIn(0.0, 1.0)
}

/**
 * Insulin of one day, in units.
 *
 * Boluses are split by what the database knows. A bolus the loop gave is stored as SMB, and this includes the
 * AIMI meal prebolus, which goes through the same path. So [smbUnits] is "given by the loop", not "small
 * corrections only". [userBolusUnits] are boluses the user gave, for a meal or a correction. Do not call them meal
 * boluses in the report.
 *
 * Link with the TDD of AAPS (`TddCalculatorImpl`) over the same day:
 * - TDD basal = [basalDeliveredUnits]
 * - TDD bolus = [smbUnits] + [userBolusUnits] + [basalInsulinUnits] + [extendedBolusUnits]
 * - so TDD total = [pumpTotalUnits] + [basalInsulinUnits]
 */
data class DayInsulin(
    val smbUnits: Double = 0.0,
    val smbCount: Int = 0,
    /**
     * SMBs that came as a series: at least [DayAggregator.SERIES_MIN_COUNT] SMBs, each within
     * [DayAggregator.SERIES_MAX_GAP_MS] of the one before. This shows how much of the loop insulin came in a row of
     * cycles. It is NOT a sign of stacking: the AIMI prebolus and the normal SMB of each 5-minute cycle during a rise
     * also make series. A series that crosses midnight is cut there, so it may count on neither day.
     */
    val smbSeriesUnits: Double = 0.0,
    val smbSeriesCount: Int = 0,
    val userBolusUnits: Double = 0.0,
    val userBolusCount: Int = 0,
    /**
     * Insulin of a bolus marked as basal insulin (`BS.isBasalInsulin`, e.g. a long-acting injection). Kept apart: it is
     * neither a pump bolus nor pump basal.
     */
    val basalInsulinUnits: Double = 0.0,
    /** Insulin of real extended boluses. 0 on pumps that fake temporary basals with extended boluses. */
    val extendedBolusUnits: Double = 0.0,
    /**
     * Basal the pump gave: the temporary basal when one runs, else the profile rate. On pumps that fake temporary
     * basals with extended boluses, this includes those extended boluses.
     */
    val basalDeliveredUnits: Double = 0.0,
    /** Basal the profile asks for over the same minutes. */
    val basalProfileUnits: Double = 0.0,
    /** Minutes with a known profile, so with a basal value. */
    val basalMinutes: Double = 0.0,
    /** Minutes when the pump gave no basal (zero temp or suspend). */
    val zeroBasalMinutes: Double = 0.0,
    /**
     * Minutes when the pump gave at least [DayAggregator.HIGH_TEMP_RATIO] times the profile basal (exactly 2× counts).
     * Minutes with a profile rate of 0 never count here.
     */
    val highTempMinutes: Double = 0.0
) {

    /** All pump insulin: basal, SMB, user and extended boluses. Long-acting insulin is not included. */
    val pumpTotalUnits: Double get() = basalDeliveredUnits + smbUnits + userBolusUnits + extendedBolusUnits
}

/**
 * Carbs of one day. The input is the expanded carbs list (as for the TDD), so extended carbs come in pieces and
 * [entries] counts the pieces, not what the user typed.
 */
data class DayCarbs(
    val grams: Double = 0.0,
    val entries: Int = 0
)
