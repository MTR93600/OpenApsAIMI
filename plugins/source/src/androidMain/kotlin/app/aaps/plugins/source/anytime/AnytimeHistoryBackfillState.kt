package app.aaps.plugins.source.anytime

import java.util.ArrayDeque
import kotlin.math.max
import kotlin.math.min

internal object AnytimeHistoryBackfillState {
    private const val UP_TO_DATE_COOLDOWN_MS = 20_000L
    private const val HISTORY_RETRY_DELAY_MS = 3_000L
    private const val MAX_DEFERRED_HISTORY_POINTS = 256
    private const val CT5_DEFAULT_READ_INTERVAL_MS = 3L * 60L * 1000L
    private const val CT5_HISTORY_SETTLE_MS = 4_000L
    private const val CT5_MAX_RECONNECT_GAP_IDS = 120
    private const val CT5_GAP_BATCH_SIZE = 20

    internal data class GapRange(val fromId: Int, val stopBeforeId: Int)

    internal class Ct5HistoryHealth {
        private var currentSessionKey: Int = -1
        private var currentSessionPulls: Int = 0
        private var currentSessionEmptyPulls: Int = 0
        private var currentSessionPoints: Int = 0
        private var currentSessionAllDuplicatePulls: Int = 0
        private var consecutiveUnhealthySessions: Int = 0
        private var lastUnhealthySessionKey: Int = -1
        private var lastUnhealthySessionAtMs: Long = 0L

        fun onSessionStart(sessionKey: Int) {
            if (currentSessionKey == sessionKey) return
            currentSessionKey = sessionKey
            currentSessionPulls = 0
            currentSessionEmptyPulls = 0
            currentSessionPoints = 0
            currentSessionAllDuplicatePulls = 0
        }

        fun recordBatch(pointsReturned: Int, importedPoints: Int, isNewRange: Boolean) {
            currentSessionPulls++
            currentSessionPoints += pointsReturned
            if (pointsReturned == 0) {
                currentSessionEmptyPulls++
            } else if (isNewRange && importedPoints == 0) {
                currentSessionAllDuplicatePulls++
            }
        }

        fun onSessionEnd(sessionKey: Int, nowMs: Long): Boolean {
            if (currentSessionKey != sessionKey) return false
            val unhealthy = currentSessionPulls >= 2 &&
                currentSessionPoints == 0 &&
                currentSessionEmptyPulls >= 2
            val onlyDuplicates = isNewRangeDuplicateLoop()
            currentSessionKey = -1
            currentSessionPulls = 0
            currentSessionEmptyPulls = 0
            currentSessionPoints = 0
            currentSessionAllDuplicatePulls = 0
            if (unhealthy || onlyDuplicates) {
                consecutiveUnhealthySessions++
                lastUnhealthySessionKey = sessionKey
                lastUnhealthySessionAtMs = nowMs
                return true
            }
            if (currentSessionPoints > 0 || importedPointsObserved()) {
                consecutiveUnhealthySessions = 0
            }
            return false
        }

        private fun isNewRangeDuplicateLoop(): Boolean =
            currentSessionAllDuplicatePulls >= 2 && currentSessionPoints > 0

        private fun importedPointsObserved(): Boolean = false

        fun shouldSuppressPull(sessionKey: Int, nowMs: Long): Boolean {
            if (consecutiveUnhealthySessions < 2) return false
            if (lastUnhealthySessionKey == sessionKey) return false
            return (nowMs - lastUnhealthySessionAtMs) < 5L * 60L * 1000L
        }

        fun reset() {
            currentSessionKey = -1
            currentSessionPulls = 0
            currentSessionEmptyPulls = 0
            currentSessionPoints = 0
            currentSessionAllDuplicatePulls = 0
            consecutiveUnhealthySessions = 0
            lastUnhealthySessionKey = -1
            lastUnhealthySessionAtMs = 0L
        }
    }

    internal class Ct5GapFailureTracker {
        private var failedFromId: Int = -1
        private var failedStopBeforeId: Int = -1
        private var failures: Int = 0

        fun recordFailure(fromId: Int, stopBeforeId: Int, maxAttempts: Int = 3): Boolean {
            if (fromId < 0 || stopBeforeId <= fromId) return false
            if (failedFromId == fromId && failedStopBeforeId == stopBeforeId) {
                failures++
            } else {
                failedFromId = fromId
                failedStopBeforeId = stopBeforeId
                failures = 1
            }
            return failures >= maxAttempts
        }

        fun recordProgress() {
            failedFromId = -1
            failedStopBeforeId = -1
            failures = 0
        }

        fun clear() {
            recordProgress()
        }
    }

    internal data class PendingImport(
        val record: AnytimeComputedRecord,
        val highPriority: Boolean,
    )

