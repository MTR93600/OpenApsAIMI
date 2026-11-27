package app.aaps.plugins.aps.openAPSAIMI

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock

import androidx.collection.LongSparseArray
import app.aaps.core.data.model.TDD
import app.aaps.core.interfaces.stats.TIR
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.stats.TirCalculator
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Per-`determine_basal` invocation caches for suspend stats calls (`runBlocking`).
 *
 * **TDD 24h** — [TddCalculator.calculateDaily]`(-24, 0)` is read from several places in one
 * `determine_basal` pass. Caching avoids redundant DB work.
 *
 * **TDD 1d** — [TddCalculator.calculate]`(1, allowMissingDays = false)` mid-pipeline and again for safety.
 *
 * **TIR** — [TirCalculator.calculate]`(1, 65, 180)` after warmup block; [storeTir65180FromWarmup] fills the cache
 * from the existing warmup `runBlocking` to avoid a second identical suspend call.
 *
 * Call [beginInvocation] once at the start of each `determine_basal` pass. Thread-safe.
 *
 * **Not covered here** (still `runBlocking` in `DetermineBasalaimiSMB2`): basal history init;
 * boluses in finalize path; open-agent boluses; site changes; newest SMB bolus;
 * warmup COB + notes (single grouped block); recent bolus count; bolusesHistory;
 * [TddCalculator.calculate]`(2, false)`; HealthConnect steps/HR; other [TirCalculator] ranges
 * (daily/hour/3d).
 *
 * **Record and replay** — [observe] sets an observer that sees every state handed to the tick, and
 * [seed] gives fixed states so that no loader runs. Nothing is attached in normal use, and then each
 * of the three state functions only adds one null check before the code it always ran.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class DetermineBasalInvocationCaches {
    companion object {
        private const val STALE_AGE_MS = 120_000L

        /** Name the observer gets for [getTdd24hTotalAmountState]. */
        const val NAME_TDD_24H = "tdd24h"

        /** Name the observer gets for [getTddCalculate1DaySparseState]. */
        const val NAME_TDD_1_DAY = "tdd1Day"

        /** Name the observer gets for [getTirCalculate1Day65180State]. */
        const val NAME_TIR_1_DAY_65_180 = "tir1Day65180"

        /** Reason of the `Missing` state handed out for a seeded list that is empty. */
        const val SEED_EMPTY_REASON = "seed_empty"
    }

    /** Null in normal use. Set only while a tick is recorded ([observe]) or replayed ([seed]). */
    private val seam = AtomicReference<Seam?>(null)

    private val lock = AapsLock()
    private var invocationSeq: Long = 0L

    private var cachedTdd24hSeq: Long = -1L
    private var cachedTdd24hTotalAmount: Double? = null

    private var cachedTdd1DaySparseSeq: Long = -1L
    private var cachedTdd1DaySparse: LongSparseArray<TDD>? = null

    private var cachedTir65180Seq: Long = -1L
    private var cachedTir65180: LongSparseArray<TIR>? = null
    private val tdd24Ref = AtomicReference<Double?>(null)
    private val tdd1DayRef = AtomicReference<LongSparseArray<TDD>?>(null)
    private val tir1DayRef = AtomicReference<LongSparseArray<TIR>?>(null)
    private val tdd24TsRef = AtomicReference<Long?>(null)
    private val tdd1DayTsRef = AtomicReference<Long?>(null)
    private val tir1DayTsRef = AtomicReference<Long?>(null)
    private val tdd24InFlight = AtomicBoolean(false)
    private val tdd1DayInFlight = AtomicBoolean(false)
    private val tir1DayInFlight = AtomicBoolean(false)
    private val ioScope = CoroutineScope(SupervisorJob() + aapsIoDispatcher)

    /**
     * Sets the observer that is called with every state handed out by [getTdd24hTotalAmountState],
     * [getTddCalculate1DaySparseState] and [getTirCalculate1Day65180State], on the calling thread and
     * in the order of the calls. The name is one of [NAME_TDD_24H], [NAME_TDD_1_DAY] and
     * [NAME_TIR_1_DAY_65_180]. Null removes it. The `...Cached` functions go through the state
     * functions, so they are seen too.
     *
     * While an observer or a seed is set, the clock reads the loader side makes on the calling thread
     * are kept out of a clock recording, see [AimiClockSource.untracked]: a replay that is seeded does
     * not make them. So set an observer here whenever [AimiClockSource] records a tick.
     */
    fun observe(observer: ((name: String, state: AsyncDataState<*>) -> Unit)?) {
        seam.store(seamOrNull(observer, seam.load()?.seeded))
    }

    /**
     * Makes the three state functions hand out these fixed states and start no loader.
     *
     * Each list is handed out in order, one state per call, as an observer recorded them. When a list
     * runs out its last state is handed out again, so a list of one state is a fixed value. An empty
     * list gives a `Missing` state with the reason [SEED_EMPTY_REASON].
     */
    fun seed(
        tdd24h: List<AsyncDataState<Double>>,
        tdd1Day: List<AsyncDataState<LongSparseArray<TDD>>>,
        tir1Day: List<AsyncDataState<LongSparseArray<TIR>>>,
    ) {
        val seeded = Seeded(SeededStates(tdd24h), SeededStates(tdd1Day), SeededStates(tir1Day))
        seam.store(Seam(seam.load()?.observer, seeded))
    }

    /** Ends [seed]: the state functions read their caches and start their loaders again. */
    fun unseed() {
        seam.store(seamOrNull(seam.load()?.observer, null))
    }

    private fun seamOrNull(observer: ((name: String, state: AsyncDataState<*>) -> Unit)?, seeded: Seeded?): Seam? =
        if (observer == null && seeded == null) null else Seam(observer, seeded)

    private class SeededStates<T>(private val states: List<AsyncDataState<T>>) {
        private val next = AtomicInt(0)

        fun take(): AsyncDataState<T> {
            if (states.isEmpty()) return AsyncDataState.Missing(SEED_EMPTY_REASON)
            return states[next.fetchAndAdd(1).coerceAtMost(states.lastIndex)]
        }
    }

    private class Seeded(
        val tdd24h: SeededStates<Double>,
        val tdd1Day: SeededStates<LongSparseArray<TDD>>,
        val tir1Day: SeededStates<LongSparseArray<TIR>>,
    )

    private class Seam(val observer: ((name: String, state: AsyncDataState<*>) -> Unit)?, val seeded: Seeded?) {

        /** The seeded state when there is one, else the loaded one; the observer is told either way. */
        fun <T> handOut(name: String, seededStates: SeededStates<T>?, load: () -> AsyncDataState<T>): AsyncDataState<T> {
            val state = seededStates?.take() ?: AimiClockSource.untracked(load)
            observer?.invoke(name, state)
            return state
        }
    }

    fun beginInvocation() {
        lock.withLock {
            invocationSeq++
        }
    }

    /**
     * Call when `determine_basal` exits via uncaught exception after [beginInvocation].
     * Bumps the sequence so async stats work from a failed tick cannot be mistaken for the next pass.
     */
    fun abandonInvocationAfterUnhandledError() {
        lock.withLock {
            invocationSeq++
        }
    }

    fun getTdd24hTotalAmountCached(tddCalculator: TddCalculator): Double? {
        return getTdd24hTotalAmountState(tddCalculator).valueOrNull()
    }

    fun getTdd24hTotalAmountState(tddCalculator: TddCalculator): AsyncDataState<Double> {
        val active = seam.load() ?: return loadTdd24hTotalAmountState(tddCalculator)
        return active.handOut(NAME_TDD_24H, active.seeded?.tdd24h) { loadTdd24hTotalAmountState(tddCalculator) }
    }

    private fun loadTdd24hTotalAmountState(tddCalculator: TddCalculator): AsyncDataState<Double> {
        lock.withLock {
            if (cachedTdd24hSeq == invocationSeq) {
                return cachedTdd24hTotalAmount?.let { AsyncDataState.Fresh(it) }
                    ?: AsyncDataState.Missing("tdd24h_not_ready")
            }
            refreshTdd24hAsync(tddCalculator)
            val total = tdd24Ref.load()
            cachedTdd24hTotalAmount = total
            cachedTdd24hSeq = invocationSeq
            val ts = tdd24TsRef.load()
            return when {
                total == null -> AsyncDataState.Missing("tdd24h_missing")
                ts == null -> AsyncDataState.Stale(total, STALE_AGE_MS)
                else -> {
                    val age = (aimiWallClockMs() - ts).coerceAtLeast(0L)
                    if (age <= STALE_AGE_MS) AsyncDataState.Fresh(total, age) else AsyncDataState.Stale(total, age)
                }
            }
        }
    }

    fun getTddCalculate1DaySparseCached(tddCalculator: TddCalculator): LongSparseArray<TDD>? {
        return getTddCalculate1DaySparseState(tddCalculator).valueOrNull()
    }

    fun getTddCalculate1DaySparseState(tddCalculator: TddCalculator): AsyncDataState<LongSparseArray<TDD>> {
        val active = seam.load() ?: return loadTddCalculate1DaySparseState(tddCalculator)
        return active.handOut(NAME_TDD_1_DAY, active.seeded?.tdd1Day) { loadTddCalculate1DaySparseState(tddCalculator) }
    }

    private fun loadTddCalculate1DaySparseState(tddCalculator: TddCalculator): AsyncDataState<LongSparseArray<TDD>> {
        lock.withLock {
            if (cachedTdd1DaySparseSeq == invocationSeq) {
                return cachedTdd1DaySparse?.let { AsyncDataState.Fresh(it) }
                    ?: AsyncDataState.Missing("tdd_1day_sparse_not_ready")
            }
            refreshTdd1DayAsync(tddCalculator)
            val r = tdd1DayRef.load()
            cachedTdd1DaySparse = r
            cachedTdd1DaySparseSeq = invocationSeq
            val ts = tdd1DayTsRef.load()
            return when {
                r == null -> AsyncDataState.Missing("tdd_1day_sparse_missing")
                ts == null -> AsyncDataState.Stale(r, STALE_AGE_MS)
                else -> {
                    val age = (aimiWallClockMs() - ts).coerceAtLeast(0L)
                    if (age <= STALE_AGE_MS) AsyncDataState.Fresh(r, age) else AsyncDataState.Stale(r, age)
                }
            }
        }
    }

    fun getTirCalculate1Day65180Cached(tirCalculator: TirCalculator): LongSparseArray<TIR> {
        return getTirCalculate1Day65180State(tirCalculator).valueOrNull() ?: LongSparseArray()
    }

    fun getTirCalculate1Day65180State(tirCalculator: TirCalculator): AsyncDataState<LongSparseArray<TIR>> {
        val active = seam.load() ?: return loadTirCalculate1Day65180State(tirCalculator)
        return active.handOut(NAME_TIR_1_DAY_65_180, active.seeded?.tir1Day) { loadTirCalculate1Day65180State(tirCalculator) }
    }

    private fun loadTirCalculate1Day65180State(tirCalculator: TirCalculator): AsyncDataState<LongSparseArray<TIR>> {
        lock.withLock {
            if (cachedTir65180Seq == invocationSeq && cachedTir65180 != null) {
                return AsyncDataState.Fresh(cachedTir65180!!)
            }
        }
        refreshTir1DayAsync(tirCalculator)
        val r = tir1DayRef.load() ?: LongSparseArray()
        lock.withLock {
            cachedTir65180 = r
            cachedTir65180Seq = invocationSeq
        }
        if (r.size() == 0) return AsyncDataState.Missing("tir_1day_65180_missing")
        val ts = tir1DayTsRef.load()
        if (ts == null) return AsyncDataState.Stale(r, STALE_AGE_MS)
        val age = (aimiWallClockMs() - ts).coerceAtLeast(0L)
        return if (age <= STALE_AGE_MS) AsyncDataState.Fresh(r, age) else AsyncDataState.Stale(r, age)
    }

    fun storeTir65180FromWarmup(result: LongSparseArray<TIR>) {
        lock.withLock {
            cachedTir65180 = result
            cachedTir65180Seq = invocationSeq
        }
        tir1DayRef.store(result)
        tir1DayTsRef.store(aimiWallClockMs())
    }

    private fun refreshTdd24hAsync(tddCalculator: TddCalculator) {
        if (!tdd24InFlight.compareAndSet(false, true)) return
        ioScope.launch {
            try {
                tdd24Ref.store(tddCalculator.calculateDaily(-24, 0)?.totalAmount)
                tdd24TsRef.store(aimiWallClockMs())
            } finally {
                tdd24InFlight.store(false)
            }
        }
    }

    private fun refreshTdd1DayAsync(tddCalculator: TddCalculator) {
        if (!tdd1DayInFlight.compareAndSet(false, true)) return
        ioScope.launch {
            try {
                tdd1DayRef.store(tddCalculator.calculate(1, allowMissingDays = false))
                tdd1DayTsRef.store(aimiWallClockMs())
            } finally {
                tdd1DayInFlight.store(false)
            }
        }
    }

    private fun refreshTir1DayAsync(tirCalculator: TirCalculator) {
        if (!tir1DayInFlight.compareAndSet(false, true)) return
        ioScope.launch {
            try {
                tir1DayRef.store(tirCalculator.calculate(1, 65.0, 180.0))
                tir1DayTsRef.store(aimiWallClockMs())
            } finally {
                tir1DayInFlight.store(false)
            }
        }
    }
}
