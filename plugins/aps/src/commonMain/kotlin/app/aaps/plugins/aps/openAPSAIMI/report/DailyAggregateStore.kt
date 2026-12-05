package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import kotlinx.datetime.LocalDate

/**
 * The stored days of the report: one JSON line per local day in [FILE_NAME], sorted by date, at most [MAX_DAYS].
 *
 * The file is a cache. Losing it costs one slow first report, never a wrong number: a line that cannot be read is
 * skipped and its day is built again from the database.
 *
 * Not thread-safe: `ReportRepository` calls it under its lock.
 */
class DailyAggregateStore(private val storage: AimiStorage) {

    private val path get() = storage.file(FILE_NAME)

    fun load(): Map<LocalDate, DayAggregate> {
        if (!storage.exists(path)) return emptyMap()
        val days = mutableMapOf<LocalDate, DayAggregate>()
        storage.forEachLine(path) { line -> if (line.isNotBlank()) DayAggregateJson.decode(line)?.let { days[it.date] = it } }
        return days
    }

    /** Writes [days], newest [MAX_DAYS] only. Returns false when the file could not be written. */
    fun save(days: Collection<DayAggregate>): Boolean {
        val text = days.sortedBy { it.date }.takeLast(MAX_DAYS).joinToString(separator = "\n", postfix = "\n") { DayAggregateJson.encode(it) }
        return storage.replaceText(path, text)
    }

    companion object {

        const val FILE_NAME = "AIMI_Report_days_v1.jsonl"

        /**
         * The longest period and the period before it, plus a few days. Each day holds its full histogram in memory
         * (about 35 kB), so this also bounds the memory of the report to about 7 MB.
         */
        const val MAX_DAYS = 2 * 91 + 8
    }
}
