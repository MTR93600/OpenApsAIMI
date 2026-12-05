package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.utils.glucosestats.GlucoseAccumulator
import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.plugins.aps.openAPSAIMI.physio.thyroid.ThyroidStatus as ThyroidModuleStatus
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CyclePhase
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CycleTrackingMode
import app.aaps.plugins.aps.openAPSAIMI.wcycle.ThyroidStatus
import app.aaps.plugins.aps.openAPSAIMI.wcycle.VerneuilStatus
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleEstimator
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCyclePreferences
import kotlin.math.abs
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/**
 * The settings of the menstrual cycle and of the declared conditions, read once when a report is built. Read only: the
 * report never writes a setting.
 *
 * @property estimatePhase the phase the CURRENT settings give for a day (`WCycleEstimator.estimate`), or null when they
 *   give none. It is a guess from the calendar: when the start day or the mode changed, it rewrites the past. So it is
 *   only used to say how many days have no recorded phase, never in the numbers per phase.
 */
data class ReportConditionsNow(
    val wcycleEnabled: Boolean = false,
    val trackingMode: CycleTrackingMode = CycleTrackingMode.FIXED_28,
    val verneuil: VerneuilStatus = VerneuilStatus.NONE,
    val wcycleThyroid: ThyroidStatus = ThyroidStatus.EUTHYROID,
    val thyroidModuleEnabled: Boolean = false,
    val endometriosisEnabled: Boolean = false,
    val estimatePhase: ((LocalDate) -> CyclePhase?)? = null
) {

    /** True when a condition is set now: hidradenitis, a thyroid status, the thyroid module or endometriosis. */
    val conditionDeclared: Boolean
        get() = verneuil != VerneuilStatus.NONE || wcycleThyroid != ThyroidStatus.EUTHYROID || thyroidModuleEnabled || endometriosisEnabled

    companion object {

        val NONE = ReportConditionsNow()

        /** Reads the settings. Nothing is written. */
        fun read(preferences: Preferences): ReportConditionsNow {
            val wcycle = WCyclePreferences(preferences)
            val enabled = wcycle.enabled()
            val mode = wcycle.trackingMode()
            val estimator = WCycleEstimator(wcycle)
            // Menopause has no phase, and with a LARC the estimator always says luteal: neither is a cycle.
            val givesPhases = enabled && mode != CycleTrackingMode.MENOPAUSE && mode != CycleTrackingMode.NO_MENSES_LARC
            return ReportConditionsNow(
                wcycleEnabled = enabled,
                trackingMode = mode,
                verneuil = wcycle.verneuil(),
                wcycleThyroid = wcycle.thyroid(),
                thyroidModuleEnabled = preferences.get(BooleanKey.OApsAIMIThyroidEnabled),
                endometriosisEnabled = preferences.get(BooleanKey.AimiEndometriosisEnable),
                estimatePhase = if (givesPhases) { date -> estimator.estimate(date).second.takeIf { it != CyclePhase.UNKNOWN } } else null
            )
        }
    }
}

/**
 * Glucose, insulin and body numbers over a group of days (one cycle phase, one condition status). Each number is null
 * when it rests on fewer than [ReportConditionFacts.MIN_DAYS] days.
 *
 * @property days days of the group
 * @property validDays of those, the days with enough CGM data ([ReportEngine.VALID_DAY_MIN_CGM])
 * @property inRangePercent time in range over the valid days
 * @property meanMgdl mean glucose over the valid days
 * @property hyposPerDay hypos per valid day
 * @property insulin insulin per day over the days with a known basal, as in the rest of the report
 * @property stepsDays days with step data
 * @property stepsPerDay mean steps over those days
 * @property sleepNights nights with sleep data
 * @property sleepMinutes mean minutes asleep over those nights
 */
data class ReportGroupStats(
    val days: Int,
    val validDays: Int,
    val inRangePercent: Double?,
    val meanMgdl: Double?,
    val hyposPerDay: Double?,
    val insulin: ReportInsulin?,
    val stepsDays: Int,
    val stepsPerDay: Double?,
    val sleepNights: Int,
    val sleepMinutes: Double?
) {

    /** True when the glucose numbers rest on enough valid days. */
    val enough: Boolean get() = validDays >= ReportConditionFacts.MIN_DAYS
}

