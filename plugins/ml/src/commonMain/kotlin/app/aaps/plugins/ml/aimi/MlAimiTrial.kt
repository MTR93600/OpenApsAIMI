// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.aimi

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aimilearning.registry.DailyResidualError
import app.aaps.plugins.ml.MlHistorySource
import app.aaps.plugins.ml.keys.MlLongKey
import app.aaps.plugins.ml.keys.MlStringKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.round

/** Where the direct trial keeps its state. [PreferenceAimiTrialStore] in the app, a fake in the tests. */
interface AimiTrialStore {

    var modelId: String
    var startMs: Long
    var baseline: String
    var lastStop: String
    var stops: Long

    /** The window of stop (a), `<epoch ms>:<U>,...`. See [MlAimiTrial.encodeAdded]. */
    var added: String
}

/** [AimiTrialStore] over the not-exported keys of the plugin. */
class PreferenceAimiTrialStore(private val preferences: Preferences) : AimiTrialStore {

    override var modelId: String
        get() = preferences.get(MlStringKey.AimiTrialModel)
        set(value) = preferences.put(MlStringKey.AimiTrialModel, value)
    override var startMs: Long
        get() = preferences.get(MlLongKey.AimiTrialStartMs)
        set(value) = preferences.put(MlLongKey.AimiTrialStartMs, value)
    override var baseline: String
        get() = preferences.get(MlStringKey.AimiTrialBaseline)
        set(value) = preferences.put(MlStringKey.AimiTrialBaseline, value)
    override var lastStop: String
        get() = preferences.get(MlStringKey.AimiTrialLastStop)
        set(value) = preferences.put(MlStringKey.AimiTrialLastStop, value)
    override var stops: Long
        get() = preferences.get(MlLongKey.AimiTrialStops)
        set(value) = preferences.put(MlLongKey.AimiTrialStops, value)
    override var added: String
        get() = preferences.get(MlStringKey.AimiTrialAdded)
        set(value) = preferences.put(MlStringKey.AimiTrialAdded, value)
}

/** What the status screen shows about the direct trial. */
data class AimiTrialStatus(
    val allowed: Boolean,
    val modelId: String?,
    val startMs: Long?,
    val stops: Long,
    /** Last automatic stop: time, code ([AimiTrialRules.CODE_LOW] ...) and the numbers, or null. */
    val lastStopMs: Long?,
    val lastStopCode: String?,
    val lastStopDetail: String?,
    /** The per-day errors of the last silent evaluation of [dailyModelId]. */
    val dailyModelId: String?,
    val daily: List<DailyResidualError>,
)

/**
 * The AIMI direct trial of spec 7 D7-19: the model the user turned on with "Use now", and its
 * automatic stops. All on the phone of the user, for their own use; off unless [isAllowed].
 *
 * - [modelId]: the trial model, or null when the trial is not allowed or not running.
 * - [start]: the gesture. Takes the 14-day means first ([AimiTrialRules.baseline]); without enough
 *   readings the trial does not start.
 * - [recordAdded] then [onTick]: stop (a), on the tick, memory only.
 * - [onTick] also posts the check of (b) and (c) off the tick, at most every [CHECK_EVERY_MS].
 * - A stop clears the trial, keeps the model (the registry is not touched), counts it, stores the
 *   reason and calls [notify] with it.
 */
