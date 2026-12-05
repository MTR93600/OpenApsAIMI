package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.plugins.aps.openAPSAIMI.physio.thyroid.ThyroidStatus as ThyroidModuleStatus
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CyclePhase
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CycleTrackingMode
import app.aaps.plugins.aps.openAPSAIMI.wcycle.VerneuilStatus
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Reads what the loop recorded about the menstrual cycle and the declared conditions for one day.
 *
 * **Read only, and for the report only.** It reads a file the loop writes and changes nothing: not WCycle, not its
 * multipliers, not a setting.
 */
interface ReportHormonalSource {

    /** The record of [date] in [zone]. Never throws. */
    suspend fun day(date: LocalDate, zone: TimeZone, nowMs: Long): ReportHormonalDay
}

/**
 * @property hormonal what the loop recorded for the day, or null when nothing was recorded (the day is older than the
 *   file keeps, or the file does not exist)
 * @property readFailed true when the file exists but could not be read to its end. The day is then built again later.
 */
data class ReportHormonalDay(val hormonal: DayHormonal?, val readFailed: Boolean) {

    companion object {

        val NONE = ReportHormonalDay(hormonal = null, readFailed = false)
    }
}

/**
 * Reads the Hormonitor event stream, the one place that records the cycle phase, the WCycle multipliers and the
 * condition statuses tick by tick. The file is kept 31 days (`AimiRetentionPolicy`), so older days have no record.
 *
 * The file can be large (one line of a few kB per tick), so it is walked once, line by line, and the days of the walk
 * are kept for [CACHE_MS]: a report that builds 30 days reads the file once, not 30 times. Only the fields the report
 * needs are read from each line, with [HormonalLineParser], without parsing the whole JSON.
 */
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class EventStreamReportHormonalSource @Inject constructor(private val storage: AimiStorage) : ReportHormonalSource {

    private class Walk(val atMs: Long, val zone: TimeZone, val days: Map<LocalDate, DayHormonal>, val failed: Boolean)

    private val lock = Mutex()
    private var walk: Walk? = null

    override suspend fun day(date: LocalDate, zone: TimeZone, nowMs: Long): ReportHormonalDay = lock.withLock {
        val current = walk?.takeIf { it.zone == zone && nowMs - it.atMs in 0 until CACHE_MS } ?: walk(zone, nowMs).also { walk = it }
        ReportHormonalDay(current.days[date], current.failed)
    }

    private fun walk(zone: TimeZone, nowMs: Long): Walk {
        // The exporter writes to the app scoped fallback file when the shared folder is denied: read that one then.
        val path = listOfNotNull(runCatching { storage.file(EVENT_FILE) }.getOrNull(), runCatching { storage.fallbackFile(EVENT_FILE) }.getOrNull())
            .firstOrNull { runCatching { storage.exists(it) }.getOrDefault(false) }
            ?: return Walk(nowMs, zone, emptyMap(), failed = false)
        val ticks = mutableMapOf<LocalDate, MutableList<HormonalTick>>()
        val complete = runCatching {
            storage.forEachLine(path) { line ->
                val tick = HormonalLineParser.parse(line) ?: return@forEachLine
                val date = Instant.fromEpochMilliseconds(tick.timeMs).toLocalDateTime(zone).date
                ticks.getOrPut(date) { mutableListOf() } += tick
            }
        }.getOrDefault(false)
        val days = ticks.mapNotNull { (date, list) -> DayHormonalAggregator.of(list)?.let { date to it } }.toMap()
        return Walk(nowMs, zone, days, failed = !complete)
    }

    companion object {

        const val EVENT_FILE = "AIMI_HORMONITOR_event_stream_v1.jsonl"

        /** How long one walk of the file is used. The past days do not change; only today grows. */
        const val CACHE_MS = 10L * 60_000L
    }
}

/**
 * Reads the fields of one event stream line that the report needs. Pure.
 *
 * The line is not parsed as JSON: a 3-month walk would parse thousands of lines of a few kB. The fields are read with
 * plain searches in the start of the line, where `HormonitorDecisionEventMTR.toJSON` writes them (the cycle and
 * condition fields come right after the glucose and insulin of the tick). A field written as `null` reads as null.
 */
object HormonalLineParser {

    /** The fields searched are in the first characters of a line; the rest (physio trace, patient story) is skipped. */
    const val SEARCH_CHARS = 2_000

    /** @return null when the line has no valid timestamp */
    fun parse(line: String): HormonalTick? {
        val head = if (line.length > SEARCH_CHARS) line.substring(0, SEARCH_CHARS) else line
        val time = number(head, "timestamp")?.toLongOrNull()?.takeIf { it > 0L } ?: return null
        return HormonalTick(
            timeMs = time,
            phase = text(head, "cycle_phase")?.let { name -> CyclePhase.entries.firstOrNull { it.name == name } },
            cycleDay = number(head, "cycle_day")?.toIntOrNull(),
            trackingMode = text(head, "cycle_tracking_mode")?.let { name -> CycleTrackingMode.entries.firstOrNull { it.name == name } },
            basalMult = number(head, "wcycle_basal_mult")?.toDoubleOrNull()?.takeIf { it.isFinite() },
            smbMult = number(head, "wcycle_smb_mult")?.toDoubleOrNull()?.takeIf { it.isFinite() },
            isfMult = number(head, "wcycle_isf_mult")?.toDoubleOrNull()?.takeIf { it.isFinite() },
            inflammation = text(head, "inflammation_status")?.let { name -> VerneuilStatus.entries.firstOrNull { it.name == name } },
            thyroid = text(head, "thyroid_status")?.let { name -> ThyroidModuleStatus.entries.firstOrNull { it.name == name } }
        )
    }

    /** The position just after `"key":` and any spaces, or -1. The quote before the key keeps `x_timestamp` apart. */
    private fun valueStart(head: String, key: String): Int {
        val marker = "\"$key\""
        var at = head.indexOf(marker)
        while (at >= 0) {
            var i = at + marker.length
            while (i < head.length && head[i] == ' ') i++
            if (i < head.length && head[i] == ':') {
                i++
                while (i < head.length && head[i] == ' ') i++
                return i
            }
            at = head.indexOf(marker, at + marker.length)
        }
        return -1
    }

    private fun number(head: String, key: String): String? {
        val start = valueStart(head, key)
        if (start < 0) return null
        var end = start
        while (end < head.length && (head[end].isDigit() || head[end] in NUMBER_CHARS)) end++
        return head.substring(start, end).takeIf { it.isNotEmpty() }
    }

    private fun text(head: String, key: String): String? {
        val start = valueStart(head, key)
        if (start < 0 || start >= head.length || head[start] != '"') return null
        val end = head.indexOf('"', start + 1)
        return if (end > start) head.substring(start + 1, end) else null
    }

    private val NUMBER_CHARS = setOf('-', '+', '.', 'e', 'E')
}
