package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** Technical problems the report counts per day. */
enum class ReportHealthKind {

    /** A loop tick ran. The base the other counts are compared with. */
    TICK,

    /**
     * The UAM model was neither loaded nor present as a file: its dose was 0 on this tick. No tick writes this
     * kind any more: since 2026-12-09 the model is a pure function inside the app and is always there. The kind
     * stays so that the journal lines of older days can still be read and shown.
     */
    UAM_MODEL_MISSING,

    /** The WCycle CSV could not be written. */
    WCYCLE_CSV_FAIL,

    /** No physiological data (Health Connect or HealthKit). Counted per check, so show it as a count, not a share of ticks. */
    PHYSIO_NO_DATA,

    /** A loop tick stopped with an error. Such a tick is not in [TICK]: show it as its own count. */
    TICK_ABORTED
}

/**
 * The journals the report needs and that nothing else keeps: what kind of bolus the loop decided, when a meal mode
 * started, and the technical problems of each day. Written for the report only; nothing in the dosing reads them.
 *
 * This is the shell side of the journal. The tick writes nothing: it gives back records (see [ReportRecords]), and the
 * shell hands each of them to [record] after the tick.
 *
 * The caller never waits for a file: each call puts one message in a queue (512, the oldest dropped when full) and
 * one coroutine on the IO dispatcher handles them in order. So the health counters are only touched by that one
 * coroutine, whatever thread gives the records. [record] never throws.
 *
 * When the journal starts, each file that does not exist yet gets an `installed` line with [startedAtMs]. The report
 * uses it to know from when the journal is complete: a day before it has no journal, which is not the same as
 * "nothing happened".
 *
 * @param startedAtMs when this journal started; also the session of the health counts of this app run
 */
class ReportJournal(
    private val storage: AimiStorage,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + aapsIoDispatcher),
    private val startedAtMs: Long = 0L
) {

    private class Message(val stream: String, val payload: JsonObject)

    private val queue = Channel<Message>(capacity = QUEUE_SIZE, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val health = HealthCounters()

    init {
        scope.launch {
            runCatching {
                listOf(BOLUS_INTENT_FILE, MEAL_MODES_FILE, HEALTH_FILE).forEach { name ->
                    val path = storage.file(name)
                    if (!storage.exists(path)) storage.appendText(path, buildJsonObject { put("installed", startedAtMs) }.toString() + "\n")
                }
            }
            for (message in queue) {
                runCatching { write(message) }
            }
        }
    }

    /**
     * Takes one record of a tick for the journal.
     *
     * @param stream one of the streams of [ReportRecords]
     * @param payload the values of the record, as [ReportRecords] made them
     * @return false when [stream] is not a stream of this journal: nothing is written then
     */
    fun record(stream: String, payload: JsonObject): Boolean {
        if (stream !in ReportRecords.STREAMS) return false
        runCatching { queue.trySend(Message(stream, payload)) }
        return true
    }

    /**
     * Writes one record. A line record is written as it is: its payload is the line. A health record is one count:
     * the day counts are written at most every 30 minutes and at a day change, with the time and the zone the record
     * carries, which are those of its tick.
     */
    private fun write(message: Message) {
        when (message.stream) {
            ReportRecords.BOLUS_INTENT    -> storage.appendText(storage.file(BOLUS_INTENT_FILE), message.payload.toString() + "\n")
            ReportRecords.MEAL_MODE_START -> storage.appendText(storage.file(MEAL_MODES_FILE), message.payload.toString() + "\n")
            ReportRecords.HEALTH          -> {
                val kind = ReportHealthKind.valueOf(message.payload.getValue(ReportRecords.HEALTH_KIND).jsonPrimitive.content)
                val nowMs = message.payload.getValue(ReportRecords.HEALTH_TIME).jsonPrimitive.long
                val zone = TimeZone.of(message.payload.getValue(ReportRecords.HEALTH_ZONE).jsonPrimitive.content)
                health.add(kind, nowMs, zone)?.forEach { line -> storage.appendText(storage.file(HEALTH_FILE), line + "\n") }
            }
        }
    }

    /** Counts per day, flushed as one line per kind with the counts of this app run (see [startedAtMs]). */
    private inner class HealthCounters {

        private var day: String? = null
        private val counts = mutableMapOf<ReportHealthKind, Int>()
        private var lastFlushMs = 0L

        fun add(kind: ReportHealthKind, nowMs: Long, zone: TimeZone): List<String>? {
            val today = Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(zone).date.toString()
            val flushed = mutableListOf<String>()
            if (day != null && day != today) {
                flushed += lines(nowMs)
                counts.clear()
            }
            day = today
            counts[kind] = (counts[kind] ?: 0) + 1
            if (nowMs - lastFlushMs >= HEALTH_FLUSH_MS || nowMs < lastFlushMs) {
                flushed += lines(nowMs)
                lastFlushMs = nowMs
            }
            return flushed.takeIf { it.isNotEmpty() }
        }

        private fun lines(nowMs: Long): List<String> = counts.map { (kind, n) ->
            buildJsonObject {
                put("t", nowMs); put("day", day); put("session", startedAtMs); put("kind", kind.name); put("n", n)
            }.toString()
        }
    }

    companion object {

        const val BOLUS_INTENT_FILE = "AIMI_Report_bolus_intent_v1.jsonl"
        const val MEAL_MODES_FILE = "AIMI_Report_meal_modes_v1.jsonl"
        const val HEALTH_FILE = "AIMI_Report_health_v1.jsonl"

        private const val QUEUE_SIZE = 512
        private const val HEALTH_FLUSH_MS = 30L * 60L * 1000L
    }
}
