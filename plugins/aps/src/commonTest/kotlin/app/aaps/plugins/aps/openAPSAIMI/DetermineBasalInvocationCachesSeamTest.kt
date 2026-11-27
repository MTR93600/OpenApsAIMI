package app.aaps.plugins.aps.openAPSAIMI

import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.AverageTDD
import app.aaps.core.data.model.TDD
import app.aaps.core.interfaces.stats.TIR
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.stats.TirCalculator
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest

/**
 * The record and replay seam of [DetermineBasalInvocationCaches]: the observer and the seeded states.
 *
 * The loaders of the real class run on the IO dispatcher. The fake calculators below wait on a gate,
 * so a loader that was started never stores a value while a test still looks at the cache.
 */
@OptIn(ExperimentalAtomicApi::class)
class DetermineBasalInvocationCachesSeamTest {

    private class CountingTddCalculator : TddCalculator {

        val calls = AtomicInt(0)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()

        private suspend fun countAndWait() {
            calls.fetchAndAdd(1)
            started.complete(Unit)
            gate.await()
        }

        override suspend fun calculate(timestamp: Long, days: Long, allowMissingDays: Boolean): LongSparseArray<TDD>? {
            countAndWait()
            return null
        }

        override suspend fun calculate(days: Long, allowMissingDays: Boolean): LongSparseArray<TDD>? {
            countAndWait()
            return null
        }

        override suspend fun calculateToday(): TDD? {
            countAndWait()
            return null
        }

        override suspend fun calculateDaily(startHours: Long, endHours: Long): TDD? {
            countAndWait()
            return null
        }

        override suspend fun calculateDaily(timestamp: Long, startHours: Long, endHours: Long): TDD? {
            countAndWait()
            return null
        }

        override suspend fun calculateInterval(startTime: Long, endTime: Long, allowMissingData: Boolean): TDD? {
            countAndWait()
            return null
        }

        override suspend fun calculateIntervalWithCachedDays(startTime: Long, endTime: Long, allowMissingData: Boolean): TDD? {
            countAndWait()
            return null
        }

        override fun averageTDD(tdds: LongSparseArray<TDD>?): AverageTDD? = null
    }

    private class FakeTir : TIR {

        override val date: Long = 0L
        override val lowThreshold: Double = 65.0
        override val highThreshold: Double = 180.0
        override var below: Int = 0
        override var inRange: Int = 0
        override var above: Int = 0
        override var error: Int = 0
        override var count: Int = 0
        override fun error() = Unit
        override fun below() = Unit
        override fun inRange() = Unit
        override fun above() = Unit
        override fun belowPct(): Double = 0.0
        override fun inRangePct(): Double = 0.0
        override fun abovePct(): Double = 0.0
    }

    private class CountingTirCalculator : TirCalculator {

        val calls = AtomicInt(0)
        val gate = CompletableDeferred<Unit>()

