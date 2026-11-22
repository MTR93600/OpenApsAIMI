// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.enrich.ContextClassifier
import app.aaps.plugins.aimilearning.enrich.LastCarbAge
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.history.CarbsEntry
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.tdd.TddFeatures
import app.aaps.plugins.aimilearning.tdd.TreatmentTdd
import app.aaps.plugins.ml.MlHistorySource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** The tick values the host does not send. Memory reads only. */
interface MlValueTickFacts {

    /** On the tick: may ask for a new read, off the tick. */
    fun onTick(nowMs: Long)

    /** The TDD features for a tick at [tickMs], or null when none is fresh enough. */
    fun tddAt(tickMs: Long): TddFeatures?

    /** Minutes since the last carbs at [tickMs], or null (none in 6 hours, or not known). */
    fun lastCarbAgeMinAt(tickMs: Long): Int?
}

/** [MlValueTickFacts] and the context of the tick, for the OpenAPS SMB serving path. Memory reads only. */
interface MlSmbTickFacts : MlValueTickFacts {

    /**
     * The context of a tick at [tickMs] (spec 1 section 6.3, the same rules as the capture,
     * [ContextClassifier]), or null when it is not known: the readings and carbs in memory are too
     * old, or [bgMgdl] is not a number. [localHour] is the local hour of the tick, 0 to 23.
     */
    fun contextAt(tickMs: Long, bgMgdl: Double, shortAvgDeltaMgdl5m: Double?, cobG: Double?, localHour: Int): SampleContext?
}

/**
 * The features that the host does not send: the four TDD values (features 10 to 13 of `aimi-uam-v1`
 * and of `aimi-smb-core-v1`) and the age of the last carbs (feature 16 of both). The capture
 * computes them from the treatments when it writes the sample; at the tick there is no time for that
 * read. For the OpenAPS SMB path it also gives the context of the tick ([contextAt]), from the
 * readings and carbs of the last hours. One instance serves both hosts.
 *
 * So the treatments are read off the tick, on [scope], and kept in memory:
 * - the TDD over 8 days, at most every [TDD_REFRESH_MS], because it changes slowly and the read is
 *   heavy (a TDD read on every loop run drained the battery before);
 * - the carbs and the CGM readings of the last hours, at most every [CARBS_REFRESH_MS].
 *
 * The tick only reads memory. Known limits, both one way: a value computed at the last read, not at
 * the tick; a carbs entry made after the last read is seen one loop run later (the meal signal of
 * the request, feature 28, already has it). A TDD older than [TDD_MAX_AGE_MS], or from another local
 * day (the "previous day" TDD would be wrong), is not used: the required TDD features are then
 * missing and the model is not called on this tick.
 *
 * Known limit of [contextAt]: a CGM reading that arrived after the last read is not seen (at most
 * [CONTEXT_MAX_AGE_MS]; usually [CARBS_REFRESH_MS]). The reading of the tick itself is always used:
 * a BG under 70 mg/dL at the tick gives the context "after a low".
 */