    private var lastUpToDateAtMs: Long = 0L
    private var lastUpToDateHeadId: Int = -1
    private var lastHistoryPullAtMs: Long = 0L
    private var lastHistoryPullId: Int = -1
    private var lastHistoryPullSessionKey: Int = -1
    private val deferredImports = ArrayDeque<PendingImport>()
    private var importedCount: Int = 0
    private var skippedDuplicateCount: Int = 0
    private var lastError: String? = null
    private var lastErrorAtMs: Long = 0L

    fun markUpToDate(nowMs: Long, headId: Int) {
        lastUpToDateAtMs = nowMs
        lastUpToDateHeadId = headId
    }

    fun isUpToDateCooldownActive(nowMs: Long, currentHeadId: Int): Boolean {
        if (lastUpToDateAtMs <= 0L) return false
        if (currentHeadId > lastUpToDateHeadId) {
            clearUpToDateCooldown()
            return false
        }
        return (nowMs - lastUpToDateAtMs) < UP_TO_DATE_COOLDOWN_MS
    }

    fun clearUpToDateCooldown() {
        lastUpToDateAtMs = 0L
        lastUpToDateHeadId = -1
    }

    fun shouldThrottleHistoryPull(
        nowMs: Long,
        nextId: Int,
        sessionKey: Int,
    ): Boolean {
        if (lastHistoryPullAtMs <= 0L) return false
        if (sessionKey != lastHistoryPullSessionKey) return false
        if (nextId != lastHistoryPullId) return false
        return (nowMs - lastHistoryPullAtMs) < HISTORY_RETRY_DELAY_MS
    }

    fun recordHistoryPull(nowMs: Long, nextId: Int, sessionKey: Int) {
        lastHistoryPullAtMs = nowMs
        lastHistoryPullId = nextId
        lastHistoryPullSessionKey = sessionKey
    }

    fun clearHistoryPullThrottle() {
        lastHistoryPullAtMs = 0L
        lastHistoryPullId = -1
        lastHistoryPullSessionKey = -1
    }

    fun sanitizeStoredGlucoseIdOnRollback(
        storedLastId: Int,
        incomingId: Int,
        storedStartMs: Long,
        nowMs: Long,
        intervalMs: Long = CT5_DEFAULT_READ_INTERVAL_MS,
    ): Int {
        if (storedLastId < 0 || incomingId < 0) return storedLastId
        if (incomingId >= storedLastId) return storedLastId
        val gap = storedLastId - incomingId
        if (gap <= 12) return incomingId
        if (storedStartMs > 0L && nowMs > storedStartMs) {
            val maxPossibleByClock = ((nowMs - storedStartMs) / max(60_000L, intervalMs)).toInt() + 5
            if (storedLastId > maxPossibleByClock) {
                return incomingId
            }
        }
        return storedLastId
    }

    fun shouldReanchorTimeline(
        existingTimelineStartMs: Long,
        existingSensorStartMs: Long,
        incomingId: Int,
        nowMs: Long,
        intervalMs: Long = CT5_DEFAULT_READ_INTERVAL_MS,
    ): Boolean {
        if (incomingId < 0 || nowMs <= 0L) return false
        val anchor = if (existingTimelineStartMs > 0L) existingTimelineStartMs else existingSensorStartMs
        if (anchor <= 0L) return true
        val elapsedSinceAnchor = nowMs - anchor
        if (elapsedSinceAnchor < -10L * 60_000L) return true
        val expectedIdAtAnchor = (elapsedSinceAnchor / max(60_000L, intervalMs)).toInt()
        return incomingId > expectedIdAtAnchor + 180
    }

    fun restoredTimelineStartMs(
        existingTimelineStartMs: Long,
        existingSensorStartMs: Long,
        lastGlucoseId: Int,
        nowMs: Long,
        intervalMs: Long = CT5_DEFAULT_READ_INTERVAL_MS,
    ): Long {
        if (existingTimelineStartMs > 0L) return existingTimelineStartMs
        if (existingSensorStartMs > 0L) return existingSensorStartMs
        if (lastGlucoseId >= 0 && nowMs > 0L) {
            return nowMs - (lastGlucoseId.toLong() * max(60_000L, intervalMs))
        }
        return 0L
    }

    fun isCt5HistoryLinkSettled(
        sessionConnectedAtMs: Long,
        nowMs: Long,
        settleMs: Long = CT5_HISTORY_SETTLE_MS,
    ): Boolean {
        if (sessionConnectedAtMs <= 0L) return false
        return (nowMs - sessionConnectedAtMs) >= settleMs
    }

