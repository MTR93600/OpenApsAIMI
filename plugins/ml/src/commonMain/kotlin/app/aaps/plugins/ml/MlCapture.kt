// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlMealSignal
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleCompletion
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.cap.AdjustmentCap
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.enrich.NativeSampleEnricher
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.sample.PendingSampleBuffer
import app.aaps.plugins.aimilearning.tdd.TreatmentTdd
import app.aaps.plugins.aimilearning.training.TrainingRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * Records the ticks of the hosts and writes them as samples (spec 5 section 1.1, spec 6 section 2).
 *
 * On the tick ([record], [recordFinal]) only memory work happens, under one lock: no I/O, no
 * waiting, no exception that can reach the host. All writing runs in one coroutine on [scope].
 *
 * Each row is written in two steps:
 * 1. Pending row. Every tick taken wakes the writer. The writer waits [INSERT_GROUP_MS], so the
 *    final SMB that the host reports right after its tick ([recordFinal]) is written with the row in
 *    most cases, and the ticks of these seconds go in one insert. The row has no result yet
 *    (`resolvedAtMs` null), so it is in no counter and in no corpus.
 * 2. Completion, exactly once. The tick also waits in memory until the BG at +30 min is known (at
 *    most 45 min, [PendingSampleBuffer]). The resolved ticks then stay in memory until there are
 *    [FLUSH_COUNT] of them or the oldest one has waited [FLUSH_AFTER_MS] (decided on the [record]
 *    path, from [now]: no timer). For each such batch the writer reads the history once from
 *    [historySource], over the window of the whole batch, adds the fields the host does not send
 *    (TDD, last carb age, context, filters, corpus flag, see [NativeSampleEnricher]) and completes
 *    the rows with [MlSampleStore.completeSamples]: result fields only, and only on a row that is
 *    still pending. Without batching, every loop run read 7 days of history and computed the TDD
 *    again. A resolved tick that has no row (its insert failed) is written whole, already resolved.
 *
 * At most [MAX_SAMPLES_IN_MEMORY] resolved ticks wait in memory (held and queued together); when
 * there are more, one is dropped. The writer first drops the oldest tick that has a pending row:
 * the row stays in the table, the next table scan completes it, and the tick is counted in
 * [droppedFromQueue]. Only when no tick in memory has a row does it drop the oldest tick without
 * one. If that tick still waits for its insert, the insert decides: a row written makes it a
 * dropped tick, a failed insert makes it lost. A tick that cannot get a row any more (its insert
 * failed, or it was cut from [toInsert]) is lost for good and counted in [lostFromMemory].
 *
 * Table scan: when the writer starts, and then at least every [SCAN_EVERY_MS], even when no tick
 * comes (the writer sleeps until a tick wakes it or the scan is due), it reads the pending
 * native rows that memory does not hold (left by a process that died, by a failed completion, or by
 * the memory bound). A row whose outcome window is closed is completed with the outcome rule of the
 * live path ([PendingSampleBuffer], fed with the stored CGM readings) and the same enrichment. A row
 * older than [MAX_COMPLETION_AGE_MS] is resolved with an unknown result, without reading the
 * history, so no row stays pending for ever.
 *
 * Known limit: when the process dies, what is in memory is lost, but the rows are not. A pending row
 * is completed by the next scan. Only a tick that was not on disk yet (the last [INSERT_GROUP_MS])
 * is lost, and the final SMB of a tick whose host reported it after the insert: such a row keeps an
 * unknown delivered SMB and stays out of the corpora. It is a hole in the corpus, never a dose risk.
 *
 * A failed read or write is counted; three failures in a row pause the capture (no new tick is
 * taken) for six hours. The status screen shows this ([health]).
 */