/**
 * One phase of the cycle.
 *
 * @property estimatedDays days of the period with no recorded phase that the current settings put in this phase. Not
 *   counted in [stats].
 * @property isfMult mean of the daily median ISF multiplier WCycle really used, or null when not recorded
 * @property basalMult mean of the daily median basal multiplier of WCycle. It is the intent of WCycle, not the value the
 *   endocrine governor finally gave the pump.
 * @property adjustedShare share of the ticks where WCycle changed the ISF or the basal, 0..1
 */
data class ReportCyclePhase(
    val phase: CyclePhase,
    val stats: ReportGroupStats,
    val estimatedDays: Int,
    val isfMult: Double?,
    val basalMult: Double?,
    val adjustedShare: Double?
)

/**
 * One cycle of the period, for the comparison of the same phase from one cycle to the next. No date: cycles are
 * numbered in the order of the period.
 *
 * @property inRangePercent time in range of each phase in this cycle, null when the phase has fewer than
 *   [ReportConditionFacts.MIN_DAYS] valid days in it
 */
data class ReportCycleRow(val number: Int, val inRangePercent: Map<CyclePhase, Double?>)

/**
 * The "Woman cycle" section. Only what the loop recorded counts: the phase of a day comes from the event stream (see
 * [DayHormonal.phase]), never from a guess.
 *
 * @property recordedDays days of the period with a recorded phase
 * @property mixedDays days with ticks of a known phase but no phase for the day (mixed, or less than 12 hours recorded)
 * @property estimatedDays days with no record that the current settings put in a phase
 * @property phases the four phases, in the order of the cycle
 * @property cycles one row per cycle of the period, empty unless at least [ReportConditionFacts.MIN_CYCLES] cycles have data
 * @property trackingModeNow the tracking mode set now, or null when WCycle is off now
 */
data class ReportCycle(
    val recordedDays: Int,
    val mixedDays: Int,
    val estimatedDays: Int,
    val phases: List<ReportCyclePhase>,
    val cycles: List<ReportCycleRow>,
    val trackingModeNow: CycleTrackingMode?
)

/** One status of a condition and its numbers. */
data class ReportStatusGroup<T>(val status: T, val stats: ReportGroupStats)

/**
 * Days with a declared illness against the other days. Only days whose contexts could be read count.
 *
 * @property daysRead days whose contexts could be read
 */
data class ReportIllness(val daysRead: Int, val illness: ReportGroupStats, val other: ReportGroupStats)

/** What is set now, for the line "declared now". */
data class ReportDeclaredConditions(
    val verneuil: VerneuilStatus,
    val wcycleThyroid: ThyroidStatus,
    val thyroidModule: Boolean,
    val endometriosis: Boolean
)

/**
 * The "Inflammatory and other conditions" section.
 *
 * @property inflammation one group per recorded hidradenitis status of a day, in the order of the statuses. Empty
 *   when hidradenitis is not set now and was not recorded.
 * @property inflammationMixedDays days with ticks of hidradenitis but no status for the day
 * @property thyroid one group per recorded thyroid module status of a day. Empty when the module is off now and no
 *   tick recorded it.
 * @property illness declared illness, or null when no day of the period had its contexts read
 */
data class ReportConditions(
    val declared: ReportDeclaredConditions,
    val showInflammation: Boolean,
    val inflammation: List<ReportStatusGroup<VerneuilStatus>>,
    val inflammationMixedDays: Int,
    val showThyroid: Boolean,
    val thyroid: List<ReportStatusGroup<ThyroidModuleStatus>>,
    val illness: ReportIllness?
)

/** Builds [ReportCycle] and [ReportConditions] from stored days. Pure: no database, no clock, no setting is written. */
object ReportConditionFacts {

    /** A phase or a status needs this many valid days before its numbers are shown. */
    const val MIN_DAYS = 3

