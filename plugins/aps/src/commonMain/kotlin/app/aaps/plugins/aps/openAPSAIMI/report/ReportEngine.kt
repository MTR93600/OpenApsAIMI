package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.interfaces.aps.ml.MlHistory
import app.aaps.core.utils.glucosestats.GlucoseAccumulator
import app.aaps.core.utils.glucosestats.GlucoseSummary
import kotlinx.datetime.LocalDate

/** The numbers of one report. Every figure of the screen, the PDF and the AI input comes from here. */
data class AimiReport(
    val period: ReportPeriod,
    val firstDay: LocalDate,
    val lastDay: LocalDate,
    /** Days with at least one CGM reading. */
    val daysWithCgm: Int,
    /** Days with at least [ReportEngine.VALID_DAY_MIN_CGM] CGM coverage. */
    val validDays: Int,
    /** Share of all minutes of the period covered by CGM, 0..1. */
    val cgmCoverage: Double,
    /** Null when the period has no CGM data. */
    val glucose: GlucoseSummary?,
    /**
     * The same number of days just before, to show the change. Null when that period has less than
     * [ReportEngine.PREVIOUS_MIN_VALID_SHARE] of valid CGM days: a change against a few days says nothing.
     */
    val previousGlucose: GlucoseSummary?,
    /** Null when no day has enough basal data. */
    val insulin: ReportInsulin?,
    /** Null under the same rule as [previousGlucose]. */
    val previousInsulin: ReportInsulin?,
    /**
     * Logged carbs per day, over the days with CGM. Logged carbs only: AIMI users often announce meals with a meal
     * mode and no carbs. Null when fewer than [ReportEngine.CARBS_MIN_DAY_SHARE] of those days have a carb entry,
     * so a report never shows a false "0 g a day".
     */
    val carbsPerDay: Double?,
    val episodes: DayEpisodes,
    val highlights: List<Highlight>,
    /** False while meal modes are not part of the announcements: the meal facts are then left out. */
    val announcementsComplete: Boolean,
    /** Technical problems over the days the health journal covers. Null when it covers none. */
    val health: ReportHealth?,
    /** The ML plugin over the period. Null when the plugin never trained or served a model on this phone. */
    val ml: ReportMl? = null,
    /** The "Lifestyle and body" facts. Null when no day of the period has steps, heart rate, sleep or contexts. */
    val body: ReportBody? = null,
    /** The "Woman cycle" section. Null when WCycle is off now and no day of the period recorded a phase. */
    val cycle: ReportCycle? = null,
    /** The conditions section. Null when no condition is set now and none was recorded in the period. */
    val conditions: ReportConditions? = null
)

/**
 * The ML plugin over one period.
 *
 * @param runs training runs in the period
 * @param runsWithoutModel the runs that added no model, by reason. Most are routine (not enough data yet, a model
 * that did not pass its checks), not faults.
 * @param errorRuns the runs that stopped on a real fault (a file, the registry, the data or the phone code)
 * @param modelsAdded models created in the period that are still in the registry (removed ones are not counted)
 * @param activeModels the model each host serves now, with the time it became active
 * @param runsKnownFromMs runs before this time are not known (the run journal started then)
 */
data class ReportMl(
    val runs: Int,
    val runsWithoutModel: Map<String, Int>,
    val errorRuns: Int,
    val modelsAdded: Int,
    val activeModels: List<ActiveMlModel>,
    val runsKnownFromMs: Long?
) {

    /** [runsWithoutModel] by readable reason, most frequent first. Codes with the same reason are added up. */
    val reasons: List<Pair<ReportMlReason, Int>>
        get() = runsWithoutModel.entries
            .groupBy({ ReportMlReason.of(it.key) }, { it.value })
            .map { (reason, counts) -> reason to counts.sum() }
            .sortedWith(compareByDescending<Pair<ReportMlReason, Int>> { it.second }.thenBy { it.first.ordinal })
}

