// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.core.interfaces.aps.ml.MlHostSampleStats
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.progress.ContextCoverage
import app.aaps.plugins.aimilearning.progress.CoverageLevel
import app.aaps.plugins.aimilearning.progress.SlowPathProgress
import app.aaps.plugins.ml.toContextCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The coverage level of each context ([SampleContext]) for the host [hostId] (AIMI or OpenAPS SMB),
 * as the status screen shows it: [ContextCoverage.level] on the counts of [MlSampleStore.hostStats]. The serving
 * path reads it on the tick to get the context factor of the cap
 * ([app.aaps.plugins.aimilearning.cap.AdjustmentCap.contextFactor]).
 *
 * The counts change slowly and the read is a database query, so it runs off the tick, on [scope], at
 * most every [REFRESH_MS]; the tick only reads memory ([levelAt]). Before the first read, and when
 * the last good read is older than [MAX_AGE_MS], the level is not known (null): the factor is then 0
 * and the model changes nothing.
 */
class MlContextCoverage(
    private val hostId: String,
    private val store: MlSampleStore,
    private val scope: CoroutineScope,
    private val logError: (String) -> Unit,
) : MlCoverageFacts {

    private val lock = AapsLock()
    private var levels: Map<SampleContext, CoverageLevel> = emptyMap()
    private var readAtMs = Long.MIN_VALUE
    private var lastAskMs = Long.MIN_VALUE
    private var reading = false

    /** On the tick: posts a read when one is due. Memory work only. */
    override fun onTick(nowMs: Long) {
        val due = lock.withLock {
            val due = !reading && (lastAskMs == Long.MIN_VALUE || nowMs - lastAskMs >= REFRESH_MS || nowMs < lastAskMs)
            if (due) {
                lastAskMs = nowMs
                reading = true
            }
            due
        }
        if (!due) return
        scope.launch {
            try {
                val stats = store.hostStats(hostId, nowMs - SlowPathProgress.RATE_WINDOW_MS)
                val read = coverageLevels(stats)
                lock.withLock {
                    levels = read
                    readAtMs = nowMs
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("AIMI_ML $hostId coverage read failed, tried again later: ${e.message}")
            } finally {
                lock.withLock { reading = false }
            }
        }
    }

    /** The level of [context] at [nowMs], or null when it is not known. Memory read only. */
    override fun levelAt(context: SampleContext, nowMs: Long): CoverageLevel? {
        val (read, at) = lock.withLock { levels to readAtMs }
        if (at == Long.MIN_VALUE) return null
        val age = nowMs - at
        if (age < 0 || age > MAX_AGE_MS) return null
        return read[context]
    }

    companion object {

        /** How often the counts are read again. */
        const val REFRESH_MS = 30 * 60_000L

        /** Counts older than this are not used: the level is then not known. */
        const val MAX_AGE_MS = 6 * 60 * 60_000L
    }
}

/**
 * The coverage level of each of the six contexts from the stored counts of one host. A context with
 * no count is [CoverageLevel.ABSENT]. The status screen and the serving path use this one function,
 * so the screen shows the levels the cap really uses.
 */
internal fun coverageLevels(stats: MlHostSampleStats): Map<SampleContext, CoverageLevel> {
    val byContext = stats.contexts.associateBy { it.context }
    return SampleContext.entries.associateWith { context ->
        val counts = byContext[context.toContextCode()]
        ContextCoverage.level(context, counts?.usableSamples ?: 0, counts?.usableLabelNonZero ?: 0)
    }
}
