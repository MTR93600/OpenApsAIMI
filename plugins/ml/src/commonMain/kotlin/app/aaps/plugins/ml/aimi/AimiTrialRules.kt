// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.aimi

import app.aaps.plugins.aimilearning.history.GlucoseEntry

/**
 * The automatic stops of the AIMI direct trial (spec 7 D7-19). Pure, no I/O, never throws.
 *
 * The thresholds are software safety limits the author chose for their own use, not medical advice.
 */
object AimiTrialRules {

    /** (a) A reading under this ends the trial when the model added insulin in the [ADDED_WINDOW_MS] before. */
    const val LOW_STOP_MGDL = 54.0

    /** (a) The window before the low in which an added dose counts. */
    const val ADDED_WINDOW_MS = 60 * 60_000L

    /** (a) A difference above this, in U, is "the model added insulin" (rounding noise is not). */
    const val ADDED_MIN_U = 0.01

    /** (b) Time below 70 over the last 24 h may be at most this many points above the 14-day mean. */
    const val BELOW_MARGIN_POINTS = 2.0

    /** (c) Time in range of the current day may be at most this many points under the 14-day mean. */
    const val RANGE_MARGIN_POINTS = 5.0

    /** The range of "time in range" and "time below", the usual 70-180 mg/dL. */
    const val RANGE_LOW_MGDL = 70.0
    const val RANGE_HIGH_MGDL = 180.0

    /** The mean taken when the trial starts covers this many days before it. */
    const val BASELINE_DAYS = 14

    /** Fewer readings than this over the 14 days (about a third of 14 days of 5-minute readings): no trial. */
    const val MIN_BASELINE_READINGS = 1300

    /**
     * (b) and (c) judge only the time since the trial started, and only once that time is at least this
     * long. A share of a day is not a fair verdict on one hour, and the hours before the trial say nothing
     * about the model (a bad morning before "Use now" must not stop it).
     */
    const val MIN_JUDGED_MS = 4 * 60 * 60_000L

    /** At least this share of the judged time must be covered by readings (a sensor gap is not judged). */
    const val MIN_COVERAGE = 0.6

    /** A gap between two readings longer than this is a hole, not covered time. Works for 1- and 5-minute sensors. */
    const val MAX_GAP_MS = 15 * 60_000L

    /** The 14-day means taken when the trial starts. */
    data class Baseline(val timeInRangePct: Double, val timeBelowPct: Double, val readings: Int) {

        /** `<tir>;<tbr>;<readings>`, the stored form. */
        fun encode(): String = "$timeInRangePct;$timeBelowPct;$readings"

        companion object {

            fun decode(text: String): Baseline? {
                val parts = text.split(';')
                if (parts.size != 3) return null
                val tir = parts[0].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
                val tbr = parts[1].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
                val n = parts[2].toIntOrNull() ?: return null
                return Baseline(tir, tbr, n)
            }
        }
    }

    /** Why the trial stopped. [code] is stored; the screen and the notification say it in words. */
    sealed interface Stop {

        val code: String

        /** (a) [bgMgdl] under [LOW_STOP_MGDL] after the model added insulin. */
        data class Low(val bgMgdl: Double) : Stop {

            override val code get() = CODE_LOW
        }

        /** (b) Time below 70 over 24 h is [pct], more than [BELOW_MARGIN_POINTS] above [baselinePct]. */
        data class Below(val pct: Double, val baselinePct: Double) : Stop {

            override val code get() = CODE_BELOW
        }

        /** (c) Time in range today is [pct], more than [RANGE_MARGIN_POINTS] under [baselinePct]. */
        data class Range(val pct: Double, val baselinePct: Double) : Stop {

            override val code get() = CODE_RANGE
        }
    }

    const val CODE_LOW = "LOW"
    const val CODE_BELOW = "BELOW"
    const val CODE_RANGE = "RANGE"