class MlCapture(
    private val store: MlSampleStore,
    private val historySource: MlHistorySource,
    private val scope: CoroutineScope,
    private val isEnabled: () -> Boolean,
    private val now: () -> Long,
    private val utcOffsetAt: (Long) -> Long,
    private val timeZone: () -> TimeZone,
    private val logError: (String) -> Unit,
) {

    private val lock = AapsLock()
    private val buffers = mutableMapOf<String, PendingSampleBuffer<CapturedTick>>()

    /** Time of the last tick taken per host, so a tick gives one sample even when it is recorded twice. */
    private val lastTickByHost = mutableMapOf<String, Long>()

    /** The last tick recorded for each host, so a reference reported later in the tick finds it (D7-19). Under `lock`. */
    private val lastCapturedByHost = mutableMapOf<String, CapturedTick>()

    /** Ticks taken and not given to the writer yet as pending rows, oldest first. */
    private val toInsert = ArrayDeque<CapturedTick>()

    /** The ticks the writer inserts now, or null. Under [lock]. */
    private var inserting: List<CapturedTick>? = null

    /** Resolved ticks not yet sent to the writer, oldest first. */
    private val held = ArrayDeque<ResolvedTick>()

    /** When the oldest tick of [held] came in (from [now]). */
    private var heldSinceMs = 0L

    /** Batches sent to the writer and not yet taken by it, oldest first. */
    private val queued = ArrayDeque<ArrayDeque<ResolvedTick>>()

    /** The batch the writer completes now, or null. Under [lock]. */
    private var writing: List<ResolvedTick>? = null

    /** Wakes the writer. Conflated: the writer empties its queues each time it wakes. */
    private val wakeUp = Channel<Unit>(Channel.CONFLATED)

    /** When the writer scans the table for pending rows next (from [now]). Under [lock]. */
    private var nextScanMs = 0L

    private var consecutiveWriteFailures = 0
    private var suspendedUntilMs = 0L
    private var lastWriteOkMs: Long? = null

    /** True once [recheckTddFilter] went through in this process. Read and written by the writer only. */
    private var tddRecheckDone = false

    /** Failed reads and writes since start. Under [lock]. Shown on the status screen ([health]). */
    private var writeFailures = 0L

    /** Resolved ticks taken out of memory because too many were waiting, with a pending row that a table scan completes. Under [lock]. */
    private var droppedFromQueue = 0L

    /** Resolved ticks taken out of memory because too many were waiting, with no row: never saved. Under [lock]. */
    private var lostFromMemory = 0L

    init {
        scope.launch { writeLoop() }
    }

    /** Ticks waiting for their outcome in memory, for [hostId]. */
    fun pendingCount(hostId: String): Int = lock.withLock { buffers[hostId]?.size ?: 0 }

    /**
     * The time of the oldest tick of [hostId] whose final row is not in the table yet: a tick in
     * memory (not inserted yet, waiting for its outcome, held, queued or being completed), or a
     * pending row in the table (for example one left by a process that died). Null when there is
     * none. The shadow evaluation does not judge ticks from this time on, because their final rows
     * may still come. Memory is read before the table, so a tick that moves from memory to the table
     * in between is still seen. Reads the table: off the tick only. When the table cannot be read the
     * answer is 0: every tick counts as not written, and the evaluation waits (the safe side).
     */
    suspend fun oldestUnwrittenTickMs(hostId: String): Long? {
        val inMemory = lock.withLock {
            val resolved = held.asSequence() + queued.asSequence().flatten() + (writing?.asSequence() ?: emptySequence())
            val ticks = toInsert.asSequence() + (inserting?.asSequence() ?: emptySequence()) + resolved.map { it.tick }
            listOfNotNull(
                ticks.filter { it.request.hostId == hostId }.minOfOrNull { it.request.timestamp },
                buffers[hostId]?.oldestTimestamp,
            ).minOrNull()
        }
        val inTable = try {
            store.oldestPendingMs(hostId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("AIMI_ML pending rows read failed: ${e.message}")
            return 0L
        }
        return listOfNotNull(inMemory, inTable).minOrNull()
    }

    /** Resolved ticks in memory that the writer has not taken yet (held and queued). */
    fun samplesInMemory(): Int = lock.withLock { samplesInMemoryLocked() }

    /** The state of the writer, for the status screen. Memory only: it starts again from zero when the app restarts. */
    fun health(): MlCaptureHealth {
        val nowMs = now()
        return lock.withLock {
            MlCaptureHealth(
                lastWriteOkMs = lastWriteOkMs,
                consecutiveFailures = consecutiveWriteFailures,
                failuresSinceStart = writeFailures,
                pausedUntilMs = suspendedUntilMs.takeIf { it > nowMs },
                droppedFromMemory = droppedFromQueue,
                lostFromMemory = lostFromMemory,
            )
        }
    }

    /**
     * Records the tick of [request]. One sample per tick and host: a second call with the same host
     * and [MlSmbRequest.timestamp] is ignored, so a host that calls both `adjust` and `predictValue`
     * on one tick still gives one sample (the first call wins). Returns true when the tick was taken.
     *
     * [decision] says what decided the dose of the tick and what a VALUE model answered (spec 7
     * section 6). The default is the host baseline alone.
     */
    fun record(request: MlSmbRequest, decision: MlTickDecision = MlTickDecision.BASELINE): Boolean =
        runCatching {
            if (!acceptsCapture(request.hostId)) return false
            val nowMs = now()
            val tick = CapturedTick(request, decision)
            val ready = lock.withLock {
                if (lastTickByHost[request.hostId] == request.timestamp) return false
                lastTickByHost[request.hostId] = request.timestamp
                val buffer = buffers.getOrPut(request.hostId) { PendingSampleBuffer() }
                // The outcome is matched on the time of the reading, not on the time of the run:
                // a run can reuse a reading a few minutes old.
                buffer.offerReading(request.bgTimestamp, request.bgMgdl)
                buffer.add(request.timestamp, tick)
                lastCapturedByHost[request.hostId] = tick
                toInsert.addLast(tick)
                // A tick cut here gets no pending row: it is written whole once it is resolved, and
                // it is lost if memory must drop it before that (or has dropped it already).
                while (toInsert.size > MAX_SAMPLES_IN_MEMORY) {
                    val cut = toInsert.removeFirst()
                    cut.insertDone = true
                    if (cut.droppedFromMemory) lostFromMemory++
                }
                buffer.drainResolved(request.timestamp)
            }
            val resolved = ready.map {
                ResolvedTick(it.payload, it.payload.toSample(it.finalSmbU, it.outcomeBgMgdl, it.outcomeTimestampMs, createdAtMs = nowMs, resolvedAtMs = nowMs))
            }
            lock.withLock { holdAndMaybeFlush(resolved, nowMs) }
            wakeUp.trySend(Unit)
            true
        }.getOrElse {
            logError("AIMI_ML capture failed: ${it.message}")
            false
        }

    /**
     * Spec 7 D7-19: the SMB the host would propose without any plugin model, before its guards (AIMI:
     * TFLite refined by `neuralnetwork5`). Set on the tick of [timestamp] (the last one recorded for the
     * host); on an AIMI row it is stored as `labelSmbU`, the reference of the direct trial.
     */
    fun recordReference(hostId: String, timestamp: Long, referenceSmbU: Double?) {
        runCatching {
            if (!acceptsCapture(hostId)) return
            lock.withLock {
                lastCapturedByHost[hostId]?.takeIf { it.request.timestamp == timestamp }?.referenceSmbU = referenceSmbU.finiteOrNull()
            }
        }.onFailure { logError("AIMI_ML capture failed: ${it.message}") }
    }

    fun recordFinal(hostId: String, timestamp: Long, finalSmbU: Double?) {
        runCatching {
            if (!acceptsCapture(hostId)) return
            lock.withLock {
                buffers[hostId]?.setFinalSmb(timestamp, finalSmbU)
                // Not inserted yet: the pending row gets it too.
                toInsert.lastOrNull { it.request.hostId == hostId && it.request.timestamp == timestamp }?.finalSmbU = finalSmbU
            }
        }.onFailure { logError("AIMI_ML capture failed: ${it.message}") }
    }

    private fun acceptsCapture(hostId: String): Boolean =
        hostId in ACCEPTED_HOSTS && isEnabled() && now() >= lock.withLock { suspendedUntilMs }

    /** Under [lock]. Adds [ticks] to [held], keeps the memory bound, and moves [held] to [queued] when it is time. */
    private fun holdAndMaybeFlush(ticks: List<ResolvedTick>, nowMs: Long) {
        if (ticks.isNotEmpty() && held.isEmpty()) heldSinceMs = nowMs
        held.addAll(ticks)
        while (samplesInMemoryLocked() > MAX_SAMPLES_IN_MEMORY) dropOldestLocked(nowMs)
        if (held.isEmpty()) return
        if (held.size < FLUSH_COUNT && nowMs - heldSinceMs < FLUSH_AFTER_MS) return
        queued.addLast(ArrayDeque(held))
        held.clear()
    }

    private fun samplesInMemoryLocked(): Int = held.size + queued.sumOf { it.size }

    /**
     * Under [lock]. Drops one resolved tick from memory. The oldest ticks are in the oldest queued
     * batch, then in [held]. The oldest tick with a pending row goes first: the next scan completes
     * its row. Without one, the oldest tick that still waits for its insert goes, then the oldest one.
     */
    private fun dropOldestLocked(nowMs: Long) {
        val lists = queued + listOf(held)
        val victim = lists.firstNotNullOfOrNull { list -> list.firstOrNull { it.tick.rowId != null } }
            ?: lists.firstNotNullOfOrNull { list -> list.firstOrNull { !it.tick.insertDone } }
            ?: lists.first { it.isNotEmpty() }.first()
        lists.first { victim in it }.remove(victim)
        queued.removeAll { it.isEmpty() }
        val tick = victim.tick
        when {
            tick.rowId != null -> droppedFromQueue++
            // Its insert runs or waits: it is counted when the insert ends, or as lost when it is cut from toInsert.
            !tick.insertDone   -> tick.droppedFromMemory = true
            else               -> lostFromMemory++
        }
        nextScanMs = minOf(nextScanMs, nowMs + RETRY_SCAN_MS)
    }

    private suspend fun writeLoop() {
        // First what the last process left pending.
        runStep { scanTable() }
        while (true) {
            // Sleeps until a tick wakes the writer or the next scan is due, so the scan also runs
            // when no tick comes. The shortest sleep is INSERT_GROUP_MS: never a busy loop.
            val untilScanMs = lock.withLock { nextScanMs } - now()
            val woken = withTimeoutOrNull(untilScanMs.coerceAtLeast(INSERT_GROUP_MS)) { wakeUp.receive() } != null
            // Groups the small writes of one tick, and lets the final SMB of the host come first.
            if (woken) delay(INSERT_GROUP_MS)
            runStep { insertPending() }
            runStep { completeQueued() }
            runStep { if (now() >= lock.withLock { nextScanMs }) scanTable() }
        }
    }

    /** Runs one step of the writer. An unexpected error is logged, never thrown: the writer must not stop. */
    private suspend fun runStep(step: suspend () -> Unit) {
        try {
            step()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("AIMI_ML capture writer failed: ${e.message}")
        }
    }

    /**
     * Writes the ticks taken since the last insert as pending rows, and keeps their row ids. A tick
     * that memory dropped while it waited for this insert is counted here: dropped when its row was
     * written, lost when it was not.
     */
    private suspend fun insertPending() {
        val ticks = lock.withLock { toInsert.toList().also { toInsert.clear(); inserting = it } }
        var ids: List<Long?>? = null
        try {
            if (ticks.isEmpty()) return
            val finals = lock.withLock { ticks.map { it.finalSmbU } }
            val nowMs = now()
            val samples = ticks.mapIndexed { i, tick -> tick.toSample(finals[i], null, null, createdAtMs = nowMs, resolvedAtMs = null) }
            ids = countFailure("insert", ticks.size, ticks.first().request.timestamp, isWrite = true) { store.insertPendingSamples(samples) }
        } finally {
            lock.withLock {
                inserting = null
                ticks.forEachIndexed { i, tick ->
                    tick.rowId = ids?.getOrNull(i)
                    tick.insertDone = true
                    if (tick.droppedFromMemory) {
                        if (tick.rowId != null) droppedFromQueue++ else lostFromMemory++
                    }
                }
            }
        }
    }

    private suspend fun completeQueued() {
        while (true) {
            val batch = lock.withLock { queued.removeFirstOrNull()?.also { writing = it } } ?: break
            try {
                val done = countFailure("completion", batch.size, batch.first().sample.timestamp, isWrite = true) { completeBatch(batch) }
                // The rows of a failed completion stay pending in the table: the next scan takes them.
                if (done == null) scheduleRetryScan()
            } finally {
                lock.withLock { writing = null }
            }
        }
    }

    /** Off the tick: one history read for the whole batch, then the pure rules for each tick. */
    private suspend fun completeBatch(batch: List<ResolvedTick>) {
        val rowIds = lock.withLock { batch.map { it.tick.rowId } }
        val enriched = enrich(batch.map { it.sample })
        val nowMs = now()
        val completions = enriched.indices.mapNotNull { i -> rowIds[i]?.let { enriched[i].toCompletion(it, nowMs) } }
        val withoutRow = enriched.indices.filter { rowIds[it] == null }.map { enriched[it].copy(createdAtMs = nowMs, resolvedAtMs = nowMs) }
        if (completions.isNotEmpty()) store.completeSamples(completions)
        if (withoutRow.isNotEmpty()) store.insertSamples(withoutRow)
    }

    private fun scheduleRetryScan() {
        val nowMs = now()
        lock.withLock { nextScanMs = minOf(nextScanMs, nowMs + RETRY_SCAN_MS) }
    }

    /**
     * Completes the pending native rows that memory does not hold and whose outcome window is closed.
     * Reads the table page by page. Does nothing while the plugin is off or the capture is paused.
     */
    private suspend fun scanTable() {
        val nowMs = now()
        if (!isEnabled() || nowMs < lock.withLock { suspendedUntilMs }) {
            lock.withLock { nextScanMs = nowMs + SCAN_EVERY_MS }
            return
        }
        val owned = lock.withLock { ownedRowIdsLocked() }
        var youngestOpenMs: Long? = null
        var after: MlSampleRow? = null
        var ok = true
        while (ok) {
            val page = countFailure("scan", 0, nowMs, isWrite = false) { store.loadPendingSamples(after, SCAN_PAGE_ROWS) }
            if (page == null) {
                ok = false
                break
            }
            val (open, closed) = page.filter { it.rowId !in owned }.partition { nowMs - it.sample.timestamp <= PendingSampleBuffer.OUTCOME_MAX_MS }
            open.maxOfOrNull { it.sample.timestamp }?.let { t -> youngestOpenMs = maxOf(youngestOpenMs ?: t, t) }
            for (chunk in closed.chunkedBySpan()) {
                val done = countFailure("completion", chunk.size, chunk.first().sample.timestamp, isWrite = true) { completeFromTable(chunk, nowMs) }
                if (done == null) {
                    ok = false
                    break
                }
            }
            if (page.size < SCAN_PAGE_ROWS) break
            after = page.last()
        }
        // Once per process, the rows that a wrong TDD check left out. Here and not at the writer start:
        // at the start of the app the plugin can still read as off, and the scan is what runs again.
        if (ok && !tddRecheckDone) tddRecheckDone = recheckTddFilter()
        val retryAt = if (ok) null else nowMs + RETRY_SCAN_MS
        // A row still in its outcome window is taken by the scan just after its window closes.
        val openAt = youngestOpenMs?.let { it + PendingSampleBuffer.OUTCOME_MAX_MS + SCAN_MARGIN_MS }
        lock.withLock { nextScanMs = listOfNotNull(nowMs + SCAN_EVERY_MS, retryAt, openAt).min() }
    }

    /**
     * Takes the F5 bit (TDD not reliable) back from the resolved native AIMI rows of the training
     * window where the F5 check of today finds no divergent day. The rows are kept; nothing else
     * of them changes.
     *
     * Why: the check used to compare the pump daily total, in pump units, with the real insulin of
     * the treatments. After a change to a concentrated insulin (U200) every day looked divergent,
     * so F5 was set on every row of the next 7 days and the training had no data at all.
     *
     * Only the half of F5 that can be wrong is checked again: a row whose TDD could not be computed
     * (`tdd7dPerHour` null) keeps the bit. Only VALUE rows: their corpus reads `exclusionFlags`
     * directly, while a RESIDUAL row also has `inResidualCorpus`, which this does not compute again.
     * A row that is still divergent keeps the bit and is checked again at the next start; one
     * history read per [SCAN_CHUNK_SPAN_MS] of flagged rows, as for the completion.
     *
     * Called by [scanTable] while the plugin is on. Returns false when a read or a write failed, so
     * the next scan tries again.
     */
    private suspend fun recheckTddFilter(): Boolean {
        val nowMs = now()
        val fromMs = nowMs - TrainingRules.WINDOW_MS
        val zone = timeZone()
        var after: MlSampleRow? = null
        while (true) {
            val page = countFailure("TDD recheck read", 0, fromMs, isWrite = false) {
                store.loadHostSamples(HostModelKind.HOST_AIMI, fromMs, nowMs, after, SCAN_PAGE_ROWS)
            } ?: return false
            for (chunk in page.filter { it.hasTddFlagToRecheck() }.chunkedBySpan()) {
                val first = chunk.first().sample.timestamp
                val history = countFailure("TDD recheck history read", chunk.size, first, isWrite = false) {
                    historySource.load(HistoryWindow.forTicks(first, chunk.last().sample.timestamp))
                } ?: return false
                val ids = chunk.filter { !TreatmentTdd.isTddWindowDivergent(history, it.sample.timestamp, zone) }.map { it.rowId }
                if (ids.isNotEmpty()) {
                    countFailure("TDD recheck", ids.size, first, isWrite = true) { store.clearExclusionBit(ids, ExclusionFlags.F5_TDD) } ?: return false
                }
            }
            if (page.size < SCAN_PAGE_ROWS) break
            after = page.last()
        }
        return true
    }

    private fun MlSampleRow.hasTddFlagToRecheck(): Boolean =
        sample.provenance == MlSample.Provenance.NATIVE &&
            sample.resolvedAtMs != null &&
            sample.headMode == MlHeadMode.VALUE &&
            sample.tdd7dPerHour != null &&
            sample.exclusionFlags and ExclusionFlags.F5_TDD != 0

    /** Under [lock]. The row ids of every tick that memory still completes itself. */
    private fun ownedRowIdsLocked(): Set<Long> {
        val resolved = held.asSequence() + queued.asSequence().flatten() + (writing?.asSequence() ?: emptySequence())
        val ticks = buffers.values.asSequence().flatMap { it.payloads().asSequence() } + resolved.map { it.tick }
        return ticks.mapNotNull { it.rowId }.toSet()
    }

    /**
     * Completes [rows] (sorted by time, a short span) from the table. The outcome comes from the
     * stored CGM readings with the rule of the live path ([PendingSampleBuffer]), the other fields from
     * the same enrichment. No reading in the window gives an unknown outcome. A row older than
     * [MAX_COMPLETION_AGE_MS] gets an unknown result without a history read. The delivered SMB stays
     * what the pending row holds.
     */
    private suspend fun completeFromTable(rows: List<MlSampleRow>, nowMs: Long) {
        val (tooOld, recent) = rows.partition { nowMs - it.sample.timestamp > MAX_COMPLETION_AGE_MS }
        val completions = tooOld.mapTo(mutableListOf()) { it.sample.toUnknownCompletion(it.rowId, nowMs) }
        if (recent.isNotEmpty()) {
            val history = historySource.load(HistoryWindow.forTicks(recent.first().sample.timestamp, recent.last().sample.timestamp))
            val buffer = PendingSampleBuffer<MlSampleRow>(capacity = recent.size)
            recent.forEach { buffer.add(it.sample.timestamp, it) }
            history.glucose.forEach { buffer.offerReading(it.timestamp, it.valueMgdl) }
            val zone = timeZone()
            for (r in buffer.drainResolved(nowMs)) {
                val sample = r.payload.sample.copy(outcomeBg30Mgdl = r.outcomeBgMgdl, outcomeTimestampMs = r.outcomeTimestampMs)
                completions += sample.enrichedWith(NativeSampleEnricher.enrich(sample.toFacts(), history, zone)).toCompletion(r.payload.rowId, nowMs)
            }
        }
        if (completions.isNotEmpty()) store.completeSamples(completions)
    }

    /** Splits sorted rows into runs of at most [SCAN_CHUNK_SPAN_MS], so one history read never covers days of ticks. */
    private fun List<MlSampleRow>.chunkedBySpan(): List<List<MlSampleRow>> {
        val chunks = mutableListOf<MutableList<MlSampleRow>>()
        for (row in this) {
            val last = chunks.lastOrNull()
            if (last != null && row.sample.timestamp - last.first().sample.timestamp <= SCAN_CHUNK_SPAN_MS) last += row
            else chunks += mutableListOf(row)
        }
        return chunks
    }

    /**
     * Runs [block] and counts its failure: a failed read or write is logged and counted, and three in
     * a row pause the capture for [SUSPEND_MS]. Returns null on failure. Only a successful write
     * ([isWrite]) ends a run of failures; it is the "last successful write" of the status screen.
     */
    private suspend fun <T> countFailure(what: String, size: Int, firstTs: Long, isWrite: Boolean, block: suspend () -> T): T? =
        try {
            val result = block()
            if (isWrite) {
                val nowMs = now()
                lock.withLock {
                    consecutiveWriteFailures = 0
                    lastWriteOkMs = nowMs
                }
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val nowMs = now()
            lock.withLock {
                writeFailures++
                consecutiveWriteFailures++
                if (consecutiveWriteFailures >= MAX_CONSECUTIVE_FAILURES) {
                    suspendedUntilMs = nowMs + SUSPEND_MS
                    consecutiveWriteFailures = 0
                }
            }
            logError("AIMI_ML sample $what failed: n=$size firstTs=$firstTs cause=${e.message}")
            null
        }

    /** One history read for the whole batch, then the pure rules for each sample. */
    private suspend fun enrich(batch: List<MlSample>): List<MlSample> {
        val history = historySource.load(HistoryWindow.forTicks(batch.minOf { it.timestamp }, batch.maxOf { it.timestamp }))
        val zone = timeZone()
        return batch.map { it.enrichedWith(NativeSampleEnricher.enrich(it.toFacts(), history, zone)) }
    }

    /**
     * The sample of one tick. A pending row has no outcome and [resolvedAtMs] null; [finalSmbU] is the
     * final SMB of the host when it is known. The label is the pre-cap label of the tick: the
     * enrichment applies filter F9 to it at completion.
     */
    private fun CapturedTick.toSample(
        finalSmbU: Double?,
        outcomeBgMgdl: Double?,
        outcomeTimestampMs: Long?,
        createdAtMs: Long,
        resolvedAtMs: Long?,
    ): MlSample {
        val r = request
        val d = decision
        val steps = r.storedSteps()
        val meal = r.storedMealSignal()
        val local = Instant.fromEpochMilliseconds(r.timestamp).toLocalDateTime(timeZone())
        val baseline = r.baselineSmbU.finiteOrNull()
        return MlSample(
            timestamp = r.timestamp,
            utcOffset = utcOffsetAt(r.timestamp),
            hostId = r.hostId,
            provenance = MlSample.Provenance.NATIVE,
            // Round 6 rule: a tick where an ACTIVE model gave the dose is marked (phase ACTIVE,
            // origin ML, activeModelId), so the corpus can leave the influenced rows out.
            phase = d.phase,
            decisionOrigin = d.decisionOrigin,
            createdAtMs = createdAtMs,
            resolvedAtMs = resolvedAtMs,
            bgMgdl = r.bgMgdl,
            deltaMgdl5m = r.deltaMgdl5m.finiteOrNull(),
            shortAvgDeltaMgdl5m = r.shortAvgDeltaMgdl5m.finiteOrNull(),
            longAvgDeltaMgdl5m = r.longAvgDeltaMgdl5m.finiteOrNull(),
            iobU = r.iobU.finiteOrNull(),
            cobG = r.cobG.finiteOrNull(),
            targetBgMgdl = r.targetBgMgdl.finiteOrNull(),
            sensUsedMgdlPerU = r.sensUsedMgdlPerU.finiteOrNull(),
            sensitivityRatio = r.sensitivityRatio.finiteOrNull(),
            hourOfDay = local.hour,
            isWeekend = if (local.dayOfWeek == DayOfWeek.SATURDAY || local.dayOfWeek == DayOfWeek.SUNDAY) 1 else 0,
            profileIsfMgdlPerU = r.profileIsfMgdlPerU.finiteOrNull(),
            profileIcGPerU = r.profileIcGPerU.finiteOrNull(),
            profileBasalUPerH = r.profileBasalUPerH.finiteOrNull(),
            insulinEndHours = r.insulinEndHours.finiteOrNull(),
            eventualBgMgdl = r.eventualBgMgdl.finiteOrNull(),
            predBg30Mgdl = r.predBg30Mgdl.finiteOrNull(),
            predCurve = r.predCurve,
            baselineSmbU = baseline,
            baselineFormulaVersion = r.hostBaselineVersion,
            adjustmentCapU = d.adjustmentCapU ?: baseline?.let { AdjustmentCap.stage0(it) },
            predictedActiveU = d.predictedActiveU,
            activeModelId = d.activeModelId,
            predictedShadowU = d.predictedShadowU,
            shadowModelId = d.shadowModelId,
            maxIobU = r.maxIobU.finiteOrNull(),
            // Spec 7, D7-3: the VALUE label is bounded by maxSMB of the tick. null = unknown.
            maxSmbU = r.maxSmbU.finiteOrNull(),
            smbIntervalMin = r.smbIntervalMin,
            // Pre-cap composition: baseline + a(t), and a(t) is 0 while no model is active. With an
            // ACTIVE VALUE model, the value it gave replaced the baseline (spec 7 section 2.1). With an
            // ACTIVE RESIDUAL model, a(t) was added to the baseline (spec 6).
            labelSmbU = when {
                // D7-19: on an AIMI row the reference of the direct trial (TFLite refined by
                // neuralnetwork5), when the host reported it. It is also the pre-cap value of every tick
                // where no plugin model gave the dose.
                r.hostId == HOST_AIMI && referenceSmbU != null -> referenceSmbU
                d.decisionOrigin != MlSample.DecisionOrigin.ML -> baseline
                r.headMode == MlHeadMode.RESIDUAL              -> d.predictedActiveU?.let { a -> baseline?.plus(a) }
                else                                           -> d.predictedActiveU
            },
            labelKind = MlSample.LabelKind.PRE_CAP,
            deliveredSmbU = finalSmbU.finiteOrNull(),
            outcomeBg30Mgdl = outcomeBgMgdl,
            outcomeTimestampMs = outcomeTimestampMs,
            // TDD (F10-F13), last carb age (F16), context, flags and the corpus flag are added
            // by the writer (enrich), off the tick.
            // Spec 7 section 6: the value of the VALUE model that answered (SHADOW or ACTIVE), or null.
            headMode = r.headMode,
            pluginValueU = d.pluginValueU,
            tickOutcome = d.tickOutcome,
            steps5m = steps.values[0],
            steps10m = steps.values[1],
            steps15m = steps.values[2],
            steps30m = steps.values[3],
            steps60m = steps.values[4],
            steps180m = steps.values[5],
            stepsAvailable = if (steps.available) 1 else 0,
            mealSignalKind = meal.kind,
            mealSignalTag = meal.tag,
            mealSignalAgeMin = meal.ageMin,
        )
    }

    private fun Double?.finiteOrNull(): Double? = this?.takeIf { it.isFinite() }

    /**
     * One tick as the host sent it, with what decided its dose. [rowId] is the id of its pending row
     * once it is written; [finalSmbU] is the final SMB of the host when it came before that write.
     * [insertDone] is true once the tick cannot get a pending row any more (its insert ended, or it
     * was cut from `toInsert`); [droppedFromMemory] is true when memory dropped the tick before that.
     * All are read and written under `lock`.
     */
    private class CapturedTick(val request: MlSmbRequest, val decision: MlTickDecision) {

        var rowId: Long? = null
        var finalSmbU: Double? = null

        /** Spec 7 D7-19: the reference the host reported for this tick, or null. */
        var referenceSmbU: Double? = null
        var insertDone = false
        var droppedFromMemory = false
    }

    /** A tick whose outcome window is closed, with its sample (outcome and final SMB set, not enriched yet). */
    private class ResolvedTick(val tick: CapturedTick, val sample: MlSample)

    private class StoredSteps(val values: List<Int?>, val available: Boolean)

    /**
     * The steps as stored (spec 7 section 4.1). One rule everywhere: the steps are available only
     * when the host says a source gave them AND all six windows have a value of 0 or more. A measured
     * 0 (night) is a value. Otherwise nothing is kept: `stepsAvailable` = 0 and every window null.
     * A partial answer is never stored, so a missing window is never read as 0 steps later.
     */
    private fun MlSmbRequest.storedSteps(): StoredSteps {
        val values = listOf(steps5m, steps10m, steps15m, steps30m, steps60m, steps180m)
        val available = stepsAvailable && values.all { it != null && it >= 0 }
        return if (available) StoredSteps(values, true) else StoredSteps(List(6) { null }, false)
    }

    private class StoredMealSignal(val kind: MlMealSignal?, val tag: String?, val ageMin: Int?)

    /**
     * The meal signal as stored (spec 7 section 5):
     * - unknown age (null) or a negative age: everything null, the signal is unknown;
     * - an age of 120 minutes or more: no signal in the window, stored as age 120 with no kind;
     * - else the kind and the age as sent. The tag is kept only for a meal mode, and only as short
     *   printable ASCII (it is written in the table, never shown as is).
     */
    private fun MlSmbRequest.storedMealSignal(): StoredMealSignal {
        val age = mealSignalAgeMin ?: return StoredMealSignal(null, null, null)
        if (age < 0) return StoredMealSignal(null, null, null)
        if (age >= MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN) return StoredMealSignal(null, null, MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN)
        val tag = mealSignalTag?.takeIf { mealSignal == MlMealSignal.MEAL_MODE && it.length <= MAX_TAG_LENGTH && it.all { c -> c.code in 0x21..0x7E } }
        return StoredMealSignal(mealSignal, tag, age)
    }

    companion object {

        /** Hosts accepted in V1 (spec 6, section 2.3). */
        val ACCEPTED_HOSTS = setOf("AIMI", "OPENAPS_SMB")

        private const val HOST_AIMI = "AIMI"

        /** Resolved ticks kept in memory at most, held and queued together. Also the bound of the ticks waiting for their insert. */
        const val MAX_SAMPLES_IN_MEMORY = 256

        /** A batch is completed when this many ticks are resolved ... */
        const val FLUSH_COUNT = 12

        /** ... or when the oldest resolved tick has waited this long. */
        const val FLUSH_AFTER_MS = 60 * 60_000L

        /** The writer waits this long after a tick before it writes the pending rows. A tick is on disk about this long after it was taken. */
        const val INSERT_GROUP_MS = 10_000L

        /** The table is scanned for pending rows that memory does not hold at least this often. */
        const val SCAN_EVERY_MS = 60 * 60_000L

        /** After a failure, or when memory dropped resolved ticks, the next scan comes this soon. */
        const val RETRY_SCAN_MS = 10 * 60_000L

        /** A scan for a row still in its outcome window comes this long after the window closed. */
        const val SCAN_MARGIN_MS = 60_000L

        /** Pending rows read per page by a scan. */
        const val SCAN_PAGE_ROWS = 500

        /** The longest span of ticks completed with one history read by a scan. */
        const val SCAN_CHUNK_SPAN_MS = 6 * 60 * 60_000L

        /** A pending row older than this is resolved with an unknown result, without reading the history. */
        const val MAX_COMPLETION_AGE_MS = 2 * 24 * 60 * 60_000L

        const val MAX_CONSECUTIVE_FAILURES = 3

        /** Longest meal mode name kept in the table (spec 7 section 5). A longer one is dropped. */
        const val MAX_TAG_LENGTH = 16
        const val SUSPEND_MS = 6 * 60 * 60 * 1000L
    }
}

/** The result fields of an enriched sample, for the pending row [rowId]. */
internal fun MlSample.toCompletion(rowId: Long, resolvedAtMs: Long) = MlSampleCompletion(
    rowId = rowId,
    resolvedAtMs = resolvedAtMs,
    deliveredSmbU = deliveredSmbU,
    outcomeBg30Mgdl = outcomeBg30Mgdl,
    outcomeTimestampMs = outcomeTimestampMs,
    labelSmbU = labelSmbU,
    tdd7dPerHour = tdd7dPerHour,
    tdd2dPerHour = tdd2dPerHour,
    tddDailyPerHour = tddDailyPerHour,
    tdd24hPerHour = tdd24hPerHour,
    lastCarbAgeMin = lastCarbAgeMin,
    contextCode = contextCode,
    regimeFlags = regimeFlags,
    exclusionFlags = exclusionFlags,
    inResidualCorpus = inResidualCorpus,
)

/**
 * A completion with an unknown result, for a pending row too old to complete: no outcome, no
 * enrichment, filter F2 (no outcome) set, out of the corpus. The label stays the pre-cap label.
 */
internal fun MlSample.toUnknownCompletion(rowId: Long, resolvedAtMs: Long) = MlSampleCompletion(
    rowId = rowId,
    resolvedAtMs = resolvedAtMs,
    deliveredSmbU = null,
    outcomeBg30Mgdl = null,
    outcomeTimestampMs = null,
    labelSmbU = labelSmbU,
    tdd7dPerHour = null,
    tdd2dPerHour = null,
    tddDailyPerHour = null,
    tdd24hPerHour = null,
    lastCarbAgeMin = null,
    contextCode = null,
    regimeFlags = 0,
    exclusionFlags = ExclusionFlags.F2_NO_OUTCOME,
    inResidualCorpus = 0,
)
