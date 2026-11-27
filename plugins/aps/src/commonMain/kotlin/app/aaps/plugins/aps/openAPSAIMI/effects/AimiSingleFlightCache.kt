package app.aaps.plugins.aps.openAPSAIMI.effects

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The read-ahead cache the tick uses for every slow read: one value, plus a guard that keeps a
 * second refresh from starting while the first is still running.
 *
 * The reference writes this shape out by hand thirteen times, once per cached read, always the same
 * five lines:
 *
 * ```
 * if (!xRefreshInFlight.compareAndSet(false, true)) return
 * determineIoScope.launch {
 *     try { xRef.set(<slow read>) }
 *     catch (_: Exception) { xRef.set(<fallback>) }
 *     finally { xRefreshInFlight.set(false) }
 * }
 * ```
 *
 * **This cache never waits.** [refresh] starts the read and returns at once, so the [get] that
 * follows it in the same tick hands back the value the *previous* tick stored, or [initial] on the
 * very first call. That staleness is the design, not a defect: the decision thread must not block on
 * a database. Any change here that made [get] await the read would move a value by one tick, and
 * several of these values reach the ISF, so it would change a dose.
 *
 * The guard is released inside the coroutine's `finally`, which means it stays taken for the whole
 * duration of the slow read. A caller that arrives meanwhile is told nothing and simply reads the
 * older value. That is what keeps thirteen caches from queueing thirteen database reads per tick.
 *
 * The decision of *what* to read and *what* to fall back to stays with the caller. This class holds
 * no clinical rule; it only owns the value, the guard and the launch.
 *
 * `kotlin.concurrent.atomics` is still experimental in Kotlin 2.4.10, so the opt-in below is needed.
 * It is kept on this class rather than set as a compiler flag, so that the experimental API stays
 * inside this one file and the thirteen call sites do not have to opt in to anything.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class AimiSingleFlightCache<T>(private val initial: T, val name: String = "") {

    private val value = AtomicReference(initial)
    private val inFlight = AtomicBoolean(false)

    /** Null in normal use. Set only while a tick is recorded ([observe]) or replayed ([freeze]). */
    private val seam = AtomicReference<Seam<T>?>(null)

    /**
     * The value stored by the last refresh that finished, or `initial` if none has. Never blocks.
     *
     * After [freeze] it is the frozen value. An observer set with [observe] is told the value that
     * is returned.
     */
    fun get(): T {
        val active = seam.load() ?: return value.load()
        val pinned = active.frozen
        val result = if (pinned != null) pinned.value else value.load()
        active.observer?.invoke(name, result)
        return result
    }

    /**
     * Sets the observer that is called on every [get] with [name] and the value [get] returns, on the
     * thread that called [get]. Null removes it. For recording a tick; nothing observes in normal use.
     */
    fun observe(observer: ((name: String, value: T) -> Unit)?) {
        seam.store(seamOrNull(observer, seam.load()?.frozen))
    }

    /**
     * Makes [get] return [fixed] from now on and makes [refresh] do nothing, so no read is started.
     * For replaying a tick. A refresh that is already running still finishes, but [get] does not show
     * its value while the cache is frozen. The same holds for a value written with [set].
     */
    fun freeze(fixed: T) {
        seam.store(Seam(seam.load()?.observer, Frozen(fixed)))
    }

    /** Ends [freeze]: [get] returns the stored value again and [refresh] works again. */
    fun unfreeze() {
        seam.store(seamOrNull(seam.load()?.observer, null))
    }

    private fun seamOrNull(observer: ((name: String, value: T) -> Unit)?, frozen: Frozen<T>?): Seam<T>? =
        if (observer == null && frozen == null) null else Seam(observer, frozen)

    private class Frozen<T>(val value: T)

    private class Seam<T>(val observer: ((name: String, value: T) -> Unit)?, val frozen: Frozen<T>?)

    /**
     * Writes the value without going through a refresh.
     *
     * Only for the one place the reference does this: the trajectory refresh stores the effective
     * profile it had to read anyway, so the profile cache does not read it a second time.
     */
    fun set(newValue: T) = value.store(newValue)

    /** Whether a refresh is running right now. For tests; the tick never asks. */
    fun isRefreshing(): Boolean = inFlight.load()

    /**
     * Starts a refresh unless one is already running, and returns at once either way.
     *
     * [load] runs on [scope], so the dispatcher is the scope's. [onFailure] produces the value to
     * store when [load] throws; it is evaluated inside the `catch`, so a fallback built from the
     * caller's arguments is computed at the same moment as in the reference, not earlier.
     *
     * Only [Exception] is caught, as in the reference. An `Error` escapes to the scope's handler.
     *
     * Does nothing at all while the cache is frozen, see [freeze].
     */
    fun refresh(scope: CoroutineScope, load: suspend () -> T, onFailure: () -> T) {
        if (seam.load()?.frozen != null) return
        if (inFlight.load()) return
        inFlight.store(true)
        scope.launch {
            try {
                value.store(load())
            } catch (_: Exception) {
                value.store(onFailure())
            } finally {
                inFlight.store(false)
            }
        }
    }
}