/**
 * Why a training run added no model, in words people read. The ML plugin stores a code: the name of its outcome
 * (`TrainingOutcomeKind`), of a kernel failure (`KernelFailure`) or of a registry refusal (`RefusalReason`). A code
 * this list does not know is [OTHER], so a new code never shows as raw text.
 */
enum class ReportMlReason {

    NOT_ENOUGH_DATA,
    MODEL_REFUSED,
    ALREADY_TRAINED,
    REGISTRY_REFUSED,
    TURNED_OFF,
    LIBRARY_MISSING,
    BUSY,
    OVER_BUDGET,
    TECHNICAL,
    OTHER;

    companion object {

        private val CODES: Map<String, ReportMlReason> = buildMap {
            listOf("NOT_ENOUGH_DATA", "INSUFFICIENT_DATA").forEach { put(it, NOT_ENOUGH_DATA) }
            listOf("MODEL_REFUSED", "MODEL_NOT_ACCEPTED").forEach { put(it, MODEL_REFUSED) }
            put("DUPLICATE", ALREADY_TRAINED)
            listOf(
                "REGISTRY_REFUSED", "REGISTRY_NOT_VALID", "UNKNOWN_MODEL", "WRONG_KIND", "BAD_INPUT", "WRONG_STATE",
                "INTEGRITY_MISMATCH", "BAD_EVIDENCE", "PROMOTION_BLOCKED", "NO_ROLLBACK_TARGET"
            ).forEach { put(it, REGISTRY_REFUSED) }
            put("PLUGIN_TURNED_OFF", TURNED_OFF)
            listOf("LIBRARY_NOT_AVAILABLE", "ABI_MISMATCH", "NOT_IMPLEMENTED").forEach { put(it, LIBRARY_MISSING) }
            put("BUSY", BUSY)
            put("BUDGET_EXCEEDED", OVER_BUDGET)
            listOf(
                "REGISTRY_NOT_READABLE", "FILE_NOT_WRITTEN", "DATA_NOT_READ", "NO_SEED", "CONFIG_NOT_VALID", "INTERNAL_ERROR",
                "KERNEL_FAILED", "INVALID_ARGUMENT", "IO_ERROR", "NUMERIC_FAILURE", "INTERNAL", "UNKNOWN_CODE"
            ).forEach { put(it, TECHNICAL) }
        }

        /** The reason of a stored [code]; [OTHER] when the code is not known. */
        fun of(code: String): ReportMlReason = CODES[code.trim().uppercase()] ?: OTHER
    }
}

data class ActiveMlModel(val hostId: String, val modelId: String, val activeSinceMs: Long?)

/**
 * Technical problems of the period, from the loop's own counts.
 *
 * @param days days of the period the health journal covers
 * @param ticks loop ticks counted over those days
 * @param problems one entry per kind of problem seen at least once, most frequent first
 */
data class ReportHealth(val days: Int, val ticks: Int, val problems: List<HealthProblem>)

/**
 * One kind of problem over the period.
 *
 * @param count how many times it was counted (ticks, writes)
 * @param days on how many days it was seen
 */
data class HealthProblem(val kind: ReportHealthKind, val count: Int, val days: Int, val firstDay: LocalDate, val lastDay: LocalDate)

/** Mean insulin per day, in units, over [days] days with enough basal data. Shares are 0..1. */
data class ReportInsulin(
    val days: Int,
    val smbPerDay: Double,
    val smbSeriesPerDay: Double,
    val userBolusPerDay: Double,
    val extendedPerDay: Double,
    val basalPerDay: Double,
    val profileBasalPerDay: Double,
    val basalInsulinPerDay: Double,
    /** Part of [smbPerDay] that was an AIMI meal prebolus. Null unless the bolus intent journal covers every counted day. */
    val prebolusPerDay: Double?,
    val zeroBasalShare: Double,
    val highTempShare: Double
) {

    /** Pump insulin per day: basal, SMB, user and extended boluses. Long-acting insulin is apart. */
    val pumpTotalPerDay: Double get() = basalPerDay + smbPerDay + userBolusPerDay + extendedPerDay
}

