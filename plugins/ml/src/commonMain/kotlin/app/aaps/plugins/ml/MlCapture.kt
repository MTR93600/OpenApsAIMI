// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlMealSignal
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.cap.AdjustmentCap
import app.aaps.plugins.aimilearning.enrich.NativeSampleEnricher
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.sample.PendingSampleBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * Records the ticks of the hosts and writes them as samples (spec 5 section 1.1, spec 6 section 2).
 *
 * On the tick ([record], [recordFinal]) only memory work happens, under one lock: no I/O, no
 * waiting, no exception that can reach the host. A tick is kept until the BG at +30 min is known
 * (at most 45 min). The resolved samples then stay in memory and are sent to the writer as one
 * batch only when there are [FLUSH_COUNT] of them or the oldest one has waited [FLUSH_AFTER_MS].
 * This is decided on the [record] path, from [now]: no timer. One coroutine on [scope] writes the
 * batches: for each batch it reads the history once from [historySource], over the window of the
 * whole batch, adds the fields the host does not send (TDD, last carb age, context, filters, corpus
 * flag, see [NativeSampleEnricher]) and writes the batch into [store]. Without batching, every loop
 * run read 7 days of history and computed the TDD again.
 *
 * At most [MAX_SAMPLES_IN_MEMORY] resolved samples wait in memory (held and queued together); when
 * there are more, the oldest is dropped and counted in [droppedFromQueue].
 *
 * Known limit: everything in memory is lost when the process dies. Because of the batching this is
 * up to about 60 minutes of resolved samples more than before (plus the ticks still waiting for
 * their outcome). It is a hole in the corpus, never a dose risk.
 *
 * A failed read or write loses the batch and is counted; three failures in a row suspend the
 * capture for six hours.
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

    /** Resolved samples not yet sent to the writer, oldest first. */
    private val held = ArrayDeque<MlSample>()

    /** When the oldest sample of [held] came in (from [now]). */
    private var heldSinceMs = 0L

    /** Batches sent to the writer and not yet taken by it, oldest first. */
    private val queued = ArrayDeque<ArrayDeque<MlSample>>()

    /** The batch the writer is writing now, or null. Under [lock]. */
    private var writing: List<MlSample>? = null

    /** Wakes the writer. Conflated: the writer empties [queued] each time it wakes. */
    private val wakeUp = Channel<Unit>(Channel.CONFLATED)

    private var consecutiveWriteFailures = 0
    private var suspendedUntilMs = 0L

    /** Write failures since start. Shown on the status screen. */
    var writeFailures: Long = 0
        private set

    /** Samples lost because too many were waiting in memory. */
    var droppedFromQueue: Long = 0
        private set

    init {
        scope.launch { writeLoop() }
    }

    /** Ticks waiting for their outcome, for [hostId]. */
    fun pendingCount(hostId: String): Int = lock.withLock { buffers[hostId]?.size ?: 0 }

    /**
     * The time of the oldest tick of [hostId] that is in memory and not yet in the table: waiting for
     * its outcome, held, queued, or in the batch being written. Null when there is none. The shadow
     * evaluation does not judge ticks from this time on, because their rows may still come. Memory
     * work only.
     */
    fun oldestUnwrittenTickMs(hostId: String): Long? = lock.withLock {
        val inMemory = (held.asSequence() + queued.asSequence().flatten() + (writing?.asSequence() ?: emptySequence()))
            .filter { it.hostId == hostId }
            .minOfOrNull { it.timestamp }
        listOfNotNull(buffers[hostId]?.oldestTimestamp, inMemory).minOrNull()
    }

    /** Resolved samples in memory that the writer has not taken yet (held and queued). */
    fun samplesInMemory(): Int = lock.withLock { samplesInMemoryLocked() }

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
            val ready = lock.withLock {
                if (lastTickByHost[request.hostId] == request.timestamp) return false
                lastTickByHost[request.hostId] = request.timestamp
                val buffer = buffers.getOrPut(request.hostId) { PendingSampleBuffer() }
                // The outcome is matched on the time of the reading, not on the time of the run:
                // a run can reuse a reading a few minutes old.
                buffer.offerReading(request.bgTimestamp, request.bgMgdl)
                buffer.add(request.timestamp, CapturedTick(request, decision))
                buffer.drainResolved(request.timestamp)
            }
            val samples = ready.map { it.toSample(nowMs) }
            val flushed = lock.withLock { holdAndMaybeFlush(samples, nowMs) }
            if (flushed) wakeUp.trySend(Unit)
            true
        }.getOrElse {
            logError("AIMI_ML capture failed: ${it.message}")
            false
        }

    fun recordFinal(hostId: String, timestamp: Long, finalSmbU: Double?) {
        runCatching {
            if (!acceptsCapture(hostId)) return
            lock.withLock { buffers[hostId]?.setFinalSmb(timestamp, finalSmbU) }
        }.onFailure { logError("AIMI_ML capture failed: ${it.message}") }
    }

    private fun acceptsCapture(hostId: String): Boolean =
        hostId in ACCEPTED_HOSTS && isEnabled() && now() >= lock.withLock { suspendedUntilMs }

    /** Under [lock]. Adds [samples] to [held], keeps the memory bound, and moves [held] to [queued] when it is time. */
    private fun holdAndMaybeFlush(samples: List<MlSample>, nowMs: Long): Boolean {
        if (samples.isNotEmpty() && held.isEmpty()) heldSinceMs = nowMs
        held.addAll(samples)
        while (samplesInMemoryLocked() > MAX_SAMPLES_IN_MEMORY) dropOldestLocked()
        if (held.isEmpty()) return false
        if (held.size < FLUSH_COUNT && nowMs - heldSinceMs < FLUSH_AFTER_MS) return false
        queued.addLast(ArrayDeque(held))
        held.clear()
        return true
    }

    private fun samplesInMemoryLocked(): Int = held.size + queued.sumOf { it.size }

    /** Under [lock]. The oldest samples are in the oldest queued batch, then in [held]. */
    private fun dropOldestLocked() {
        val first = queued.firstOrNull()
        if (first != null) {
            first.removeFirst()
            if (first.isEmpty()) queued.removeFirst()
        } else {
            held.removeFirst()
        }
        droppedFromQueue++
    }

    private suspend fun writeLoop() {
        while (true) {
            wakeUp.receive()
            while (true) {
                val batch = lock.withLock { queued.removeFirstOrNull()?.also { writing = it } } ?: break
                try {
                    writeBatch(batch)
                } finally {
                    lock.withLock { writing = null }
                }
            }
        }
    }

    private suspend fun writeBatch(batch: List<MlSample>) {
        try {
            store.insertSamples(enrich(batch))
            lock.withLock { consecutiveWriteFailures = 0 }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lock.withLock {
                writeFailures++
                consecutiveWriteFailures++
                if (consecutiveWriteFailures >= MAX_CONSECUTIVE_FAILURES) {
                    suspendedUntilMs = now() + SUSPEND_MS
                    consecutiveWriteFailures = 0
                }
            }
            logError("AIMI_ML sample insert failed: n=${batch.size} firstTs=${batch.first().timestamp} cause=${e.message}")
        }
    }

    /** Off the tick: one history read for the whole batch, then the pure rules for each sample. */
    private suspend fun enrich(batch: List<MlSample>): List<MlSample> {
        val history = historySource.load(HistoryWindow.forTicks(batch.minOf { it.timestamp }, batch.maxOf { it.timestamp }))
        val zone = timeZone()
        return batch.map { it.enrichedWith(NativeSampleEnricher.enrich(it.toFacts(), history, zone)) }
    }

    private fun PendingSampleBuffer.Resolved<CapturedTick>.toSample(writtenAt: Long): MlSample {
        val r = payload.request
        val d = payload.decision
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
            createdAtMs = writtenAt,
            resolvedAtMs = writtenAt,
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

    /** One tick as the host sent it, with what decided its dose. */
    private class CapturedTick(val request: MlSmbRequest, val decision: MlTickDecision)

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

        /** Resolved samples kept in memory at most, held and queued together. */
        const val MAX_SAMPLES_IN_MEMORY = 256

        /** A batch is sent to the writer when this many samples are held ... */
        const val FLUSH_COUNT = 12

        /** ... or when the oldest held sample has waited this long. */
        const val FLUSH_AFTER_MS = 60 * 60_000L
        const val MAX_CONSECUTIVE_FAILURES = 3

        /** Longest meal mode name kept in the table (spec 7 section 5). A longer one is dropped. */
        const val MAX_TAG_LENGTH = 16
        const val SUSPEND_MS = 6 * 60 * 60 * 1000L
    }
}
