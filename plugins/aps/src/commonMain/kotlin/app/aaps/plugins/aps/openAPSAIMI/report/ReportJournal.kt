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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Technical problems the report counts per day. */
enum class ReportHealthKind {

    /** A loop tick ran. The base the other counts are compared with. */
    TICK,

    /** The UAM model is neither loaded nor present as a file: its dose is 0 on this tick. */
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
 * The loop tick never waits for a file: each call puts one message in a queue (512, the oldest dropped when full) and
 * one coroutine on the IO dispatcher handles them in order. So the health counters are only touched by that one
 * coroutine, whatever thread counts. Every call is safe to make from the tick: it never throws.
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

    private sealed interface Message {

        class Line(val fileName: String, val text: String) : Message
        class Count(val kind: ReportHealthKind, val nowMs: Long, val zone: TimeZone) : Message
    }

    private val queue = Channel<Message>(capacity = QUEUE_SIZE, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val mealEdges = MealModeEdges()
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
                runCatching {
                    when (message) {
                        is Message.Line  -> storage.appendText(storage.file(message.fileName), message.text + "\n")
                        is Message.Count -> health.add(message.kind, message.nowMs, message.zone)?.forEach { line ->
                            storage.appendText(storage.file(HEALTH_FILE), line + "\n")
                        }
                    }
                }
            }
        }
    }

    /**
     * The dose this tick decided and which channel owned it. Called once per tick, after every cap.
     *
     * @param originOwner the channel that started the dose (`LegacyMealModes`, `MealAdvisor`, `GlobalAIMI`, ...)
     * @param finalOwner the channel that set its final amount
     */
    fun bolusIntent(timeMs: Long, originOwner: String, finalOwner: String, units: Double) = safely {
        if (!units.isFinite() || units <= 0.0) return@safely
        queue.trySend(
            Message.Line(BOLUS_INTENT_FILE, buildJsonObject {
                put("t", timeMs); put("owner", originOwner); put("final", finalOwner); put("u", units)
            }.toString())
        )
    }

    /**
     * The meal modes active on this tick, by keyword, with the minutes since their note (`-1` when unknown). A mode
     * that was not active on the tick before is written once as a start. So a start is "seen active at a tick": a
     * mode that starts and stops between two ticks, or while the loop does not run, is not seen, and a second note of
     * the same kind while the first is still active is not a new start. Called from the tick only.
     */
    fun mealModes(nowMs: Long, active: Map<String, Long>) = safely {
        mealEdges.starts(nowMs, active).forEach { (kind, startMs) ->
            queue.trySend(Message.Line(MEAL_MODES_FILE, buildJsonObject { put("t", startMs); put("kind", kind); put("seen", nowMs) }.toString()))
        }
    }

    /** Counts one problem of [kind] now. The day counts are written at most every 30 minutes and at a day change. */
    fun count(kind: ReportHealthKind, nowMs: Long, zone: TimeZone) = safely {
        queue.trySend(Message.Count(kind, nowMs, zone))
    }

    private inline fun safely(block: () -> Unit) {
        runCatching(block)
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

/** Finds the meal modes that start on a tick: active now and not on the tick before. Not thread-safe; one tick at a time. */
internal class MealModeEdges {

    private var previous: Set<String> = emptySet()

    /**
     * @param active keyword to minutes since its note, `-1` when unknown
     * @return keyword to start time in ms, for the modes that were not active before. The start is the time of the
     * note when it is known, so a mode is placed at the minute the user set it, not at the next tick.
     */
    fun starts(nowMs: Long, active: Map<String, Long>): List<Pair<String, Long>> {
        val started = active.filterKeys { it !in previous }.map { (kind, minutes) ->
            kind to if (minutes >= 0) nowMs - minutes * 60_000L else nowMs
        }
        previous = active.keys
        return started
    }
}
