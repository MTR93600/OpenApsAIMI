package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.utils.glucosestats.GlucoseAccumulator
import app.aaps.core.utils.glucosestats.readingMinutes
import kotlin.time.Instant
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

/** One CGM reading. */
data class ReportGlucose(val timeMs: Long, val valueMgdl: Double)

/**
 * One bolus. Priming is not a dose and must not be passed in.
 *
 * @param prebolus an SMB that the bolus intent journal names as an AIMI meal prebolus
 */
data class ReportBolus(val timeMs: Long, val units: Double, val kind: Kind, val prebolus: Boolean = false) {

    enum class Kind {

        /** `BS.Type.SMB`: given by the loop (SMB, and the AIMI prebolus that uses the same path). */
        SMB,

        /** `BS.Type.NORMAL` that is not basal insulin: given by the user. */
        USER,

        /** Any bolus with `BS.isBasalInsulin == true`, whatever its type. */
        BASAL_INSULIN
    }
}

/**
 * The pump state over one 5-minute step, as the TDD calculator sees it.
 *
 * @param basalUph basal the pump gives (the temporary basal when one runs, else the profile rate), in U/h. On pumps
 * that fake temporary basals with extended boluses, the converted extended bolus is part of this rate.
 * @param profileBasalUph basal of the profile at that time, in U/h
 * @param extendedUph rate of a running real extended bolus, in U/h, 0 when none. MUST be 0 on pumps that fake
 * temporary basals with extended boluses, because [basalUph] already holds that insulin (as `TddCalculatorImpl`
 * does). Otherwise it is counted twice.
 */
data class ReportInsulinStep(val startMs: Long, val basalUph: Double, val profileBasalUph: Double, val extendedUph: Double = 0.0)

/** One carb entry from the expanded list (extended carbs in pieces). */
data class ReportCarbs(val timeMs: Long, val grams: Double)

/**
 * What the report journals say about one day.
 *
 * @param intentKnown the bolus intent journal covers the day, so [ReportBolus.prebolus] is known
 * @param mealModeStarts meal modes started in the day, null when the journal did not cover it
 * @param health technical problems counted in the day, null when not recorded
 */
data class DayJournal(val intentKnown: Boolean, val mealModeStarts: Int?, val health: Map<ReportHealthKind, Int>?) {

    companion object {

        /** A day before the journals existed. */
        val NONE = DayJournal(intentKnown = false, mealModeStarts = null, health = null)
    }
}

/** Start and end of one local day, in ms. The end is the next midnight. */
internal data class DayBounds(val startMs: Long, val endMs: Long)

/**
 * Builds the [DayAggregate] of one local day from plain lists. It reads no database and no clock, so it gives the same
 * answer on every platform and in tests.
 */
object DayAggregator {

    /** At least this many SMBs, each within [SERIES_MAX_GAP_MS] of the one before, make a series. */
    const val SERIES_MIN_COUNT = 3

    /** Longest gap between two SMBs of one series: two loop cycles. */
    const val SERIES_MAX_GAP_MS = 10L * 60_000L

    /** A temporary basal this many times the profile basal counts as a high temp. */
    const val HIGH_TEMP_RATIO = 2.0

    internal fun dayBounds(date: LocalDate, zone: TimeZone): DayBounds = DayBounds(
        startMs = date.atStartOfDayIn(zone).toEpochMilliseconds(),
        endMs = date.plus(DatePeriod(days = 1)).atStartOfDayIn(zone).toEpochMilliseconds()
    )

    /**
     * @param glucose readings from `EpisodeDetector.LOOKBACK_MS` before the day to `EpisodeDetector.LOOKAHEAD_MS` after
     * it. Only readings inside the day are counted in the glucose statistics; the last one before midnight sets the
     * weight of the first reading of the day (see [readingMinutes]), the others feed the episode detector.
     * @param boluses, steps, carbs any order; items outside the day are ignored
     * @param announcements carbs, user boluses and meal modes over the same span as [glucose]
     * @param announcementsComplete true when meal modes are part of [announcements]
     * @param journal what the report journals know about the day
     * @param nowMs when this is built, stored to know whether the day is final
     * @param body what [ReportBodySource] read for the day, or null when there is no source
     * @param hormonal what [ReportHormonalSource] read for the day, or null when there is no source
     */
    fun aggregate(
        date: LocalDate,
        zone: TimeZone,
        glucose: List<ReportGlucose>,
        boluses: List<ReportBolus>,
        steps: List<ReportInsulinStep>,
        carbs: List<ReportCarbs>,
        announcements: List<ReportAnnouncement>,
        announcementsComplete: Boolean,
        journal: DayJournal,
        nowMs: Long,
        body: ReportBodyDay? = null,
        hormonal: ReportHormonalDay? = null
    ): DayAggregate {
        val bounds = dayBounds(date, zone)
        return DayAggregate(
            date = date,
            startMs = bounds.startMs,
            endMs = bounds.endMs,
            glucose = glucoseOf(glucose, bounds, zone),
            insulin = insulinOf(boluses, steps, bounds, journal.intentKnown),
            carbs = carbsOf(carbs, bounds),
            episodes = EpisodeDetector.detect(bounds.startMs, bounds.endMs, zone, glucose, announcements),
            announcementsComplete = announcementsComplete,
            mealModeStarts = journal.mealModeStarts,
            health = journal.health,
            computedAtMs = nowMs,
            body = DayBodyAggregator.of(body, glucose),
            bodyReadFailed = body?.readFailed == true,
            hormonal = hormonal?.hormonal,
            hormonalReadFailed = hormonal?.readFailed == true
        )
    }

