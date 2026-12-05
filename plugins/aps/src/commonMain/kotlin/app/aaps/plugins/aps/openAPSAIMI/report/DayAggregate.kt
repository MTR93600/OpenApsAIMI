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
    val carbs: DayCarbs,
    val episodes: DayEpisodes,
    /** True when meal modes were part of the announcements of this day (see `ReportHighlights.of`). */
    val announcementsComplete: Boolean,
    /** Meal modes started this day. Null when the meal mode journal did not cover the day. */
    val mealModeStarts: Int?,
    /** Technical problems of the day, counted by the loop (see [ReportHealthKind]). Null when not recorded. */
    val health: Map<ReportHealthKind, Int>?,
    /** When this day was built. See [isFinal]. */
    val computedAtMs: Long,
    /** Steps, heart rate, sleep and declared contexts of the day, for the report only. Null when nothing is known. */
    val body: DayBody? = null,
    /**
     * True when a read of the body data failed while this day was built (timeout, health store error, phone locked).
     * Such a day is never final: it is built again later, so a failed read does not stay in the report for good.
     */
    val bodyReadFailed: Boolean = false,
    /**
     * What the loop recorded about the menstrual cycle and the declared conditions this day, from the Hormonitor event
     * stream. Null when nothing was recorded. Read only, for the report only.
     */
    val hormonal: DayHormonal? = null,
    /** True when the event stream could not be read while this day was built. Such a day is never final. */
    val hormonalReadFailed: Boolean = false
) {

    /** Share of the day covered by valid CGM readings, 0..1. Days below a limit are not valid days in the report. */
    val cgmCoverage: Double
        get() = (GlucoseAccumulator.restore(glucose).minutes / ((endMs - startMs) / 60_000.0)).coerceIn(0.0, 1.0)

    /**
     * A stored copy can be used as it is: the day was built [SETTLE_AFTER_MS] after its end, so late data (CGM
     * backfill, Nightscout sync) had time to arrive. A day with glucose or boluses but no basal at all was built while
     * the profile was not available (app start, settings import), so it is never final. A day whose body read failed
     * ([bodyReadFailed]) or whose event stream read failed ([hormonalReadFailed]) is not final either.
     */
    val isFinal: Boolean
        get() {
            val profileWasMissing = insulin.basalMinutes == 0.0 && (glucose.readingCount > 0 || insulin.smbCount + insulin.userBolusCount > 0)
            return computedAtMs >= endMs + SETTLE_AFTER_MS && !profileWasMissing && !bodyReadFailed && !hormonalReadFailed
        }

    companion object {

        /**
         * Changes when the meaning or the content of a stored day changes, so stored days are built again from the
         * database. Bump it also when the rules of `DayAggregator` or `EpisodeDetector` change: nothing else tells
         * the cache that its days were counted the old way.
         *
         * 3: the body block ([body]) was added. Days stored before have none, so they are built again.
         * 4: the cycle and conditions block ([hormonal]) was added.
         */
        const val SCHEMA_VERSION = 4

        /**
         * How long after its end a day can still get data: a G7 backfills up to 24 h, other sensors and Nightscout
         * after a phone or sensor gap. Longer than the data the episode detector reads after the day.
         */
        const val SETTLE_AFTER_MS = 72L * 60L * 60L * 1000L
    }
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
 * - so TDD total = [basalDeliveredUnits] + [smbUnits] + [userBolusUnits] + [extendedBolusUnits] + [basalInsulinUnits]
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
     * Part of [smbUnits] that was an AIMI meal prebolus (meal modes, FCL, the prebolus retry, the meal advisor),
     * from the bolus intent journal. Null when that journal did not cover the day.
     */
    val prebolusUnits: Double? = null,
    val prebolusCount: Int? = null,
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
)

/**
 * Carbs of one day. The input is the expanded carbs list (as for the TDD), so extended carbs come in pieces and
 * [entries] counts the pieces, not what the user typed.
 */
data class DayCarbs(
    val grams: Double = 0.0,
    val entries: Int = 0
)
