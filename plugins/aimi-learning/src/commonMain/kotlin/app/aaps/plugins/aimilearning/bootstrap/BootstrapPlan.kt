// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import kotlin.math.max
import kotlin.math.min

/** The start situation of one host (spec 6 section 5 bis.1). */
enum class StartSituation {

    /** History of the host is at least [BootstrapPlan.ENOUGH_DEPTH_DAYS] days deep. */
    ENOUGH_HISTORY,

    /** Some history, less than [BootstrapPlan.ENOUGH_DEPTH_DAYS] days (`insufficientDepth`). */
    SHORT_HISTORY,

    /** No stored run of the host at all: the slow path (collection, then shadow). */
    START_FROM_ZERO,
}

/** What the database holds for one host before the import. */
data class HostHistory(
    val hostId: String,
    val storedRuns: Int,
    val firstRunMs: Long?,
    val lastRunMs: Long?,
    /** (last - first), at most [BootstrapPlan.MAX_DEPTH_DAYS] days (spec 1 section 6.1). 0 without runs. */
    val depthDays: Double,
    val start: StartSituation,
)

/** One time window of runs read and written together: one read, one write transaction per host. */
data class BootstrapBatch(val fromMs: Long, val toMs: Long)

/** The window and the batches of one import (spec 1 sections 3.2 R1 and 6.1). */
data class BootstrapWindow(val startMs: Long, val endMs: Long, val batches: List<BootstrapBatch>)

object BootstrapPlan {

    private const val MINUTE_MS = 60_000L
    const val DAY_MS = 24 * 60 * MINUTE_MS

    /** No tick of the last 45 minutes: its outcome window is not closed yet (R1). */
    const val END_MARGIN_MS = 45 * MINUTE_MS
    const val MAX_WINDOW_DAYS = 90
    const val MAX_DEPTH_DAYS = 186.0
    const val ENOUGH_DEPTH_DAYS = 30.0

    /** One day of runs per batch: about 288 runs, enough to keep the memory small. */
    const val BATCH_MS = DAY_MS

    /** The history of every V1 host, from the stored spans of each algorithm. */
    fun hostHistories(spans: List<StoredApsSpan>): List<HostHistory> = BootstrapHosts.ALL.map { hostId ->
        val own = spans.filter { BootstrapHosts.hostIdFor(it.algorithm) == hostId && it.count > 0 }
        if (own.isEmpty()) return@map HostHistory(hostId, 0, null, null, 0.0, StartSituation.START_FROM_ZERO)
        val first = own.minOf { it.firstMs }
        val last = own.maxOf { it.lastMs }
        val depth = min(MAX_DEPTH_DAYS, (last - first).toDouble() / DAY_MS)
        HostHistory(
            hostId = hostId,
            storedRuns = own.sumOf { it.count },
            firstRunMs = first,
            lastRunMs = last,
            depthDays = depth,
            start = if (depth >= ENOUGH_DEPTH_DAYS) StartSituation.ENOUGH_HISTORY else StartSituation.SHORT_HISTORY,
        )
    }

    /**
     * windowEnd = now - 45 min, windowStart = max(first run of a V1 host, windowEnd - 90 days).
     * Null when no V1 host has a run before windowEnd.
     */
    fun window(hosts: List<HostHistory>, nowMs: Long): BootstrapWindow? {
        val end = nowMs - END_MARGIN_MS
        val first = hosts.mapNotNull { it.firstRunMs }.minOrNull() ?: return null
        val start = max(first, end - MAX_WINDOW_DAYS * DAY_MS)
        if (start >= end) return null
        val batches = mutableListOf<BootstrapBatch>()
        var from = start
        while (from < end) {
            val to = min(end, from + BATCH_MS)
            batches += BootstrapBatch(from, to)
            from = to
        }
        return BootstrapWindow(start, end, batches)
    }

    /**
     * F3 (spec 1 section 3.2 R5): runs of the same time are one tick; the run with the smallest id is
     * kept. Returns the kept runs, oldest first, and how many were dropped.
     */
    fun deduplicate(runs: List<StoredApsRun>): Pair<List<StoredApsRun>, Int> {
        val kept = runs.groupBy { it.timestamp }.values.map { group -> group.minBy { it.id } }.sortedBy { it.timestamp }
        return kept to (runs.size - kept.size)
    }
}