/** Puts stored days together into one [AimiReport]. Pure: no database, no clock, no file. */
object ReportEngine {

    /** A day is a valid CGM day from this coverage on (consensus: 70 % of the data over 14 days). */
    const val VALID_DAY_MIN_CGM = 0.7

    /**
     * A day counts for the insulin means when the basal is known for this share of it. High, because the mean is a
     * plain sum per day: a day with a part of its basal unknown would lower it.
     */
    const val INSULIN_DAY_MIN_BASAL = 0.95

    /** The previous period is compared only when this share of its days are valid CGM days. */
    const val PREVIOUS_MIN_VALID_SHARE = 0.7

    /** Carbs per day are shown only when this share of the days with CGM have a carb entry. */
    const val CARBS_MIN_DAY_SHARE = 0.5

    /**
     * @param dates the days of the period, oldest first
     * @param days stored days of the period; missing dates simply have no data
     * @param previousDays stored days of the period before
     * @param conditionsNow the cycle and condition settings read now, see [ReportConditionsNow]
     */
    fun build(
        period: ReportPeriod,
        dates: List<LocalDate>,
        days: List<DayAggregate>,
        previousDays: List<DayAggregate>,
        conditionsNow: ReportConditionsNow = ReportConditionsNow.NONE
    ): AimiReport {
        require(dates.isNotEmpty()) { "a period has days" }
        val inPeriod = days.filter { it.date in dates }
        val totalMinutes = inPeriod.sumOf { (it.endMs - it.startMs) / 60_000.0 } + (dates.size - inPeriod.size) * MINUTES_PER_DAY
        val glucose = merged(inPeriod)
        val glucoseSummary = glucose.summary()
        val announcementsComplete = inPeriod.isNotEmpty() && inPeriod.all { it.announcementsComplete }
        val previousIsComparable = previousDays.count { it.cgmCoverage >= VALID_DAY_MIN_CGM } >= dates.size * PREVIOUS_MIN_VALID_SHARE
        val cgmDays = inPeriod.filter { it.cgmCoverage > 0.0 }
        val episodes = DayEpisodes(
            hypos = inPeriod.flatMap { it.episodes.hypos },
            hypers = inPeriod.flatMap { it.episodes.hypers },
            rises = inPeriod.flatMap { it.episodes.rises }
        )
        val body = ReportBodyFacts.of(dates, inPeriod, previousDays)
        val cycle = ReportConditionFacts.cycle(dates, inPeriod, conditionsNow)
        val conditions = ReportConditionFacts.conditions(dates, inPeriod, conditionsNow)
        return AimiReport(
            period = period,
            firstDay = dates.first(),
            lastDay = dates.last(),
            daysWithCgm = cgmDays.size,
            validDays = inPeriod.count { it.cgmCoverage >= VALID_DAY_MIN_CGM },
            cgmCoverage = if (totalMinutes > 0.0) (glucose.minutes / totalMinutes).coerceIn(0.0, 1.0) else 0.0,
            glucose = glucoseSummary,
            previousGlucose = if (previousIsComparable) merged(previousDays).summary() else null,
            insulin = insulinOf(inPeriod),
            previousInsulin = if (previousIsComparable) insulinOf(previousDays) else null,
            carbsPerDay = cgmDays
                .takeIf { it.isNotEmpty() && it.count { day -> day.carbs.entries > 0 } >= it.size * CARBS_MIN_DAY_SHARE }
                ?.let { d -> d.sumOf { it.carbs.grams } / d.size },
            episodes = episodes,
            highlights = ReportHighlights.of(inPeriod.map { it.episodes }, announcementsComplete, ReportHighlights.hypoRiskPeak(glucoseSummary)?.hour) +
                ReportBodyFacts.highlights(body) + ReportConditionFacts.highlights(cycle, conditions),
            announcementsComplete = announcementsComplete,
            health = healthOf(inPeriod),
            body = body,
            cycle = cycle,
            conditions = conditions
        )
    }

