// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.tdd

import app.aaps.plugins.aimilearning.history.BolusEntry
import app.aaps.plugins.aimilearning.history.PumpDailyTotal
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.history.between
import app.aaps.plugins.aimilearning.history.lastIndexAtOrBefore
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Instant

/** The four TDD features of a sample (F10 to F13), in U/h. */
data class TddFeatures(
    val tdd7dPerHour: Double,
    val tdd2dPerHour: Double,
    val tddDailyPerHour: Double,
    val tdd24hPerHour: Double,
)

/** A time window [startMs, endMs). */
data class DayWindow(val startMs: Long, val endMs: Long)

/**
 * The total daily dose computed from the treatments, never from the stored daily totals
 * (spec 1 section 3.5, `TDD_TRAITEMENTS`).
 */
object TreatmentTdd {

    const val STEP_MS = 5 * 60_000L
    const val MAX_UNCOVERED_FRACTION = 0.05
    const val HOUR_MS = 60 * 60_000L
    const val DAY_MS = 24 * HOUR_MS

    /** F5 (a): a recomputed day is divergent when it differs from the pump by more than 20 %. */
    const val DIVERGENCE_FRACTION = 0.20

    /**
     * Insulin given in [fromMs, toMs), in U:
     * 1. boluses NORMAL and SMB (PRIMING is not a dose),
     * 2. extended boluses, prorated by their overlap with the window (an extended bolus that runs a
     *    temporary basal is left out: the basal part counts it),
     * 3. basal in 5 minute steps aligned on the epoch: the running temporary basal at the step start
     *    (absolute, or percent of the profile basal), else the profile basal at the local hour.
     *    When no temporary basal runs but an extended bolus that runs a temporary basal does, it is
     *    read as an absolute temporary basal, the same as AAPS (`EB.toTemporaryBasal`, used by
     *    `ProcessedTbrEbDataImpl.getTempBasalsIncludingConvertedExtended` and `TddCalculatorImpl`):
     *    rate = profile basal at the start of the extended bolus + amount / duration in hours. The
     *    pump stores only the part above the basal in the extended bolus. Step 2 leaves such an
     *    extended bolus out, so it is counted once, here.
     *
     * Null when more than 5 % of the steps have no active profile: no basal is invented.
     */
    fun totalU(history: TreatmentHistory, fromMs: Long, toMs: Long, timeZone: TimeZone): Double? {
        if (toMs <= fromMs) return null

        var bolusU = 0.0
        for (bolus in history.boluses.between(fromMs, toMs - 1) { it.timestamp }) {
            if (bolus.kind == BolusEntry.Kind.NORMAL || bolus.kind == BolusEntry.Kind.SMB) bolusU += bolus.amountU
        }

        var extendedU = 0.0
        val lastStarted = history.extendedBoluses.lastIndexAtOrBefore(toMs - 1) { it.timestamp }
        for (i in 0..lastStarted) {
            val eb = history.extendedBoluses[i]
            if (eb.emulatesTempBasal || eb.durationMs <= 0L) continue
            val overlap = min(eb.timestamp + eb.durationMs, toMs) - max(eb.timestamp, fromMs)
            if (overlap > 0) extendedU += eb.amountU * overlap / eb.durationMs
        }

        var basalU = 0.0
        var steps = 0
        var uncovered = 0
        var stepStart = fromMs.floorDiv(STEP_MS) * STEP_MS
        while (stepStart < toMs) {
            steps++
            val profile = history.profileAt(stepStart)
            val profileRate = profile?.basalAt(msOfLocalDay(stepStart, timeZone))
            if (profileRate == null) uncovered++
            val tempBasal = history.tempBasalAt(stepStart)
            // AAPS converts the extended bolus only when a profile is known: no profile, no basal.
            val emulated = if (tempBasal == null && profile != null) history.emulatedTempBasalAt(stepStart) else null
            val rate = when {
                tempBasal != null && tempBasal.isAbsolute -> tempBasal.rate
                tempBasal != null                         -> (profileRate ?: 0.0) * tempBasal.rate / 100.0
                emulated != null                          ->
                    (profile?.basalAt(msOfLocalDay(emulated.timestamp, timeZone)) ?: 0.0) + emulated.rateUPerH

                else                                      -> profileRate ?: 0.0
            }
            val overlapMs = min(stepStart + STEP_MS, toMs) - max(stepStart, fromMs)
            basalU += rate * overlapMs / HOUR_MS
            stepStart += STEP_MS
        }
        if (uncovered > steps * MAX_UNCOVERED_FRACTION) return null

        return bolusU + extendedU + basalU
    }

    /**
     * F10 to F13 for a tick: 7 days / 168, 48 h / 48, the previous local calendar day / 24 and
     * 24 h / 24. All four or none: when one window is not computable, all four are null.
     */
    fun features(history: TreatmentHistory, tickMs: Long, timeZone: TimeZone): TddFeatures? {
        val tdd7d = totalU(history, tickMs - 7 * DAY_MS, tickMs, timeZone) ?: return null
        val tdd2d = totalU(history, tickMs - 2 * DAY_MS, tickMs, timeZone) ?: return null
        val day = previousLocalDay(tickMs, timeZone)
        val tddDaily = totalU(history, day.startMs, day.endMs, timeZone) ?: return null
        val tdd24h = totalU(history, tickMs - DAY_MS, tickMs, timeZone) ?: return null
        return TddFeatures(
            tdd7dPerHour = tdd7d / (7 * 24),
            tdd2dPerHour = tdd2d / 48,
            tddDailyPerHour = tddDaily / 24,
            tdd24hPerHour = tdd24h / 24,
        )
    }

