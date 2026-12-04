package app.aaps.plugins.aps.openAPSAIMI.report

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
    val announcementsComplete: Boolean
)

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
     */
    fun build(period: ReportPeriod, dates: List<LocalDate>, days: List<DayAggregate>, previousDays: List<DayAggregate>): AimiReport {
        require(dates.isNotEmpty()) { "a period has days" }
        val inPeriod = days.filter { it.date in dates }
        val totalMinutes = inPeriod.sumOf { (it.endMs - it.startMs) / 60_000.0 } + (dates.size - inPeriod.size) * MINUTES_PER_DAY
        val glucose = merged(inPeriod)
        val announcementsComplete = inPeriod.isNotEmpty() && inPeriod.all { it.announcementsComplete }
        val previousIsComparable = previousDays.count { it.cgmCoverage >= VALID_DAY_MIN_CGM } >= dates.size * PREVIOUS_MIN_VALID_SHARE
        val cgmDays = inPeriod.filter { it.cgmCoverage > 0.0 }
        val episodes = DayEpisodes(
            hypos = inPeriod.flatMap { it.episodes.hypos },
            hypers = inPeriod.flatMap { it.episodes.hypers },
            rises = inPeriod.flatMap { it.episodes.rises }
        )
        return AimiReport(
            period = period,
            firstDay = dates.first(),
            lastDay = dates.last(),
            daysWithCgm = cgmDays.size,
            validDays = inPeriod.count { it.cgmCoverage >= VALID_DAY_MIN_CGM },
            cgmCoverage = if (totalMinutes > 0.0) (glucose.minutes / totalMinutes).coerceIn(0.0, 1.0) else 0.0,
            glucose = glucose.summary(),
            previousGlucose = if (previousIsComparable) merged(previousDays).summary() else null,
            insulin = insulinOf(inPeriod),
            previousInsulin = if (previousIsComparable) insulinOf(previousDays) else null,
            carbsPerDay = cgmDays
                .takeIf { it.isNotEmpty() && it.count { day -> day.carbs.entries > 0 } >= it.size * CARBS_MIN_DAY_SHARE }
                ?.let { d -> d.sumOf { it.carbs.grams } / d.size },
            episodes = episodes,
            highlights = ReportHighlights.of(inPeriod.map { it.episodes }, announcementsComplete),
            announcementsComplete = announcementsComplete
        )
    }

    private fun merged(days: List<DayAggregate>): GlucoseAccumulator =
        GlucoseAccumulator().also { acc -> days.forEach { acc.merge(GlucoseAccumulator.restore(it.glucose)) } }

    private fun insulinOf(days: List<DayAggregate>): ReportInsulin? {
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
            zeroBasalShare = counted.sumOf { it.insulin.zeroBasalMinutes } / basalMinutes,
            highTempShare = counted.sumOf { it.insulin.highTempMinutes } / basalMinutes
        )
    }

    private const val MINUTES_PER_DAY = 24 * 60.0
}