    /** The cycles are compared only when the period has this many cycles with data. */
    const val MIN_CYCLES = 2

    /** More days than this between two recorded phases start a new cycle (see [cycles]). */
    const val MAX_CYCLE_GAP_DAYS = 10

    /** A day counts as a day with a declared illness from this many declared minutes on. */
    const val ILLNESS_DAY_MIN_MINUTES = 60

    /** The phases in the order of the cycle, as WCycle names them. */
    val PHASES: List<CyclePhase> = listOf(CyclePhase.MENSTRUATION, CyclePhase.FOLLICULAR, CyclePhase.OVULATION, CyclePhase.LUTEAL)

    /**
     * The cycle section, or null when WCycle is off now and no day of the period recorded a phase: then the cycle is not
     * used and the section is not shown at all.
     */
    fun cycle(dates: List<LocalDate>, days: List<DayAggregate>, now: ReportConditionsNow): ReportCycle? {
        val inPeriod = days.filter { it.date in dates }
        if (!now.wcycleEnabled && inPeriod.none { it.hormonal?.usesCycle == true }) return null
        val byDate = inPeriod.associateBy { it.date }
        val recorded = inPeriod.filter { it.hormonal?.phase != null }
        // Only a day with no record at all gets an estimate. A recorded day with no phase (WCycle off, a mixed day, LARC)
        // keeps what the loop recorded: a guess must not contradict it.
        val estimated = dates.filter { byDate[it]?.hormonal == null }.mapNotNull { date -> now.estimatePhase?.invoke(date) }
        val phases = PHASES.map { phase ->
            val ofPhase = recorded.filter { it.hormonal?.phase == phase }
            val hormonal = ofPhase.mapNotNull { it.hormonal }
            ReportCyclePhase(
                phase = phase,
                stats = stats(ofPhase),
                estimatedDays = estimated.count { it == phase },
                isfMult = hormonal.mapNotNull { it.isfMultMedian }.takeIf { it.isNotEmpty() }?.average(),
                basalMult = hormonal.mapNotNull { it.basalMultMedian }.takeIf { it.isNotEmpty() }?.average(),
                adjustedShare = hormonal.sumOf { it.multTicks }.takeIf { it > 0 }?.let { n -> hormonal.sumOf { it.adjustedTicks }.toDouble() / n }
            )
        }
        return ReportCycle(
            recordedDays = recorded.size,
            mixedDays = inPeriod.count { it.hormonal?.usesCycle == true && it.hormonal.phase == null },
            estimatedDays = estimated.size,
            phases = phases,
            cycles = cycles(recorded.sortedBy { it.date }),
            trackingModeNow = now.trackingMode.takeIf { now.wcycleEnabled }
        )
    }

    /**
     * Splits the recorded days (oldest first) into cycles. A new cycle starts on a menstruation day that follows a day of
     * another phase. It also starts when the phase goes back in the order of the cycle (luteal, then follicular) or after
     * more than [MAX_CYCLE_GAP_DAYS] days with no recorded phase: the menstruation of that cycle was not recorded, and
     * two cycles must not be merged into one. Days before the first menstruation are the first, partial cycle. Rows with
     * no phase of enough data are left out, and the list is empty under [MIN_CYCLES] rows.
     */
    internal fun cycles(recorded: List<DayAggregate>): List<ReportCycleRow> {
        val groups = mutableListOf<MutableList<DayAggregate>>()
        var previous: CyclePhase? = null
        var previousDate: LocalDate? = null
        recorded.forEach { day ->
            val phase = day.hormonal?.phase ?: return@forEach
            val last = previous
            val lastDate = previousDate
            val newCycle = groups.isEmpty() || last == null || lastDate == null ||
                (phase == CyclePhase.MENSTRUATION && last != CyclePhase.MENSTRUATION) ||
                PHASES.indexOf(phase) < PHASES.indexOf(last) ||
                lastDate.daysUntil(day.date) > MAX_CYCLE_GAP_DAYS
            if (newCycle) groups += mutableListOf<DayAggregate>()
            groups.last() += day
            previous = phase
            previousDate = day.date
        }
        val rows = groups.map { cycle ->
            PHASES.associateWith { phase -> stats(cycle.filter { it.hormonal?.phase == phase }).inRangePercent }
        }.filter { row -> row.values.any { it != null } }
        if (rows.size < MIN_CYCLES) return emptyList()
        return rows.mapIndexed { i, row -> ReportCycleRow(i + 1, row) }
    }

