package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.latestRunningAt
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.objects.extensions.convertedToAbsolute
import app.aaps.plugins.aps.openAPSAIMI.safety.SmbSwitchGate
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlin.math.abs
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** Builds one [DayAggregate] from the stored therapy data. */
interface ReportDayLoader {

    /**
     * True when meal modes are part of the announcements this loader passes for the day starting at [dayStartMs]. A
     * stored day with another value is built again, so days fill in once the meal mode journal covers them.
     */
    fun announcementsCompleteFor(dayStartMs: Long): Boolean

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
 * The body block (steps, heart rate, sleep, declared contexts) comes from [ReportBodySource], the cycle and conditions
 * block from [ReportHormonalSource].
 *
 * Two differences with the stored TDD: a clock-change day is 23 or 25 hours here, and a step without a profile is
 * left out here where the TDD fails the whole day.
 */
@ContributesBinding(AppScope::class)
class PersistenceReportDayLoader @Inject constructor(
    private val persistenceLayer: PersistenceLayer,
    private val profileFunction: ProfileFunction,
    private val processedTbrEbData: ProcessedTbrEbData,
    private val activePlugin: ActivePlugin,
    private val bodySource: ReportBodySource,
    private val hormonalSource: ReportHormonalSource,
    storage: AimiStorage
) : ReportDayLoader {

    private val journals = ReportJournalReader(storage)

    // Meal mode notes are deleted when they stop, so only the meal mode journal knows them. It must cover the margin
    // the episode detector reads before the day too.
    override fun announcementsCompleteFor(dayStartMs: Long): Boolean =
        journals.mealModeStarts().covers(dayStartMs - EpisodeDetector.LOOKBACK_MS)

    override suspend fun load(date: LocalDate, zone: TimeZone, nowMs: Long): DayAggregate {
        val bounds = DayAggregator.dayBounds(date, zone)
        val from = bounds.startMs - EpisodeDetector.LOOKBACK_MS
        val to = bounds.endMs + EpisodeDetector.LOOKAHEAD_MS

        val glucose = persistenceLayer.getBgReadingsDataFromTimeToTime(from, to, true)
            .filter { it.isValid }
            .map { ReportGlucose(it.timestamp, it.value) }
        val intents = journals.bolusIntents()
        val intentKnown = intents.covers(bounds.startMs)
        // Only the intents of this read: the journal holds months of them.
        val readIntents = intents.entries.filter { it.timeMs in from - 5 * 60_000L until to + 5 * 60_000L }
        val boluses = persistenceLayer.getBolusesFromTimeToTime(from, to, true)
            .filter { it.isValid && it.type != BS.Type.PRIMING }
            .map { bolus ->
                val kind = kindOf(bolus)
                val prebolus = kind == ReportBolus.Kind.SMB && intentKnown &&
                    intentFor(bolus.timestamp, readIntents)?.originOwner in SmbSwitchGate.MEAL_PREBOLUS_OWNERS
                ReportBolus(bolus.timestamp, bolus.amount, kind, prebolus)
            }
        val carbs = persistenceLayer.getCarbsFromTimeToTimeExpanded(from, to, true)
            .filter { it.isValid }
            .map { ReportCarbs(it.timestamp, it.amount) }
        val mealModes = journals.mealModeStarts()
        val announcementsComplete = announcementsCompleteFor(bounds.startMs)
        val announcements = carbs.filter { it.grams > 0.0 }.map { ReportAnnouncement(it.timeMs) } +
            boluses.filter { it.kind == ReportBolus.Kind.USER }.map { ReportAnnouncement(it.timeMs) } +
            mealModes.entries.filter { it.timeMs in from until to }.map { ReportAnnouncement(it.timeMs) }
        val health = journals.healthByDay()
        val journal = DayJournal(
            intentKnown = intentKnown,
            mealModeStarts = if (mealModes.covers(bounds.startMs)) mealModes.entries.count { it.timeMs in bounds.startMs until bounds.endMs } else null,
            // The health journal is kept per local day by the loop; a day before it started has no counts.
            health = if (health.covers(bounds.startMs)) health.entries.firstOrNull { it.first == date.toString() }?.second ?: emptyMap() else null
        )

        return DayAggregator.aggregate(
            date = date,
            zone = zone,
            glucose = glucose,
            boluses = boluses,
            steps = steps(bounds.startMs, bounds.endMs),
            carbs = carbs,
            announcements = announcements,
            announcementsComplete = announcementsComplete,
            journal = journal,
            nowMs = nowMs,
            // Read only and for the report only: the body source changes nothing the loop reads.
            body = bodySource.day(date, zone),
            // Read only too: the event stream is a file the loop writes; nothing is written back.
            hormonal = hormonalSource.day(date, zone, nowMs)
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

/**
 * The decided dose a stored bolus came from: the last intent at most [INTENT_BEFORE_MS] before the bolus, or just
 * after it (the pump can stamp the bolus a few seconds before the tick writes its intent). Null when none.
 */
internal fun intentFor(bolusTimeMs: Long, intents: List<BolusIntent>): BolusIntent? =
    intents
        .filter { it.timeMs >= bolusTimeMs - INTENT_BEFORE_MS && it.timeMs <= bolusTimeMs + INTENT_AFTER_MS }
        .minByOrNull { abs(it.timeMs - bolusTimeMs) }

/** One loop cycle: a slow pump (BLE retry, a command queued before) can stamp the bolus that late. */
private const val INTENT_BEFORE_MS = 5L * 60_000L
private const val INTENT_AFTER_MS = 60_000L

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
