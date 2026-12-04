package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** One decided dose of the loop, with the channel that owned it. */
data class BolusIntent(val timeMs: Long, val originOwner: String, val finalOwner: String, val units: Double)

/** A meal mode that started. */
data class MealModeStart(val timeMs: Long, val kind: String)

/** What one journal file holds: its lines and the time it was created (null when the file does not exist). */
data class JournalContent<T>(val installedAtMs: Long?, val entries: List<T>) {

    /** True when the journal existed for the whole of `[fromMs, ...)`. */
    fun covers(fromMs: Long): Boolean = installedAtMs != null && installedAtMs <= fromMs
}

/**
 * Reads the [ReportJournal] files for the report. A file is parsed once and read again only when it changed, so a
 * 3-month build does not parse it 182 times. Broken lines are skipped.
 */
class ReportJournalReader(private val storage: AimiStorage) {

    private val cache = mutableMapOf<String, Pair<Long?, JournalContent<*>>>()

    fun bolusIntents(): JournalContent<BolusIntent> = read(ReportJournal.BOLUS_INTENT_FILE) { o ->
        BolusIntent(o.long("t"), o.string("owner"), o.string("final"), o.double("u"))
    }

    /** Meal mode starts. A mode seen again after an app restart is kept once (same kind within 2 minutes). */
    fun mealModeStarts(): JournalContent<MealModeStart> {
        val raw = read(ReportJournal.MEAL_MODES_FILE) { o -> MealModeStart(o.long("t"), o.string("kind")) }
        val kept = mutableListOf<MealModeStart>()
        raw.entries.sortedBy { it.timeMs }.forEach { start ->
            val dup = kept.lastOrNull { it.kind == start.kind }?.let { start.timeMs - it.timeMs <= SAME_MODE_MS } == true
            if (!dup) kept += start
        }
        return JournalContent(raw.installedAtMs, kept)
    }

    /**
     * Counts per local day (`yyyy-MM-dd`) and kind. Each app run writes growing counts with its own session: the
     * largest count of a session is its total, and the sessions add up.
     */
    fun healthByDay(): JournalContent<Pair<String, Map<ReportHealthKind, Int>>> {
        data class Line(val day: String, val session: Long, val kind: ReportHealthKind, val n: Int)
        val raw = read(ReportJournal.HEALTH_FILE) { o ->
            Line(o.string("day"), o.long("session"), ReportHealthKind.valueOf(o.string("kind")), o.int("n"))
        }
        val byDay = raw.entries
            .groupBy { it.day }
            .mapValues { (_, lines) ->
                lines.groupBy { it.kind }.mapValues { (_, ofKind) -> ofKind.groupBy { it.session }.values.sumOf { s -> s.maxOf { it.n } } }
            }
        return JournalContent(raw.installedAtMs, byDay.toList())
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> read(fileName: String, parse: (JsonObject) -> T): JournalContent<T> {
        val path = storage.file(fileName)
        if (!storage.exists(path)) return JournalContent(null, emptyList())
        val modified = storage.lastModifiedMs(path)
        cache[fileName]?.let { (at, content) -> if (at != null && at == modified) return content as JournalContent<T> }
        var installed: Long? = null
        val entries = mutableListOf<T>()
        storage.forEachLine(path) { line ->
            runCatching {
                val o = Json.parseToJsonElement(line).jsonObject
                val at = o["installed"]?.jsonPrimitive?.long
                if (at != null) installed = minOf(installed ?: at, at) else entries += parse(o)
            }
        }
        // Lines older than the `installed` line can exist when the retention cut the file: the oldest line still tells
        // from when the journal is complete.
        val firstEntry = entries.firstOrNull()
        val content = JournalContent(installed ?: firstEntry?.let { timeOf(it) }, entries.toList())
        cache[fileName] = modified to content
        return content
    }

    private fun timeOf(entry: Any?): Long? = when (entry) {
        is BolusIntent    -> entry.timeMs
        is MealModeStart -> entry.timeMs
        else              -> null
    }

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
    private fun JsonObject.long(key: String): Long = getValue(key).jsonPrimitive.long
    private fun JsonObject.int(key: String): Int = getValue(key).jsonPrimitive.int
    private fun JsonObject.double(key: String): Double = getValue(key).jsonPrimitive.double

    private companion object {

        const val SAME_MODE_MS = 2L * 60_000L
    }
}