    private fun glucoseOf(readings: List<ReportGlucose>, bounds: DayBounds, zone: TimeZone) =
        GlucoseAccumulator().also { acc ->
            // Same filter as the Stats screen: errors out before the weights, so a sensor error does not split a gap.
            val valid = readings
                .filter { it.timeMs < bounds.endMs && it.valueMgdl.isFinite() && it.valueMgdl >= GlucoseAccumulator.MIN_VALID_MGDL }
                .sortedBy { it.timeMs }
            val minutes = readingMinutes(LongArray(valid.size) { valid[it].timeMs })
            valid.forEachIndexed { i, reading ->
                if (reading.timeMs < bounds.startMs) return@forEachIndexed
                val hour = Instant.fromEpochMilliseconds(reading.timeMs).toLocalDateTime(zone).hour
                acc.add(reading.valueMgdl, minutes[i], hour)
            }
        }.snapshot()

    private fun insulinOf(boluses: List<ReportBolus>, steps: List<ReportInsulinStep>, bounds: DayBounds, intentKnown: Boolean): DayInsulin {
        val inDay = boluses.filter { it.timeMs in bounds.startMs until bounds.endMs && it.units.isFinite() && it.units > 0.0 }
        val smbs = inDay.filter { it.kind == ReportBolus.Kind.SMB }.sortedBy { it.timeMs }
        val user = inDay.filter { it.kind == ReportBolus.Kind.USER }
        val series = seriesOf(smbs)

        var delivered = 0.0
        var profile = 0.0
        var extended = 0.0
        var minutes = 0.0
        var zero = 0.0
        var high = 0.0
        steps.filter { it.startMs in bounds.startMs until bounds.endMs }.distinctBy { it.startMs }.forEach { step ->
            delivered += step.basalUph * STEP_HOURS
            profile += step.profileBasalUph * STEP_HOURS
            extended += step.extendedUph * STEP_HOURS
            minutes += STEP_MINUTES
            if (step.basalUph <= ZERO_RATE_UPH) zero += STEP_MINUTES
            else if (step.profileBasalUph > 0.0 && step.basalUph >= step.profileBasalUph * HIGH_TEMP_RATIO - RATE_EPSILON_UPH) high += STEP_MINUTES
        }

        return DayInsulin(
            smbUnits = smbs.sumOf { it.units },
            smbCount = smbs.size,
            smbSeriesUnits = series.sumOf { one -> one.sumOf { it.units } },
            smbSeriesCount = series.size,
            userBolusUnits = user.sumOf { it.units },
            userBolusCount = user.size,
            prebolusUnits = if (intentKnown) smbs.filter { it.prebolus }.sumOf { it.units } else null,
            prebolusCount = if (intentKnown) smbs.count { it.prebolus } else null,
            basalInsulinUnits = inDay.filter { it.kind == ReportBolus.Kind.BASAL_INSULIN }.sumOf { it.units },
            extendedBolusUnits = extended,
            basalDeliveredUnits = delivered,
            basalProfileUnits = profile,
            basalMinutes = minutes,
            zeroBasalMinutes = zero,
            highTempMinutes = high
        )
    }

    private fun seriesOf(sortedSmbs: List<ReportBolus>): List<List<ReportBolus>> {
        val all = mutableListOf<List<ReportBolus>>()
        var current = mutableListOf<ReportBolus>()
        for (smb in sortedSmbs) {
            if (current.isNotEmpty() && smb.timeMs - current.last().timeMs > SERIES_MAX_GAP_MS) {
                if (current.size >= SERIES_MIN_COUNT) all += current
                current = mutableListOf()
            }
            current += smb
        }
        if (current.size >= SERIES_MIN_COUNT) all += current
        return all
    }

    private fun carbsOf(carbs: List<ReportCarbs>, bounds: DayBounds): DayCarbs {
        val inDay = carbs.filter { it.timeMs in bounds.startMs until bounds.endMs && it.grams.isFinite() && it.grams > 0.0 }
        return DayCarbs(grams = inDay.sumOf { it.grams }, entries = inDay.size)
    }

    /** Length of one [ReportInsulinStep], as in `TddCalculatorImpl`. */
    private const val STEP_MINUTES = 5.0
    private const val STEP_HOURS = STEP_MINUTES / 60.0

    /** A rate at or below this is no basal. Pumps report 0.0, this only absorbs rounding. */
    private const val ZERO_RATE_UPH = 0.001

    /** So that a rate of exactly 2× the profile counts as high, whatever the rounding. */
    private const val RATE_EPSILON_UPH = 1e-9
}
