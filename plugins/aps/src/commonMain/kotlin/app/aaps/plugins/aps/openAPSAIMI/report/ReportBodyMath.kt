package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.data.model.HR
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.plugins.aps.openAPSAIMI.context.AimiContextNote
import app.aaps.plugins.aps.openAPSAIMI.physio.SleepNights
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt
import kotlin.time.Instant
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** A value at a time, as a health store gives it back (for example the steps of one hour from its start). */
internal data class ReportPoint(val timeMs: Long, val value: Double)

/** One clock hour of a day: [startMs] inclusive, [endMs] exclusive. */
internal data class ReportHourSlot(val startMs: Long, val endMs: Long, val localHour: Int)

/**
 * The maths of [ReportBodySource], with no database, health store or clock in it, so both platforms give the same
 * answer for the same data and the tests can feed it synthetic data.
 */
internal object ReportBodyMath {

    private const val HOUR_MS = 60L * 60L * 1000L
    private const val STEP_SLOT_MS = 5L * 60L * 1000L

    /** The sleep of a night is looked for from this hour of the evening before... */
    private val SLEEP_WINDOW_START = LocalTime(18, 0)

    /** ...to this hour of the day itself. A nap in the afternoon is not part of the night. */
    private val SLEEP_WINDOW_END = LocalTime(14, 0)

    /** Resting heart rate is believable only inside this range, as in the physio readers. */
    private val PLAUSIBLE_RESTING_BPM = 35.0..120.0

    private val json = Json { ignoreUnknownKeys = true }

    // ═══════════════════════════════════════════════════════════════════════
    // HOURS
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * The clock hours of [date] in [zone]: 24, or 23 or 25 on a day the clock changes. Each slot is one real hour; the
     * last one ends at the next midnight.
     */
    fun hourSlots(date: LocalDate, zone: TimeZone): List<ReportHourSlot> {
        val bounds = DayAggregator.dayBounds(date, zone)
        val slots = mutableListOf<ReportHourSlot>()
        var start = bounds.startMs
        while (start < bounds.endMs) {
            val end = minOf(start + HOUR_MS, bounds.endMs)
            slots += ReportHourSlot(start, end, Instant.fromEpochMilliseconds(start).toLocalDateTime(zone).hour)
            start = end
        }
        return slots
    }

    /** Puts the hourly values together. [steps] and [heartRate] are in the order of [slots]. */
    fun hoursOf(slots: List<ReportHourSlot>, steps: List<Int?>, heartRate: List<Double?>): List<ReportBodyHour> =
        slots.mapIndexed { index, slot ->
            ReportBodyHour(slot.startMs, slot.endMs, slot.localHour, steps.getOrNull(index), heartRate.getOrNull(index))
        }

    /**
     * Steps per hour from the `StepsCount` rows of the database.
     *
     * Each row holds rolling sums that end at its time, and the writers (phone, Health Connect, watch) write one row
     * about every 5 minutes, each with the steps of the last 5 minutes. Adding the rolling sums, or adding rows of two
     * devices that saw the same walk, would count steps more than once. So:
     * 1. each row stands for its 5 minutes, placed at their middle;
     * 2. per device and per 5-minute slot, only the newest row is kept;
     * 3. per device, the slots of the hour are added up;
     * 4. of the devices, the one that saw the most steps in the hour is taken (they measure the same steps).
     *
     * Rows are written only when there were steps, so an hour without a row is unknown, not 0.
     */
    fun stepsFromCountRows(slots: List<ReportHourSlot>, rows: List<SC>): List<Int?> {
        val usable = rows.filter { it.isValid && it.steps5min >= 0 }
        return slots.map { slot ->
            val inHour = usable.filter { midOf(it) in slot.startMs until slot.endMs }
            if (inHour.isEmpty()) return@map null
            inHour.groupBy { it.device }.values.maxOf { deviceRows ->
                deviceRows
                    .groupBy { midOf(it).floorDiv(STEP_SLOT_MS) }
                    .values
                    .sumOf { slotRows -> slotRows.maxBy { it.timestamp }.steps5min }
            }
        }
    }