    /** The ML part of the report for `[startMs, endMs)`. Null when the plugin has no run and no model at all. */
    fun mlOf(history: MlHistory, startMs: Long, endMs: Long): ReportMl? {
        if (history.runs.isEmpty() && history.models.isEmpty()) return null
        val runs = history.runs.filter { it.atMs in startMs until endMs }
        return ReportMl(
            runs = runs.size,
            runsWithoutModel = runs.filterNot { it.success }.groupingBy { it.failureCode ?: it.outcome }.eachCount(),
            errorRuns = runs.count { it.outcome in ERROR_OUTCOMES },
            modelsAdded = history.models.count { it.createdAtMs in startMs until endMs },
            activeModels = history.models.filter { it.state == ACTIVE_STATE }.map { ActiveMlModel(it.hostId, it.modelId, it.activatedAtMs) },
            runsKnownFromMs = history.runsKnownFromMs
        )
    }

    private fun healthOf(days: List<DayAggregate>): ReportHealth? {
        val covered = days.filter { it.health != null }
        if (covered.isEmpty()) return null
        val problems = ReportHealthKind.entries.filter { it != ReportHealthKind.TICK }.mapNotNull { kind ->
            val seen = covered.filter { (it.health?.get(kind) ?: 0) > 0 }
            if (seen.isEmpty()) null
            else HealthProblem(kind, seen.sumOf { it.health?.get(kind) ?: 0 }, seen.size, seen.minOf { it.date }, seen.maxOf { it.date })
        }.sortedByDescending { it.count }
        return ReportHealth(covered.size, covered.sumOf { it.health?.get(ReportHealthKind.TICK) ?: 0 }, problems)
    }

    private fun merged(days: List<DayAggregate>): GlucoseAccumulator =
        GlucoseAccumulator().also { acc -> days.forEach { acc.merge(GlucoseAccumulator.restore(it.glucose)) } }

    /** Insulin per day over the [days] with a known basal ([INSULIN_DAY_MIN_BASAL]), or null when none has one. */
    internal fun insulinOf(days: List<DayAggregate>): ReportInsulin? {
        val counted = days.filter { it.insulin.basalMinutes >= (it.endMs - it.startMs) / 60_000.0 * INSULIN_DAY_MIN_BASAL }
        if (counted.isEmpty()) return null
        val n = counted.size.toDouble()
        val basalMinutes = counted.sumOf { it.insulin.basalMinutes }
        return ReportInsulin(
            days = counted.size,
            smbPerDay = counted.sumOf { it.insulin.smbUnits } / n,
            smbSeriesPerDay = counted.sumOf { it.insulin.smbSeriesUnits } / n,
            userBolusPerDay = counted.sumOf { it.insulin.userBolusUnits } / n,
            extendedPerDay = counted.sumOf { it.insulin.extendedBolusUnits } / n,
            basalPerDay = counted.sumOf { it.insulin.basalDeliveredUnits } / n,
            profileBasalPerDay = counted.sumOf { it.insulin.basalProfileUnits } / n,
            basalInsulinPerDay = counted.sumOf { it.insulin.basalInsulinUnits } / n,
            prebolusPerDay = counted.map { it.insulin.prebolusUnits }.takeIf { all -> all.none { it == null } }?.sumOf { it ?: 0.0 }?.div(n),
            zeroBasalShare = counted.sumOf { it.insulin.zeroBasalMinutes } / basalMinutes,
            highTempShare = counted.sumOf { it.insulin.highTempMinutes } / basalMinutes
        )
    }

    private const val MINUTES_PER_DAY = 24 * 60.0

    /** Training outcomes that are a fault, not a routine "no model this time" (names of `TrainingOutcomeKind`). */
    private val ERROR_OUTCOMES = setOf("REGISTRY_NOT_READABLE", "FILE_NOT_WRITTEN", "DATA_NOT_READ", "NO_SEED", "CONFIG_NOT_VALID", "INTERNAL_ERROR")

    /** Name of the state of a served model in the ML registry. */
    private const val ACTIVE_STATE = "ACTIVE"
}