class MlValueTickContext(
    private val historySource: MlHistorySource,
    private val scope: CoroutineScope,
    private val timeZone: () -> TimeZone,
    private val logError: (String) -> Unit,
) : MlSmbTickFacts {

    /** What the tick reads. [tddAtMs] is when [tdd] was computed. */
    class Snapshot(
        val tdd: TddFeatures?,
        val tddAtMs: Long,
        val tddLocalDay: LocalDate?,
        val carbs: List<CarbsEntry>,
        val carbsAtMs: Long,
        /** The CGM readings of the last [GLUCOSE_KEEP_MS] before [carbsAtMs]. Read with the carbs. */
        val glucose: List<GlucoseEntry> = emptyList(),
    )

    private val lock = AapsLock()
    private var snapshot: Snapshot? = null
    private var lastTddAskMs = Long.MIN_VALUE
    private var lastCarbsAskMs = Long.MIN_VALUE
    private val requests = Channel<Request>(Channel.UNLIMITED)

    private class Request(val nowMs: Long, val tdd: Boolean, val carbs: Boolean)

    init {
        scope.launch { work() }
    }

    /** On the tick: asks for a new read when one is due. Memory work only. */
    override fun onTick(nowMs: Long) {
        val request = lock.withLock {
            val tdd = lastTddAskMs == Long.MIN_VALUE || nowMs - lastTddAskMs >= TDD_REFRESH_MS || nowMs < lastTddAskMs
            val carbs = lastCarbsAskMs == Long.MIN_VALUE || nowMs - lastCarbsAskMs >= CARBS_REFRESH_MS || nowMs < lastCarbsAskMs
            if (tdd) lastTddAskMs = nowMs
            if (carbs) lastCarbsAskMs = nowMs
            if (tdd || carbs) Request(nowMs, tdd, carbs) else null
        }
        if (request != null) requests.trySend(request)
    }

    override fun tddAt(tickMs: Long): TddFeatures? {
        val s = lock.withLock { snapshot } ?: return null
        val tdd = s.tdd ?: return null
        if (tickMs - s.tddAtMs > TDD_MAX_AGE_MS || tickMs < s.tddAtMs - TDD_MAX_AGE_MS) return null
        if (s.tddLocalDay != localDay(tickMs)) return null
        return tdd
    }

    /** Same rule as the capture ([LastCarbAge]). */
    override fun lastCarbAgeMinAt(tickMs: Long): Int? {
        val s = lock.withLock { snapshot } ?: return null
        if (tickMs - s.carbsAtMs > CARBS_MAX_AGE_MS) return null
        return LastCarbAge.minutes(TreatmentHistory(carbs = s.carbs), tickMs)
    }

    override fun contextAt(tickMs: Long, bgMgdl: Double, shortAvgDeltaMgdl5m: Double?, cobG: Double?, localHour: Int): SampleContext? {
        val s = lock.withLock { snapshot } ?: return null
        if (s.carbsAtMs == Long.MIN_VALUE) return null
        if (tickMs - s.carbsAtMs > CONTEXT_MAX_AGE_MS || tickMs < s.carbsAtMs - CONTEXT_MAX_AGE_MS) return null
        // No reading in the last hours: a recent low cannot be seen, so the context is not known (no adjustment).
        if (s.glucose.isEmpty()) return null
        return ContextClassifier.classify(
            history = TreatmentHistory(carbs = s.carbs, glucose = s.glucose),
            tickMs = tickMs,
            bgMgdl = bgMgdl,
            shortAvgDeltaMgdl5m = shortAvgDeltaMgdl5m,
            cobG = cobG,
            localHour = localHour,
        )
    }

    private suspend fun work() {
        while (true) {
            val request = requests.receive()
            try {
                read(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("AIMI_ML tick context read failed: ${e.message}")
            }
        }
    }

    private suspend fun read(request: Request) {
        val now = request.nowMs
        val old = lock.withLock { snapshot }
        var tdd = old?.tdd
        var tddAt = old?.tddAtMs ?: Long.MIN_VALUE
        var tddDay = old?.tddLocalDay
        var carbs = old?.carbs ?: emptyList()
        var carbsAt = old?.carbsAtMs ?: Long.MIN_VALUE
        var glucose = old?.glucose ?: emptyList()
        if (request.tdd) {
            val history = historySource.load(HistoryWindow(now - HistoryWindow.TREATMENTS_BEFORE_MS, now - HistoryWindow.RECENT_BEFORE_MS, now))
            tdd = TreatmentTdd.features(history, now, timeZone())
            tddAt = now
            tddDay = localDay(now)
            carbs = history.carbs
            glucose = history.glucose.filter { it.timestamp >= now - GLUCOSE_KEEP_MS }
            carbsAt = now
        } else if (request.carbs) {
            val recent = now - HistoryWindow.RECENT_BEFORE_MS
            val history = historySource.load(HistoryWindow(recent, recent, now))
            carbs = history.carbs
            glucose = history.glucose.filter { it.timestamp >= now - GLUCOSE_KEEP_MS }
            carbsAt = now
        }
        lock.withLock { snapshot = Snapshot(tdd, tddAt, tddDay, carbs, carbsAt, glucose) }
    }

    private fun localDay(ms: Long): LocalDate = Instant.fromEpochMilliseconds(ms).toLocalDateTime(timeZone()).date

    companion object {

        const val TDD_REFRESH_MS = 30 * 60_000L
        const val TDD_MAX_AGE_MS = 90 * 60_000L
        const val CARBS_REFRESH_MS = 4 * 60_000L
        const val CARBS_MAX_AGE_MS = 20 * 60_000L

        /** [contextAt] says "not known" when the readings and carbs in memory are older than this. */
        const val CONTEXT_MAX_AGE_MS = 10 * 60_000L

        /** The CGM readings kept for [contextAt]: two hours, more than the 60 minutes the rules read. */
        const val GLUCOSE_KEEP_MS = 2 * 60 * 60_000L
    }
}
