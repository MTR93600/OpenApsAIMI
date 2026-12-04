package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.latestRunningAt
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.objects.extensions.convertedToAbsolute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** Builds one [DayAggregate] from the stored therapy data. */
interface ReportDayLoader {

    /** True when meal modes are part of the announcements this loader passes. A stored day with another value is built again. */
    val announcementsComplete: Boolean

    suspend fun load(date: LocalDate, zone: TimeZone, nowMs: Long): DayAggregate
}

/**
 * Reads one day from the database the way the TDD of AAPS does (`TddCalculatorImpl`), so the insulin of the report
 * and the TDD agree. The day is read with the margins the episode detector needs before and after it.
 *
 * Known limits, shared with the TDD:
 * - whether the pump fakes temporary basals with extended boluses is read from the CURRENT pump, also for old days;
 * - the profile is looked up for each 5-minute step, so a cold 3-month build makes about 50 000 profile lookups
 *   (tens of seconds on a phone, shown with a progress bar). Days are cached afterwards.
 * Two differences with the stored TDD: a clock-change day is 23 or 25 hours here, and a step without a profile is
 * left out here where the TDD fails the whole day.
 */
@ContributesBinding(AppScope::class)
class PersistenceReportDayLoader @Inject constructor(
    private val persistenceLayer: PersistenceLayer,
    private val profileFunction: ProfileFunction,
    private val processedTbrEbData: ProcessedTbrEbData,
    private val activePlugin: ActivePlugin
) : ReportDayLoader {

    // Meal modes are not stored yet (they are deleted when they stop).
    override val announcementsComplete: Boolean = false

    override suspend fun load(date: LocalDate, zone: TimeZone, nowMs: Long): DayAggregate {
        val bounds = DayAggregator.dayBounds(date, zone)
        val from = bounds.startMs - EpisodeDetector.LOOKBACK_MS
        val to = bounds.endMs + EpisodeDetector.LOOKAHEAD_MS

        val glucose = persistenceLayer.getBgReadingsDataFromTimeToTime(from, to, true)
            .filter { it.isValid }
            .map { ReportGlucose(it.timestamp, it.value) }
        val boluses = persistenceLayer.getBolusesFromTimeToTime(from, to, true)
            .filter { it.isValid && it.type != BS.Type.PRIMING }
            .map { ReportBolus(it.timestamp, it.amount, kindOf(it)) }
        val carbs = persistenceLayer.getCarbsFromTimeToTimeExpanded(from, to, true)
            .filter { it.isValid }
            .map { ReportCarbs(it.timestamp, it.amount) }
        val announcements = (carbs.filter { it.grams > 0.0 }.map { ReportAnnouncement(it.timeMs) } +
            boluses.filter { it.kind == ReportBolus.Kind.USER }.map { ReportAnnouncement(it.timeMs) })

        return DayAggregator.aggregate(
            date = date,
            zone = zone,
            glucose = glucose,
            boluses = boluses,
            steps = steps(bounds.startMs, bounds.endMs),
            carbs = carbs,
            announcements = announcements,
            announcementsComplete = announcementsComplete,
            nowMs = nowMs
        )
    }

    private suspend fun steps(startMs: Long, endMs: Long): List<ReportInsulinStep> {
        val fakesTemps = activePlugin.activePump.isFakingTempsByExtendedBoluses
        val extended =
            if (fakesTemps) emptyList()
            else (persistenceLayer.getExtendedBolusesActiveAt(startMs) +
                persistenceLayer.getExtendedBolusesStartingFromTimeToTime(startMs, endMs, true)).distinctBy { it.id }
        val temps = processedTbrEbData.getTempBasalsIncludingConvertedExtended(startMs, endMs)
        return insulinStepsOf(
            startMs = startMs,
            endMs = endMs,
            pumpFakesTempsWithExtended = fakesTemps,
            ratesAt = { time ->
                val profile = profileFunction.getProfile(time) ?: return@insulinStepsOf null
                val profileRate = profile.getBasal(time)
                BasalRates(delivered = temps.at(time)?.convertedToAbsolute(time, profile) ?: profileRate, profile = profileRate)
            },
            extendedRateAt = { time -> extended.latestRunningAt(time) { it.duration }?.rate ?: 0.0 }
        )
    }

    private fun kindOf(bolus: BS): ReportBolus.Kind = when {
        bolus.isBasalInsulin      -> ReportBolus.Kind.BASAL_INSULIN
        bolus.type == BS.Type.SMB -> ReportBolus.Kind.SMB
        else                      -> ReportBolus.Kind.USER
    }
}

/** Basal rates at one time, in U/h. */
internal data class BasalRates(val delivered: Double, val profile: Double)

/**
 * The 5-minute steps of a day, as `TddCalculatorImpl` walks them. A step without a profile is left out.
 *
 * On a pump that fakes temporary basals with extended boluses, the extended bolus is already part of the delivered
 * basal (the converted temp), so [extendedRateAt] is not read and the extended rate is 0: the insulin counts once.
 */
internal suspend fun insulinStepsOf(
    startMs: Long,
    endMs: Long,
    pumpFakesTempsWithExtended: Boolean,
    ratesAt: suspend (Long) -> BasalRates?,
    extendedRateAt: (Long) -> Double
): List<ReportInsulinStep> {
    val steps = mutableListOf<ReportInsulinStep>()
    var time = startMs - startMs % STEP_MS
    while (time < endMs) {
        if (time >= startMs) {
            val rates = ratesAt(time)
            if (rates != null) {
                val extended = if (pumpFakesTempsWithExtended) 0.0 else extendedRateAt(time)
                steps += ReportInsulinStep(time, rates.delivered, rates.profile, extended)
            }
        }
        time += STEP_MS
    }
    return steps
}

private const val STEP_MS = 5L * 60_000L
