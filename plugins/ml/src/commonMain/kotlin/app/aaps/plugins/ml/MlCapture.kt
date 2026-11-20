// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.cap.AdjustmentCap
import app.aaps.plugins.aimilearning.sample.PendingSampleBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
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
 * (at most 45 min), then sent to a bounded queue. One coroutine on [scope] empties the queue into
 * [store]. A failed write loses the batch (a hole in the corpus, never a dose risk) and is
 * counted; three failures in a row suspend the capture for six hours.
 */
class MlCapture(
    private val store: MlSampleStore,
    private val scope: CoroutineScope,
    private val isEnabled: () -> Boolean,
    private val now: () -> Long,
    private val utcOffsetAt: (Long) -> Long,
    private val timeZone: () -> TimeZone,
    private val logError: (String) -> Unit,
) {

    private val lock = AapsLock()
    private val buffers = mutableMapOf<String, PendingSampleBuffer<MlSmbRequest>>()
    private val queue = Channel<MlSample>(QUEUE_CAPACITY, BufferOverflow.DROP_OLDEST) { droppedFromQueue++ }

    private var consecutiveWriteFailures = 0
    private var suspendedUntilMs = 0L

    /** Write failures since start. Shown on the status screen. */
    var writeFailures: Long = 0
        private set

    /** Samples lost because the write queue was full. */
    var droppedFromQueue: Long = 0
        private set

    init {
        scope.launch { writeLoop() }
    }

    /** Ticks waiting for their outcome, for [hostId]. */
    fun pendingCount(hostId: String): Int = lock.withLock { buffers[hostId]?.size ?: 0 }

    fun record(request: MlSmbRequest) {
        runCatching {
            if (!acceptsCapture(request.hostId)) return
            val ready = lock.withLock {
                val buffer = buffers.getOrPut(request.hostId) { PendingSampleBuffer() }
                buffer.offerReading(request.timestamp, request.bgMgdl)
                buffer.add(request.timestamp, request)
                buffer.drainResolved(request.timestamp)
            }
            val writtenAt = now()
            ready.forEach { queue.trySend(it.toSample(writtenAt)) }
        }.onFailure { logError("AIMI_ML capture failed: ${it.message}") }
    }

    fun recordFinal(hostId: String, timestamp: Long, finalSmbU: Double?) {
        runCatching {
            if (!acceptsCapture(hostId)) return
            lock.withLock { buffers[hostId]?.setFinalSmb(timestamp, finalSmbU) }
        }.onFailure { logError("AIMI_ML capture failed: ${it.message}") }
    }

    private fun acceptsCapture(hostId: String): Boolean =
        hostId in ACCEPTED_HOSTS && isEnabled() && now() >= lock.withLock { suspendedUntilMs }

    private suspend fun writeLoop() {
        for (first in queue) {
            val batch = mutableListOf(first)
            while (batch.size < BATCH_SIZE) batch += queue.tryReceive().getOrNull() ?: break
            try {
                store.insertSamples(batch)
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
    }

    private fun PendingSampleBuffer.Resolved<MlSmbRequest>.toSample(writtenAt: Long): MlSample {
        val r = payload
        val local = Instant.fromEpochMilliseconds(r.timestamp).toLocalDateTime(timeZone())
        val baseline = r.baselineSmbU.finiteOrNull()
        return MlSample(
            timestamp = r.timestamp,
            utcOffset = utcOffsetAt(r.timestamp),
            hostId = r.hostId,
            provenance = MlSample.Provenance.NATIVE,
            // No model can be active or in shadow yet: the host baseline alone decided.
            phase = MlSample.Phase.BASELINE,
            decisionOrigin = MlSample.DecisionOrigin.BASELINE,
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
            adjustmentCapU = baseline?.let { AdjustmentCap.stage0(it) },
            maxIobU = r.maxIobU.finiteOrNull(),
            smbIntervalMin = r.smbIntervalMin,
            // Pre-cap composition: baseline + a(t), and a(t) is 0 while no model is active.
            labelSmbU = baseline,
            labelKind = MlSample.LabelKind.PRE_CAP,
            deliveredSmbU = finalSmbU.finiteOrNull(),
            outcomeBg30Mgdl = outcomeBgMgdl,
            outcomeTimestampMs = outcomeTimestampMs,
            // TDD (F10-F13), last carb age (F16), context and filters come in the next step:
            // until then no sample enters the training corpus (inResidualCorpus stays 0).
        )
    }

    private fun Double?.finiteOrNull(): Double? = this?.takeIf { it.isFinite() }

    companion object {

        /** Hosts accepted in V1 (spec 6, section 2.3). */
        val ACCEPTED_HOSTS = setOf("AIMI", "OPENAPS_SMB")

        const val QUEUE_CAPACITY = 256
        const val BATCH_SIZE = 64
        const val MAX_CONSECUTIVE_FAILURES = 3
        const val SUSPEND_MS = 6 * 60 * 60 * 1000L
    }
}
