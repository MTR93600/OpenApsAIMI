// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.enrich.LastCarbAge
import app.aaps.plugins.aimilearning.history.CarbsEntry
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

/**
 * The features of `aimi-uam-v1` that the host does not send (spec 7 section 4): the four TDD values
 * (features 10 to 13) and the age of the last carbs (feature 16). The capture computes them from the
 * treatments when it writes the sample; at the tick there is no time for that read.
 *
 * So the treatments are read off the tick, on [scope], and kept in memory:
 * - the TDD over 8 days, at most every [TDD_REFRESH_MS], because it changes slowly and the read is
 *   heavy (a TDD read on every loop run drained the battery before);
 * - the carbs of the last 6 hours, at most every [CARBS_REFRESH_MS].
 *
 * The tick only reads memory. Known limits, both one way: a value computed at the last read, not at
 * the tick; a carbs entry made after the last read is seen one loop run later (the meal signal of
 * the request, feature 28, already has it). A TDD older than [TDD_MAX_AGE_MS], or from another local
 * day (the "previous day" TDD would be wrong), is not used: the required TDD features are then
 * missing and the model is not called on this tick.
 */
class MlValueTickContext(
    private val historySource: MlHistorySource,
    private val scope: CoroutineScope,
    private val timeZone: () -> TimeZone,
    private val logError: (String) -> Unit,
) : MlValueTickFacts {

    /** What the tick reads. [tddAtMs] is when [tdd] was computed. */
    class Snapshot(
        val tdd: TddFeatures?,
        val tddAtMs: Long,
        val tddLocalDay: LocalDate?,
        val carbs: List<CarbsEntry>,
        val carbsAtMs: Long,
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
        if (request.tdd) {
            val history = historySource.load(HistoryWindow(now - HistoryWindow.TREATMENTS_BEFORE_MS, now - HistoryWindow.RECENT_BEFORE_MS, now))
            tdd = TreatmentTdd.features(history, now, timeZone())
            tddAt = now
            tddDay = localDay(now)
            carbs = history.carbs
            carbsAt = now
        } else if (request.carbs) {
            val recent = now - HistoryWindow.RECENT_BEFORE_MS
            carbs = historySource.load(HistoryWindow(recent, recent, now)).carbs
            carbsAt = now
        }
        lock.withLock { snapshot = Snapshot(tdd, tddAt, tddDay, carbs, carbsAt) }
    }

    private fun localDay(ms: Long): LocalDate = Instant.fromEpochMilliseconds(ms).toLocalDateTime(timeZone()).date

    companion object {

        const val TDD_REFRESH_MS = 30 * 60_000L
        const val TDD_MAX_AGE_MS = 90 * 60_000L
        const val CARBS_REFRESH_MS = 4 * 60_000L
        const val CARBS_MAX_AGE_MS = 20 * 60_000L
    }
}