    /**
     * The full local calendar day before the day of [tickMs]: from local midnight to local midnight.
     * It is 23 or 25 hours long on a daylight saving change; F12 still divides by 24 (spec 1 section 3.3).
     */
    fun previousLocalDay(tickMs: Long, timeZone: TimeZone): DayWindow {
        val today = Instant.fromEpochMilliseconds(tickMs).toLocalDateTime(timeZone).date
        val yesterday = today.minus(1, DateTimeUnit.DAY)
        return DayWindow(
            startMs = yesterday.atStartOfDayIn(timeZone).toEpochMilliseconds(),
            endMs = today.atStartOfDayIn(timeZone).toEpochMilliseconds(),
        )
    }

    /**
     * The local calendar days to check for F5 (a) on a native row: every full day that overlaps the
     * 7 day TDD window [tick - 7 d, start of the local day of the tick), oldest first. The first one
     * is the day that holds tick - 7 d, the last one is the day before the tick.
     *
     * Known limit: the day of the tick itself is never checked. It is not over when the row is
     * written, so the pump has no total for it yet.
     */
    fun localDaysOfTddWindow(tickMs: Long, timeZone: TimeZone): List<DayWindow> {
        val today = Instant.fromEpochMilliseconds(tickMs).toLocalDateTime(timeZone).date
        var date = Instant.fromEpochMilliseconds(tickMs - 7 * DAY_MS).toLocalDateTime(timeZone).date
        val days = mutableListOf<DayWindow>()
        while (date < today) {
            val next = date.plus(1, DateTimeUnit.DAY)
            days += DayWindow(
                startMs = date.atStartOfDayIn(timeZone).toEpochMilliseconds(),
                endMs = next.atStartOfDayIn(timeZone).toEpochMilliseconds(),
            )
            date = next
        }
        return days
    }

    /** F5 (a) on a native row: true when one day of [localDaysOfTddWindow] is divergent. */
    fun isTddWindowDivergent(history: TreatmentHistory, tickMs: Long, timeZone: TimeZone): Boolean =
        localDaysOfTddWindow(tickMs, timeZone).any { isDayDivergent(history, it, timeZone) }

    /**
     * F5 (a): true when the pump reported a total for [day] and the treatments give a total that
     * differs by more than 20 % (`|recalc - stored| / max(stored, 1.0) > 0.20`).
     * False when the pump has no total for that day or the recomputed total is unknown.
     *
     * The treatments are in real insulin units, the pump total is in pump units. The pump total is
     * turned into real insulin with the concentration of the day ([concentrationOfDay]) before the
     * check. A day with two concentrations (the day of an insulin change) is not checked: its pump
     * total mixes two units and cannot be turned into real insulin. Without this, every day after a
     * change to U200 looked 100 % divergent and every row of the next 7 days was left out.
     */
    fun isDayDivergent(history: TreatmentHistory, day: DayWindow, timeZone: TimeZone): Boolean {
        val stored = history.pumpDailyTotals.between(day.startMs, day.endMs - 1) { it.timestamp }.lastOrNull() ?: return false
        val concentration = concentrationOfDay(history, day) ?: return false
        val recomputed = totalU(history, day.startMs, day.endMs, timeZone) ?: return false
        return isDivergent(recomputed, stored, concentration)
    }

    /**
     * @param concentration of the insulin in the pump that day: the pump total times it is the real
     *   insulin (1.0 for U100, 2.0 for U200)
     */
    fun isDivergent(recomputedU: Double, stored: PumpDailyTotal, concentration: Double = 1.0): Boolean {
        val storedU = stored.effectiveTotalU * concentration
        return abs(recomputedU - storedU) / max(storedU, 1.0) > DIVERGENCE_FRACTION
    }

    /**
     * The one insulin concentration of the profiles active in [day], read at every 5 minute step.
     * Null when two concentrations are used that day, when one is not a positive number, or when no
     * profile is active.
     */
    fun concentrationOfDay(history: TreatmentHistory, day: DayWindow): Double? {
        var found: Double? = null
        var stepStart = day.startMs.floorDiv(STEP_MS) * STEP_MS
        while (stepStart < day.endMs) {
            val concentration = history.profileAt(stepStart)?.concentration
            if (concentration != null) {
                if (!concentration.isFinite() || concentration <= 0.0) return null
                if (found != null && found != concentration) return null
                found = concentration
            }
            stepStart += STEP_MS
        }
        return found
    }

    private fun msOfLocalDay(t: Long, timeZone: TimeZone): Long =
        Instant.fromEpochMilliseconds(t).toLocalDateTime(timeZone).time.toSecondOfDay() * 1000L
}