    /**
     * The conditions section, or null when no condition is set now and none was recorded in the period: then the section
     * is not shown at all.
     */
    fun conditions(dates: List<LocalDate>, days: List<DayAggregate>, now: ReportConditionsNow): ReportConditions? {
        val inPeriod = days.filter { it.date in dates }
        val recordedInflammation = inPeriod.any { it.hormonal?.hasInflammation == true }
        val recordedThyroid = inPeriod.any { it.hormonal?.hasThyroid == true }
        if (!now.conditionDeclared && !recordedInflammation && !recordedThyroid) return null
        val showInflammation = now.verneuil != VerneuilStatus.NONE || recordedInflammation
        val showThyroid = now.thyroidModuleEnabled || recordedThyroid
        return ReportConditions(
            declared = ReportDeclaredConditions(now.verneuil, now.wcycleThyroid, now.thyroidModuleEnabled, now.endometriosisEnabled),
            showInflammation = showInflammation,
            inflammation = if (showInflammation) groups(inPeriod, VerneuilStatus.entries) { it.inflammation } else emptyList(),
            inflammationMixedDays = inPeriod.count { day ->
                val h = day.hormonal
                h != null && h.inflammationTicks.isNotEmpty() && h.inflammation == null
            },
            showThyroid = showThyroid,
            thyroid = if (showThyroid) groups(inPeriod, ThyroidModuleStatus.entries) { it.thyroid } else emptyList(),
            illness = illness(inPeriod)
        )
    }

    private fun <T> groups(days: List<DayAggregate>, statuses: List<T>, statusOf: (DayHormonal) -> T?): List<ReportStatusGroup<T>> =
        statuses.mapNotNull { status ->
            val ofStatus = days.filter { day -> day.hormonal?.let(statusOf) == status }
            if (ofStatus.isEmpty()) null else ReportStatusGroup(status, stats(ofStatus))
        }

    private fun illness(days: List<DayAggregate>): ReportIllness? {
        val read = days.filter { it.body?.contextMinutes != null }
        if (read.isEmpty()) return null
        val (ill, other) = read.partition { (it.body?.contextMinutes?.get(ReportContextKind.ILLNESS) ?: 0) >= ILLNESS_DAY_MIN_MINUTES }
        return ReportIllness(read.size, stats(ill), stats(other))
    }

    /** The numbers of a group of days, each null under [MIN_DAYS]. */
    internal fun stats(days: List<DayAggregate>): ReportGroupStats {
        val valid = days.filter { it.cgmCoverage >= ReportEngine.VALID_DAY_MIN_CGM }
        val enough = valid.size >= MIN_DAYS
        val summary = if (enough) GlucoseAccumulator().also { acc -> valid.forEach { acc.merge(GlucoseAccumulator.restore(it.glucose)) } }.summary() else null
        val insulin = ReportEngine.insulinOf(days)?.takeIf { it.days >= MIN_DAYS }
        val steps = days.mapNotNull { it.body?.stepsTotal }
        val nights = days.mapNotNull { it.body?.night?.minutesAsleep }
        return ReportGroupStats(
            days = days.size,
            validDays = valid.size,
            inRangePercent = summary?.bandPercent?.get(GlucoseBand.IN_RANGE),
            meanMgdl = summary?.meanMgdl,
            hyposPerDay = if (enough) valid.sumOf { it.episodes.hypos.size }.toDouble() / valid.size else null,
            insulin = insulin,
            stepsDays = steps.size,
            stepsPerDay = steps.takeIf { it.size >= MIN_DAYS }?.average(),
            sleepNights = nights.size,
            sleepMinutes = nights.takeIf { it.size >= MIN_DAYS }?.average()
        )
    }