    fun ct5ReconnectGap(
        previousHighestId: Int,
        currentLiveId: Int,
        maxGapIds: Int = CT5_MAX_RECONNECT_GAP_IDS,
    ): GapRange? {
        if (previousHighestId < 0 || currentLiveId <= previousHighestId + 1) return null
        val gapSize = currentLiveId - previousHighestId
        if (gapSize > maxGapIds) {
            val boundedFrom = max(previousHighestId + 1, currentLiveId - maxGapIds)
            return GapRange(fromId = boundedFrom, stopBeforeId = currentLiveId)
        }
        return GapRange(fromId = previousHighestId + 1, stopBeforeId = currentLiveId)
    }

    fun ct5RemainingGap(
        gapFromId: Int,
        gapStopBeforeId: Int,
        highestImportedId: Int,
        resolvedIds: Set<Int>,
        skippedIds: Set<Int>,
    ): GapRange? {
        if (gapFromId < 0 || gapStopBeforeId <= gapFromId) return null
        var start = max(gapFromId, highestImportedId + 1)
        while (start < gapStopBeforeId && (start in resolvedIds || start in skippedIds)) {
            start++
        }
        if (start >= gapStopBeforeId) return null
        var end = start
        while (end < gapStopBeforeId && end !in resolvedIds && end !in skippedIds) {
            end++
        }
        return if (end > start) GapRange(fromId = start, stopBeforeId = end) else null
    }

    fun ct5GapAfterBatch(
        currentGap: GapRange?,
        batchRecords: List<AnytimeComputedRecord>,
        highestImportedId: Int,
        resolvedIds: Set<Int>,
        skippedIds: Set<Int>,
    ): GapRange? {
        if (currentGap == null) return null
        val maxBatchId = batchRecords.maxOfOrNull { it.glucoseId } ?: -1
        val nextHighest = max(highestImportedId, maxBatchId)
        return ct5RemainingGap(
            gapFromId = currentGap.fromId,
            gapStopBeforeId = currentGap.stopBeforeId,
            highestImportedId = nextHighest,
            resolvedIds = resolvedIds,
            skippedIds = skippedIds,
        )
    }

    fun ct5MergeGap(existing: GapRange?, incoming: GapRange?): GapRange? {
        if (existing == null) return incoming
        if (incoming == null) return existing
        if (incoming.stopBeforeId <= existing.fromId || existing.stopBeforeId <= incoming.fromId) {
            return if (incoming.fromId > existing.fromId) incoming else existing
        }
        return GapRange(
            fromId = min(existing.fromId, incoming.fromId),
            stopBeforeId = max(existing.stopBeforeId, incoming.stopBeforeId),
        )
    }

    fun ct5NewestMissingRange(
        highestImportedId: Int,
        currentLiveId: Int,
        resolvedIds: Set<Int>,
        skippedIds: Set<Int>,
        batchSize: Int = CT5_GAP_BATCH_SIZE,
    ): GapRange? {
        if (currentLiveId <= 0) return null
        val lowerBound = max(0, highestImportedId + 1)
        if (currentLiveId < lowerBound) return null
        val missing = ArrayList<Int>()
        for (id in lowerBound..currentLiveId) {
            if (id !in resolvedIds && id !in skippedIds) {
                missing.add(id)
            }
        }
        if (missing.isEmpty()) return null
        val sliceStart = max(0, missing.size - max(1, batchSize))
        val slice = missing.subList(sliceStart, missing.size)
        return GapRange(fromId = slice.first(), stopBeforeId = slice.last() + 1)
    }

    fun enqueueImport(record: AnytimeComputedRecord, highPriority: Boolean = false) {
        if (deferredImports.size >= MAX_DEFERRED_HISTORY_POINTS) {
            deferredImports.pollFirst()
        }
        val item = PendingImport(record = record, highPriority = highPriority)
        if (highPriority) {
            deferredImports.addFirst(item)
        } else {
            deferredImports.addLast(item)
        }
    }

    fun pollNextImport(): PendingImport? = deferredImports.pollFirst()

    fun pendingImportCount(): Int = deferredImports.size

    fun recordImported() {
        importedCount++
    }

    fun recordSkippedDuplicate() {
        skippedDuplicateCount++
    }

    fun recordError(message: String, nowMs: Long) {
        lastError = message
        lastErrorAtMs = nowMs
    }

    fun clearError() {
        lastError = null
        lastErrorAtMs = 0L
    }

    fun diagnosticsSummary(): String =
        "imported=$importedCount dupSkipped=$skippedDuplicateCount pending=${deferredImports.size}" +
            (lastError?.let { " lastErr=$it@$lastErrorAtMs" } ?: "")

    fun resetSessionState() {
        clearUpToDateCooldown()
        clearHistoryPullThrottle()
        deferredImports.clear()
    }

    internal object BleWriteQueuePriority {
        const val CRITICAL_AUTH_AND_ACK = 100
        const val TIME_AND_CALIBRATION = 80
        const val LIVE_PULL = 60
        const val HISTORY_SERIES = 40
        const val MAINTENANCE = 20
    }
}