class MlAimiTrial(
    private val store: AimiTrialStore,
    private val history: MlHistorySource,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val isAllowed: () -> Boolean,
    private val outcomeStopsOn: () -> Boolean = { false },
    private val notify: (AimiTrialRules.Stop) -> Unit,
    private val log: (String) -> Unit,
    private val logError: (String) -> Unit,
) {

    /** The result of [start]. */
    enum class StartResult { STARTED, NOT_ALLOWED, BASELINE_MISSING }

    private val lock = AapsLock()

    /**
     * Tick time to "trial dose minus reference", in U, for stop (a). Kept for
     * [AimiTrialRules.ADDED_WINDOW_MS], and in the store, so a restart of the app does not leave
     * stop (a) blind for an hour.
     */
    private val added = ArrayDeque<Pair<Long, Double>>()

    /** True once [added] holds what the store had. */
    private var addedRestored = false

    /** The last direct answer: tick time and dose, to pair with the reference of the same tick. */
    private var lastDirect: Pair<Long, Double>? = null

    /**
     * The time of the previous reading under [AimiTrialRules.LOW_STOP_MGDL], or null when the last
     * one was not low. Stop (a) needs two: one reading of a sensor that reads low for a moment is
     * not a low ([AimiTrialRules.LOW_CONFIRM_WITHIN_MS]).
     */
    private var previousLowMs: Long? = null
    private var lastCheckMs = Long.MIN_VALUE
    private var checking = false
    private var dailyModelId: String? = null
    private var daily: List<DailyResidualError> = emptyList()

    /** The trial model, or null. Memory and one setting read. */
    fun modelId(): String? = if (isAllowed()) store.modelId.takeIf { it.isNotEmpty() } else null

    /** The user turns [id] on for a direct trial. Reads 14 days of glucose: off the main thread, never on the tick. */
    suspend fun start(id: String): StartResult {
        if (!isAllowed()) return StartResult.NOT_ALLOWED
        val nowMs = now()
        val readings = history.loadGlucose(nowMs - AimiTrialRules.BASELINE_DAYS * DAY_MS, nowMs)
        val baseline = AimiTrialRules.baseline(readings) ?: return StartResult.BASELINE_MISSING
        lock.withLock {
            store.baseline = baseline.encode()
            store.startMs = nowMs
            store.modelId = id
            clearAddedLocked()
            previousLowMs = null
            lastDirect = null
        }
        log("AIMI_ML trial: $id turned on, 14-day time in range ${baseline.timeInRangePct}%, below 70 ${baseline.timeBelowPct}%")
        return StartResult.STARTED
    }

    /** The user ends the trial. The model is kept. */
    fun stopByUser() {
        lock.withLock { clearLocked() }
        log("AIMI_ML trial: turned off by the user")
    }

    /** The trial gave [valueU] on the tick [tickMs] (memory only). */
    fun recordDirect(tickMs: Long, valueU: Double) {
        lock.withLock { lastDirect = tickMs to valueU }
    }

    /** The reference of the tick [tickMs] came: keeps "trial dose minus reference" for stop (a). */
    fun recordReference(tickMs: Long, referenceU: Double?) {
        if (referenceU == null || !referenceU.isFinite()) return
        lock.withLock {
            val direct = lastDirect?.takeIf { it.first == tickMs } ?: return
            restoreAddedLocked()
            added.addLast(tickMs to (direct.second - referenceU))
            dropOldAndStoreLocked(tickMs)
        }
    }

    /** Reads the window of stop (a) back from the store, once. */
    private fun restoreAddedLocked() {
        if (addedRestored) return
        addedRestored = true
        val stored = decodeAdded(store.added)
        if (stored.isEmpty()) return
        // Keep the order of the ticks: a store written by an older version may not be in order.
        stored.sortedBy { it.first }.forEach { added.addLast(it) }
    }

    /** Drops what left the window and writes what is left to the store. */
    private fun dropOldAndStoreLocked(nowMs: Long) {
        while (added.isNotEmpty() && added.first().first < nowMs - AimiTrialRules.ADDED_WINDOW_MS) added.removeFirst()
        store.added = encodeAdded(added)
    }

    /**
     * On each AIMI tick while a trial runs: stop (a) with [bgMgdl], then posts the check of (b) and (c)
     * when it is due. Memory work only on the tick.
     */
    fun onTick(bgMgdl: Double, nowMs: Long) {
        if (modelId() == null) return
        val low = lock.withLock {
            restoreAddedLocked()
            // Insulin older than the window must not end a trial after a restart either.
            dropOldAndStoreLocked(nowMs)
            val previous = previousLowMs
            // Remember this reading before the rule reads the earlier one, so a run of two ends the
            // trial and a single one does not.
            previousLowMs = if (bgMgdl.isFinite() && bgMgdl < AimiTrialRules.LOW_STOP_MGDL) nowMs else null
            AimiTrialRules.lowStop(bgMgdl, previous, added.toList(), nowMs)
        }
        if (low != null) {
            stop(low, nowMs)
            return
        }
        val due = lock.withLock {
            val due = !checking && (lastCheckMs == Long.MIN_VALUE || nowMs - lastCheckMs >= CHECK_EVERY_MS || nowMs < lastCheckMs)
            if (due) {
                checking = true
                lastCheckMs = nowMs
            }
            due
        }
        if (!due) return
        scope.launch {
            try {
                checkOutcomes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("AIMI_ML trial: outcome check failed: ${e.message}")
            } finally {
                lock.withLock { checking = false }
            }
        }
    }

    /** Stops (b) and (c). Off the tick. Returns the stop, if one happened. */
    suspend fun checkOutcomes(): AimiTrialRules.Stop? {
        if (modelId() == null) return null
        if (!outcomeStopsOn()) return null
        val baseline = AimiTrialRules.Baseline.decode(store.baseline) ?: return null
        val nowMs = now()
        val last24h = history.loadGlucose(nowMs - DAY_MS, nowMs)
        val startMs = store.startMs.takeIf { it > 0L } ?: return null
        val stop = AimiTrialRules.outcomeStop(baseline, last24h, trialStartMs = startMs, nowMs = nowMs) ?: return null
        stop(stop, nowMs)
        return stop
    }

    /** The per-day errors of the last silent evaluation of [modelId], for the screen. */
    fun setDailyErrors(modelId: String, errors: List<DailyResidualError>) {
        lock.withLock {
            dailyModelId = modelId
            daily = errors
        }
    }

    fun status(): AimiTrialStatus {
        val stored = store.lastStop.split('|', limit = 3)
        val running = modelId()
        return lock.withLock {
            AimiTrialStatus(
                allowed = isAllowed(),
                modelId = running,
                startMs = store.startMs.takeIf { running != null && it > 0L },
                stops = store.stops,
                lastStopMs = stored.getOrNull(0)?.toLongOrNull(),
                lastStopCode = stored.getOrNull(1)?.takeIf { stored.size == 3 },
                lastStopDetail = stored.getOrNull(2)?.takeIf { stored.size == 3 },
                dailyModelId = dailyModelId,
                daily = daily,
            )
        }
    }

    private fun stop(stop: AimiTrialRules.Stop, nowMs: Long) {
        val id = lock.withLock {
            val id = store.modelId.takeIf { it.isNotEmpty() } ?: return
            clearLocked()
            store.stops = store.stops + 1
            store.lastStop = "$nowMs|${stop.code}|${detailOf(stop)}"
            id
        }
        log("AIMI_ML trial: $id stopped by itself (${stop.code} ${detailOf(stop)}), back to the usual AIMI value")
        try {
            notify(stop)
        } catch (e: Exception) {
            logError("AIMI_ML trial: notification failed: ${e.message}")
        }
    }

    private fun clearLocked() {
        store.modelId = ""
        store.startMs = 0L
        store.baseline = ""
        clearAddedLocked()
        previousLowMs = null
        lastDirect = null
    }

    private fun clearAddedLocked() {
        added.clear()
        addedRestored = true
        store.added = ""
    }

    companion object {

        /** Stops (b) and (c) are checked at most this often. */
        const val CHECK_EVERY_MS = 30 * 60_000L

        private const val DAY_MS = 24L * 60L * 60_000L

        /** The window of stop (a) as text: `<epoch ms>:<U>,<epoch ms>:<U>...`. */
        fun encodeAdded(window: Collection<Pair<Long, Double>>): String =
            window.filter { it.second.isFinite() }.joinToString(",") { "${it.first}:${it.second}" }

        /** [encodeAdded] read back. A pair that cannot be read is left out; it must never throw on the tick. */
        fun decodeAdded(text: String): List<Pair<Long, Double>> =
            text.split(',').mapNotNull { part ->
                val at = part.indexOf(':')
                if (at <= 0) return@mapNotNull null
                val ms = part.substring(0, at).toLongOrNull() ?: return@mapNotNull null
                val units = part.substring(at + 1).toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null
                ms to units
            }

        /** The numbers of [stop], stored after its code. */
        fun detailOf(stop: AimiTrialRules.Stop): String = when (stop) {
            is AimiTrialRules.Stop.Low   -> fmt(stop.bgMgdl)
            is AimiTrialRules.Stop.Below -> "${fmt(stop.pct)};${fmt(stop.baselinePct)}"
            is AimiTrialRules.Stop.Range -> "${fmt(stop.pct)};${fmt(stop.baselinePct)}"
        }

        /** One decimal, no locale. */
        fun fmt(value: Double): String {
            val tenths = round(value * 10.0).toLong()
            val sign = if (tenths < 0) "-" else ""
            val a = abs(tenths)
            return "$sign${a / 10}.${a % 10}"
        }

        /** Two decimals, no locale (insulin in U on the screen). */
        fun fmt2(value: Double): String {
            if (!value.isFinite()) return "-"
            val hundredths = round(value * 100.0).toLong()
            val sign = if (hundredths < 0) "-" else ""
            val a = abs(hundredths)
            val cents = a % 100
            return "$sign${a / 100}.${if (cents < 10) "0" else ""}$cents"
        }
    }
}