        override suspend fun calculate(days: Long, lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> {
            calls.fetchAndAdd(1)
            gate.await()
            return LongSparseArray()
        }

        override fun averageTIR(tirs: LongSparseArray<TIR>): TIR = FakeTir()

        override fun calculateHour(lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> = LongSparseArray()

        override fun calculateDaily(lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> = LongSparseArray()
    }

    private val tdd = CountingTddCalculator()
    private val tir = CountingTirCalculator()

    @AfterTest
    fun letStartedLoadersEnd() {
        tdd.gate.complete(Unit)
        tir.gate.complete(Unit)
        AimiClockSource.endRecording()
    }

    @Test
    fun `with nothing attached the first state of a tick is missing and a loader is started`() = runTest {
        val caches = DetermineBasalInvocationCaches()
        caches.beginInvocation()

        assertEquals<AsyncDataState<Double>>(
            AsyncDataState.Missing("tdd24h_missing"),
            caches.getTdd24hTotalAmountState(tdd),
        )
        // A second read in the same tick does not start a second loader.
        assertEquals<AsyncDataState<Double>>(
            AsyncDataState.Missing("tdd24h_not_ready"),
            caches.getTdd24hTotalAmountState(tdd),
        )

        tdd.started.await()
        assertEquals(1, tdd.calls.load())
    }

    @Test
    fun `the observer sees every state handed out and the states are the unobserved ones`() {
        val caches = DetermineBasalInvocationCaches()
        val seen = mutableListOf<Pair<String, AsyncDataState<*>>>()
        caches.observe { name, state -> seen.add(name to state) }
        caches.beginInvocation()

        val first = caches.getTdd24hTotalAmountState(tdd)
        val second = caches.getTdd24hTotalAmountState(tdd)
        val throughCached = caches.getTdd24hTotalAmountCached(tdd)
        val oneDay = caches.getTddCalculate1DaySparseState(tdd)
        val tirState = caches.getTirCalculate1Day65180State(tir)

        assertEquals<AsyncDataState<Double>>(AsyncDataState.Missing("tdd24h_missing"), first)
        assertEquals<AsyncDataState<Double>>(AsyncDataState.Missing("tdd24h_not_ready"), second)
        assertEquals(null, throughCached)
        assertEquals<AsyncDataState<LongSparseArray<TDD>>>(AsyncDataState.Missing("tdd_1day_sparse_missing"), oneDay)
        assertEquals<AsyncDataState<LongSparseArray<TIR>>>(AsyncDataState.Missing("tir_1day_65180_missing"), tirState)

        assertEquals(
            listOf<Pair<String, AsyncDataState<*>>>(
                DetermineBasalInvocationCaches.NAME_TDD_24H to first,
                DetermineBasalInvocationCaches.NAME_TDD_24H to second,
                DetermineBasalInvocationCaches.NAME_TDD_24H to AsyncDataState.Missing("tdd24h_not_ready"),
                DetermineBasalInvocationCaches.NAME_TDD_1_DAY to oneDay,
                DetermineBasalInvocationCaches.NAME_TIR_1_DAY_65_180 to tirState,
            ),
            seen,
        )

        caches.observe(null)
        caches.getTdd24hTotalAmountState(tdd)
        assertEquals(5, seen.size)
    }

    @Test
    fun `seeded states are handed out in order and no loader is called`() {
        val caches = DetermineBasalInvocationCaches()
        val seen = mutableListOf<String>()
        caches.observe { name, _ -> seen.add(name) }
        val oneDayTdd = LongSparseArray<TDD>()

        caches.seed(
            tdd24h = listOf(AsyncDataState.Fresh(41.5, 1200L), AsyncDataState.Fresh(41.5)),
            tdd1Day = listOf(AsyncDataState.Stale(oneDayTdd, 130_000L)),
            tir1Day = emptyList(),
        )
        caches.beginInvocation()

        assertEquals<AsyncDataState<Double>>(AsyncDataState.Fresh(41.5, 1200L), caches.getTdd24hTotalAmountState(tdd))
        assertEquals<AsyncDataState<Double>>(AsyncDataState.Fresh(41.5, 0L), caches.getTdd24hTotalAmountState(tdd))
        // The list ran out: the last state is handed out again.
        assertEquals<AsyncDataState<Double>>(AsyncDataState.Fresh(41.5, 0L), caches.getTdd24hTotalAmountState(tdd))
        assertEquals(41.5, caches.getTdd24hTotalAmountCached(tdd))
        assertEquals<AsyncDataState<LongSparseArray<TDD>>>(
            AsyncDataState.Stale(oneDayTdd, 130_000L),
            caches.getTddCalculate1DaySparseState(tdd),
        )
        assertEquals<AsyncDataState<LongSparseArray<TIR>>>(
            AsyncDataState.Missing(DetermineBasalInvocationCaches.SEED_EMPTY_REASON),
            caches.getTirCalculate1Day65180State(tir),
        )
        assertEquals(0, caches.getTirCalculate1Day65180Cached(tir).size())

        assertEquals(0, tdd.calls.load())
        assertEquals(0, tir.calls.load())
        assertEquals(
            listOf(
                DetermineBasalInvocationCaches.NAME_TDD_24H,
                DetermineBasalInvocationCaches.NAME_TDD_24H,
                DetermineBasalInvocationCaches.NAME_TDD_24H,
                DetermineBasalInvocationCaches.NAME_TDD_24H,
                DetermineBasalInvocationCaches.NAME_TDD_1_DAY,
                DetermineBasalInvocationCaches.NAME_TIR_1_DAY_65_180,
                DetermineBasalInvocationCaches.NAME_TIR_1_DAY_65_180,
            ),
            seen,
        )
    }

    @Test
    fun `after unseed the loaders are used again`() = runTest {
        val caches = DetermineBasalInvocationCaches()
        caches.seed(tdd24h = listOf(AsyncDataState.Fresh(41.5)), tdd1Day = emptyList(), tir1Day = emptyList())
        caches.beginInvocation()
        assertEquals(41.5, caches.getTdd24hTotalAmountCached(tdd))

        caches.unseed()

        assertEquals<AsyncDataState<Double>>(
            AsyncDataState.Missing("tdd24h_missing"),
            caches.getTdd24hTotalAmountState(tdd),
        )
        tdd.started.await()
        assertEquals(1, tdd.calls.load())
    }

    @Test
    fun `the clock read of the loader side is not in a clock recording while an observer is set`() {
        val caches = DetermineBasalInvocationCaches()
        val oneDayTir = LongSparseArray<TIR>()
        oneDayTir.put(1L, FakeTir())
        caches.storeTir65180FromWarmup(oneDayTir)
        caches.observe { _, _ -> }
        // A new tick: the value stored above is now read through the path that works out its age.
        caches.beginInvocation()

        AimiClockSource.beginRecording()
        val before = aimiWallClockMs()
        val state = caches.getTirCalculate1Day65180State(tir)
        val after = aimiWallClockMs()
        val recorded = AimiClockSource.endRecording()

        assertTrue(state is AsyncDataState.Fresh, "expected a fresh state with an age, got $state")
        assertEquals(listOf(before, after), recorded)
    }
}