    private fun midOf(row: SC): Long = row.timestamp - STEP_SLOT_MS / 2

    /**
     * Mean heart rate per hour from the `HeartRate` rows of the database. A row stands for its period, placed at its
     * middle. A reading that is not a number or not above 0 is not a reading. No row in the hour gives null.
     */
    fun heartRateFromRows(slots: List<ReportHourSlot>, rows: List<HR>): List<Double?> =
        meanPerHour(
            slots,
            rows.filter { it.isValid }.map { ReportPoint(it.timestamp - maxOf(it.duration, 0L) / 2, it.beatsPerMinute) }
        )

    /** Adds up the [points] of each hour, by the time of each point. An hour without a point is null. */
    fun sumPerHour(slots: List<ReportHourSlot>, points: List<ReportPoint>): List<Int?> {
        val usable = points.filter { it.value.isFinite() && it.value >= 0.0 }
        return slots.map { slot ->
            val inHour = usable.filter { it.timeMs in slot.startMs until slot.endMs }
            if (inHour.isEmpty()) null else inHour.sumOf { it.value }.roundToInt()
        }
    }

    /** The mean of the [points] of each hour that are above 0. An hour without one is null. */
    fun meanPerHour(slots: List<ReportHourSlot>, points: List<ReportPoint>): List<Double?> {
        val usable = points.filter { it.value.isFinite() && it.value > 0.0 }
        return slots.map { slot ->
            val inHour = usable.filter { it.timeMs in slot.startMs until slot.endMs }
            if (inHour.isEmpty()) null else inHour.sumOf { it.value } / inHour.size
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // NIGHT
    // ═══════════════════════════════════════════════════════════════════════

    /** Where the night before [date] is looked for: from 18:00 the evening before to 14:00 on [date]. */
    fun sleepWindow(date: LocalDate, zone: TimeZone): DayBounds = DayBounds(
        startMs = date.minus(DatePeriod(days = 1)).atTime(SLEEP_WINDOW_START).toInstant(zone).toEpochMilliseconds(),
        endMs = date.atTime(SLEEP_WINDOW_END).toInstant(zone).toEpochMilliseconds()
    )

    /**
     * The night that ended on the morning of [date], from the asleep [spans] a health store gave back.
     *
     * The spans are cut to [sleepWindow]. They are glued into sessions and nights the way [SleepNights] does it for
     * the loop (a waking under an hour stays in the session, sessions less than 3 hours apart are one night). Of the
     * nights that end after midnight, the one with the most sleep is taken. Its minutes asleep are the asleep spans
     * added up without the wakings between them, and with overlaps (two apps for the same night) counted once.
     *
     * @return null when there is no asleep span in the window.
     */
    fun nightFrom(spans: List<SleepNights.Span>, date: LocalDate, zone: TimeZone): ReportNight? {
        val window = sleepWindow(date, zone)
        val midnight = DayAggregator.dayBounds(date, zone).startMs
        val clipped = spans
            .map { SleepNights.Span(maxOf(it.startMs, window.startMs), minOf(it.endMs, window.endMs)) }
            .filter { it.endMs > it.startMs }
        if (clipped.isEmpty()) return null
        val nights = mutableListOf<SleepNights.Span>()
        for (session in SleepNights.mergeSessions(clipped)) {
            val last = nights.lastOrNull()
            if (last != null && session.startMs - last.endMs < SleepNights.NIGHT_GAP_MS) nights[nights.lastIndex] = SleepNights.Span(last.startMs, session.endMs)
            else nights += session
        }
        val best = nights
            .filter { it.endMs > midnight }
            .map { night -> night to asleepMs(clipped, night) }
            .filter { it.second > 0L }
            .maxByOrNull { it.second }
            ?: return null
        return ReportNight(best.first.startMs, best.first.endMs, (best.second / 60_000L).toInt())
    }

    /** Time covered by [spans] inside [night], overlaps counted once. */
    private fun asleepMs(spans: List<SleepNights.Span>, night: SleepNights.Span): Long {
        var total = 0L
        var coveredTo = Long.MIN_VALUE
        for (span in spans.filter { it.startMs < night.endMs && it.endMs > night.startMs }.sortedBy { it.startMs }) {
            val start = maxOf(span.startMs, night.startMs, coveredTo)
            val end = minOf(span.endMs, night.endMs)
            if (end > start) total += end - start
            if (end > coveredTo) coveredTo = end
        }
        return total
    }

    // ═══════════════════════════════════════════════════════════════════════
    // RESTING HEART RATE AND HRV
    // ═══════════════════════════════════════════════════════════════════════

    /** Mean of the believable resting heart rate values, or null when there is none. */
    fun restingHeartRateOf(values: List<Double>): Double? =
        values.filter { it.isFinite() && it in PLAUSIBLE_RESTING_BPM }.takeIf { it.isNotEmpty() }?.average()

    /** Mean of the HRV values above 0, or null when there is none. A 0 is not a measurement. */
    fun hrvOf(values: List<Double>): Double? =
        values.filter { it.isFinite() && it > 0.0 }.takeIf { it.isNotEmpty() }?.average()

    // ═══════════════════════════════════════════════════════════════════════
    // DECLARED CONTEXTS
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * The declared contexts that overlap the day, from the `AIMI_CONTEXT:` notes `ContextManager` writes (one note per
     * context, its time the start, its duration the length).
     *
     * Only the kind and the times are kept. A menstrual cycle context, an unannounced meal risk and an unknown kind are
     * left out. A note without a duration has no end and is left out too. The PIN and the text of the note never leave
     * this function. A context that is in the database twice (from the phone and back from Nightscout) counts once.
     */
    fun contextsFrom(events: List<TE>, dayStartMs: Long, dayEndMs: Long): List<ReportContextInterval> =
        events
            .asSequence()
            .filter { it.isValid && it.isAimiContextNote() }
            .mapNotNull { event ->
                val note = AimiContextNote.parse(event.note ?: return@mapNotNull null) ?: return@mapNotNull null
                val body = runCatching { json.parseToJsonElement(note.intentJson).jsonObject }.getOrNull() ?: return@mapNotNull null
                val kind = kindOf(body["type"]?.jsonPrimitive?.content) ?: return@mapNotNull null
                val durationMs = event.duration.takeIf { it > 0L } ?: body["dur"]?.jsonPrimitive?.longOrNull ?: 0L
                if (durationMs <= 0L) return@mapNotNull null
                ReportContextInterval(kind, event.timestamp, event.timestamp + durationMs)
            }
            .filter { it.endMs > dayStartMs && it.startMs < dayEndMs }
            .distinct()
            .sortedBy { it.startMs }
            .toList()

    private fun kindOf(type: String?): ReportContextKind? = when (type) {
        "Activity"     -> ReportContextKind.ACTIVITY
        "Stress"       -> ReportContextKind.STRESS
        "Illness"      -> ReportContextKind.ILLNESS
        "Alcohol"      -> ReportContextKind.ALCOHOL
        "Travel"       -> ReportContextKind.TRAVEL
        "SlowCarbMeal" -> ReportContextKind.SLOW_CARB_MEAL
        "HypoRecovery" -> ReportContextKind.HYPO_RECOVERY
        "Custom"       -> ReportContextKind.CUSTOM
        // MenstrualCycle stays out of the report on purpose; UnannouncedMeal is a risk the loop guessed, not declared.
        else           -> null
    }
}

/**
 * Reads the declared contexts of a day from the database. Shared by the Android and iOS bindings of
 * [ReportBodySource]; the notes are the same on both phones.
 */
internal class ReportContextReader(private val persistenceLayer: PersistenceLayer) {

    /** @return the contexts that overlap [bounds], or null when the database could not be read. */
    suspend fun contexts(bounds: DayBounds): List<ReportContextInterval>? = try {
        ReportBodyMath.contextsFrom(
            persistenceLayer.getTherapyEventDataFromToTime(bounds.startMs - LOOKBACK_MS, bounds.endMs),
            bounds.startMs,
            bounds.endMs
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private companion object {

        /** A context that started this long before the day can still run into it (a trip, an illness). */
        const val LOOKBACK_MS = 14L * 24L * 60L * 60L * 1000L
    }
}