    // ═══════════════════════════════════════════════════════════════════════
    // READING AIDS
    // ═══════════════════════════════════════════════════════════════════════

    /** Two phases are worth a line when their time in range differs by this many points or more. */
    const val AID_IN_RANGE_POINTS = 10.0

    /** Two phases are worth a line when one has this many times the hypos per day of the other... */
    const val AID_HYPO_FACTOR = 1.5

    /** ... and at least this many more hypos per day. */
    const val AID_HYPO_MIN_GAP = 0.3

    /** Two phases are worth a line when one needs this share more insulin per day than the other. */
    const val AID_INSULIN_SHARE = 0.10

    /**
     * The reading aids of the cycle and of the conditions: only the clearest differences, and only between groups that
     * each rest on at least [MIN_DAYS] valid days. Every line holds days counts of 3 or more, so none needs a singular
     * sentence.
     */
    fun highlights(cycle: ReportCycle?, conditions: ReportConditions?): List<Highlight> = buildList {
        val phases = cycle?.phases.orEmpty().filter { it.stats.enough }
        if (phases.size >= 2) {
            val withRange = phases.filter { it.stats.inRangePercent != null }
            val low = withRange.minByOrNull { it.stats.inRangePercent ?: 0.0 }
            val high = withRange.maxByOrNull { it.stats.inRangePercent ?: 0.0 }
            if (low != null && high != null && low !== high) {
                val lowPct = low.stats.inRangePercent ?: 0.0
                val highPct = high.stats.inRangePercent ?: 0.0
                if (highPct - lowPct >= AID_IN_RANGE_POINTS) {
                    add(Highlight.CyclePhaseInRange(low.phase, lowPct, low.stats.validDays, high.phase, highPct, high.stats.validDays))
                }
            }
            val withHypos = phases.filter { it.stats.hyposPerDay != null }
            val most = withHypos.maxByOrNull { it.stats.hyposPerDay ?: 0.0 }
            val least = withHypos.minByOrNull { it.stats.hyposPerDay ?: 0.0 }
            if (most != null && least != null && most !== least) {
                val mostPerDay = most.stats.hyposPerDay ?: 0.0
                val leastPerDay = least.stats.hyposPerDay ?: 0.0
                if (mostPerDay >= leastPerDay * AID_HYPO_FACTOR && mostPerDay - leastPerDay >= AID_HYPO_MIN_GAP) {
                    add(Highlight.CyclePhaseHypos(most.phase, mostPerDay, least.phase, leastPerDay))
                }
            }
            val withInsulin = phases.filter { it.stats.insulin != null }
            val moreInsulin = withInsulin.maxByOrNull { it.stats.insulin?.pumpTotalPerDay ?: 0.0 }
            val lessInsulin = withInsulin.minByOrNull { it.stats.insulin?.pumpTotalPerDay ?: 0.0 }
            if (moreInsulin != null && lessInsulin != null && moreInsulin !== lessInsulin) {
                val more = moreInsulin.stats.insulin?.pumpTotalPerDay ?: 0.0
                val less = lessInsulin.stats.insulin?.pumpTotalPerDay ?: 0.0
                if (less > 0.0 && more >= less * (1.0 + AID_INSULIN_SHARE)) add(Highlight.CyclePhaseInsulin(moreInsulin.phase, more, lessInsulin.phase, less))
            }
        }
        val inflammation = conditions?.inflammation.orEmpty().filter { it.stats.enough && it.stats.inRangePercent != null }
        val none = inflammation.firstOrNull { it.status == VerneuilStatus.NONE }
        val nonePct = none?.stats?.inRangePercent
        if (none != null && nonePct != null) {
            inflammation.filter { it.status != VerneuilStatus.NONE }.forEach { group ->
                val pct = group.stats.inRangePercent ?: return@forEach
                if (abs(pct - nonePct) >= AID_IN_RANGE_POINTS) {
                    add(Highlight.InflammationInRange(group.status, pct, group.stats.validDays, nonePct, none.stats.validDays))
                }
            }
        }
    }
}