    /** The 14-day means, or null when there are fewer than [MIN_BASELINE_READINGS] readings. */
    fun baseline(readings: List<GlucoseEntry>): Baseline? {
        val values = readings.map { it.valueMgdl }.filter { it.isFinite() && it > 0.0 }
        if (values.size < MIN_BASELINE_READINGS) return null
        return Baseline(timeInRangePct(values), timeBelowPct(values), values.size)
    }

    /** Percent of [values] in [RANGE_LOW_MGDL]..[RANGE_HIGH_MGDL]. 0 with no value. */
    fun timeInRangePct(values: List<Double>): Double =
        if (values.isEmpty()) 0.0 else 100.0 * values.count { it >= RANGE_LOW_MGDL && it <= RANGE_HIGH_MGDL } / values.size

    /** Percent of [values] under [RANGE_LOW_MGDL]. 0 with no value. */
    fun timeBelowPct(values: List<Double>): Double =
        if (values.isEmpty()) 0.0 else 100.0 * values.count { it < RANGE_LOW_MGDL } / values.size

    /**
     * (a), on the tick: [bgMgdl] is under [LOW_STOP_MGDL] and one of [added] (tick time to "trial dose
     * minus reference", in U) in the [ADDED_WINDOW_MS] before [nowMs] is above [ADDED_MIN_U].
     */
    fun lowStop(bgMgdl: Double, added: List<Pair<Long, Double>>, nowMs: Long): Stop.Low? {
        if (!bgMgdl.isFinite() || bgMgdl >= LOW_STOP_MGDL) return null
        val gave = added.any { (ms, u) -> ms in (nowMs - ADDED_WINDOW_MS)..nowMs && u.isFinite() && u > ADDED_MIN_U }
        return if (gave) Stop.Low(bgMgdl) else null
    }

    /**
     * (b) then (c), off the tick. [readings] are those of the last 24 hours. Only the readings since
     * [trialStartMs] count: (b) looks from max(start, 24 h ago), (c) from max(start, [midnightMs]).
     * A window shorter than [MIN_JUDGED_MS] or covered less than [MIN_COVERAGE] is not judged.
     */
    fun outcomeStop(baseline: Baseline, readings: List<GlucoseEntry>, trialStartMs: Long, midnightMs: Long, nowMs: Long): Stop? {
        judged(readings, maxOf(trialStartMs, nowMs - DAY_MS), nowMs)?.let { values ->
            val below = timeBelowPct(values)
            if (below > baseline.timeBelowPct + BELOW_MARGIN_POINTS) return Stop.Below(below, baseline.timeBelowPct)
        }
        judged(readings, maxOf(trialStartMs, midnightMs), nowMs)?.let { values ->
            val inRange = timeInRangePct(values)
            if (inRange < baseline.timeInRangePct - RANGE_MARGIN_POINTS) return Stop.Range(inRange, baseline.timeInRangePct)
        }
        return null
    }

    /** The values in [fromMs]..[nowMs], or null when that window is too short or not covered enough. */
    internal fun judged(readings: List<GlucoseEntry>, fromMs: Long, nowMs: Long): List<Double>? {
        val spanMs = nowMs - fromMs
        if (spanMs < MIN_JUDGED_MS) return null
        val inWindow = readings
            .filter { it.timestamp in fromMs..nowMs && it.valueMgdl.isFinite() && it.valueMgdl > 0.0 }
            .sortedBy { it.timestamp }
        if (inWindow.size < 2) return null
        var coveredMs = 0L
        for (i in 1 until inWindow.size) {
            val gap = inWindow[i].timestamp - inWindow[i - 1].timestamp
            if (gap in 1..MAX_GAP_MS) coveredMs += gap
        }
        if (coveredMs < MIN_COVERAGE * spanMs) return null
        return inWindow.map { it.valueMgdl }
    }

    private const val DAY_MS = 24 * 60 * 60_000L
}
