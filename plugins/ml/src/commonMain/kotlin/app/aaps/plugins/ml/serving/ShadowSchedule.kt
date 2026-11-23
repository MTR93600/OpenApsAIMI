// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.ml.MlHistorySource
import kotlinx.coroutines.sync.Mutex
import kotlin.concurrent.Volatile

/** The times and the page size that both shadow evaluations use. */
object ShadowSchedule {

    /** How often the tick may post a check. Spec: "at most every few hours". */
    const val CHECK_EVERY_MS = 4L * 60L * 60_000L

    /**
     * The evidence ends this long before now: the samples of older ticks are in the table and
     * their 60 minutes of glucose (with late readings) are known (see the documentation of
     * [app.aaps.plugins.ml.value.MlShadowEvaluator]).
     */
    const val EVIDENCE_LAG_MS = 3L * 60L * 60_000L

    /** Samples read per page, so the whole shadow phase is never in memory at once. */
    const val PAGE_SIZE = 2_000
}

/**
 * The parts that both shadow evaluations share ([app.aaps.plugins.ml.value.MlShadowEvaluator] for AIMI and
 * `MlResidualShadowEvaluator` for OpenAPS SMB): when a check may be posted from the tick, one check
 * at a time, which ticks a check may judge, and the page by page read of the samples.
 */
internal class ShadowCheckGate(private val checkEveryMs: Long) {

    private val running = Mutex()

    /** When the next check may be posted. In memory only: after a restart the first tick checks. */
    @Volatile
    private var nextCheckMs = Long.MIN_VALUE

    @Volatile
    private var lastCheckMs = Long.MIN_VALUE

    /** True while a check runs. */
    val isRunning: Boolean get() = running.isLocked

    /**
     * True when a check may be posted at [nowMs], and then counts it as posted. At most one every
     * [checkEveryMs]; a clock that went back (now before the last check) allows a check at once.
     * Memory work only.
     */
    fun takeSlot(nowMs: Long): Boolean {
        if (nowMs < nextCheckMs && nowMs >= lastCheckMs) return false
        lastCheckMs = nowMs
        nextCheckMs = nowMs + checkEveryMs
        return true
    }

    /** Runs [check] when no other check runs, else gives [busy]. */
    suspend fun <T> runAlone(busy: T, check: suspend () -> T): T {
        if (!running.tryLock()) return busy
        try {
            return check()
        } finally {
            running.unlock()
        }
    }
}

/** The ticks a shadow check may judge ([shadowRange]): a skip, or the range `[fromMs ; toMs]`. */
internal sealed interface ShadowRange {

    data class Skip(val reason: MlShadowSkip) : ShadowRange

    data class Judge(val fromMs: Long, val toMs: Long) : ShadowRange
}

/**
 * The range of ticks a shadow check may judge (see the documentation of [app.aaps.plugins.ml.value.MlShadowEvaluator]): from
 * the shadow start [fromMs] to [ShadowSchedule.EVIDENCE_LAG_MS] before [nowMs], and before the
 * oldest tick whose final row is not written yet (in the memory of the capture, or still pending in
 * the table). [storedToMs] is the end of the evidence already
 * stored, or null. [oldestUnwrittenTickMs] is read last, after the challenger was read, so a row the
 * capture writes later is still counted as not written.
 */
internal suspend fun shadowRange(fromMs: Long, storedToMs: Long?, nowMs: Long, oldestUnwrittenTickMs: suspend () -> Long?): ShadowRange {
    val lagEndMs = nowMs - ShadowSchedule.EVIDENCE_LAG_MS
    if (lagEndMs < fromMs) return ShadowRange.Skip(MlShadowSkip.TOO_EARLY)
    if (storedToMs != null && lagEndMs < storedToMs) return ShadowRange.Skip(MlShadowSkip.CLOCK_WENT_BACK)
    val unwritten = oldestUnwrittenTickMs()
    val toMs = if (unwritten != null && unwritten <= lagEndMs) unwritten - 1 else lagEndMs
    if (toMs < fromMs || (storedToMs != null && toMs < storedToMs)) return ShadowRange.Skip(MlShadowSkip.SAMPLES_NOT_WRITTEN_YET)
    return ShadowRange.Judge(fromMs, toMs)
}

/**
 * Reads the stored samples of [hostId] in `[fromMs ; toMs]` page by page
 * ([ShadowSchedule.PAGE_SIZE] rows), turns each page into ticks with [toTicks], reads the CGM
 * readings that cover them (from the first tick to 60 minutes after the last one) and gives both to
 * [add]. A page with no tick reads no glucose.
 *
 * Returns false when the plugin was turned off during the read (checked after each page). A read
 * error is thrown to the caller.
 */
internal suspend fun <T> readShadowPages(
    samples: MlSampleStore,
    history: MlHistorySource,
    hostId: String,
    fromMs: Long,
    toMs: Long,
    isPluginEnabled: () -> Boolean,
    toTicks: (List<MlSampleRow>) -> List<T>,
    tickMs: (T) -> Long,
    add: (ticks: List<T>, glucose: List<GlucoseEntry>) -> Unit,
): Boolean {
    var after: MlSampleRow? = null
    while (true) {
        val page = samples.loadHostSamples(hostId, fromMs, toMs, after, ShadowSchedule.PAGE_SIZE)
        val ticks = toTicks(page)
        if (ticks.isNotEmpty()) {
            val first = ticks.minOf(tickMs)
            val last = ticks.maxOf(tickMs)
            val glucose = history.loadGlucose(fromMs = first, toMs = last + ServedModelHolder.HORIZON_MS)
            add(ticks, glucose)
        }
        if (!isPluginEnabled()) return false
        if (page.size < ShadowSchedule.PAGE_SIZE) return true
        after = page.last()
    }
}
