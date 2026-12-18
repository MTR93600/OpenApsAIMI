package app.aaps.core.interfaces.concurrent

/**
 * Waits for a set of threads to finish, with one deadline for the whole wait.
 *
 * Written for the pump emulators, where a test has to let the background work finish before it
 * tears Mockito down. Each of them had its own `thread.join(timeout)` over a snapshot of the list,
 * and all of them flaked on a loaded machine for the same three reasons:
 *
 * 1. **`join` says nothing.** It returns whether the thread finished or not, so a thread that ran
 *    out of time was simply left running. The test then looked at half-finished state and failed
 *    somewhere else, on an assertion that had nothing to do with the real cause. That is the worst
 *    of the three, because it turns a slow machine into a red build blamed on whatever was
 *    committed that day.
 * 2. **The budget was per thread.** Three threads could take three times the timeout while the
 *    caller believed it had waited once.
 * 3. **A thread started during the wait was missed**, because the list was read once at the start.
 *    The emulators do exactly that: delivering a bolus starts the history events.
 *
 * So this is a deadline shared by everything the call covers, and it ends as soon as nothing is
 * running. A healthy machine still leaves in microseconds. A loaded one takes longer and still
 * passes, which is the point: the old timeouts were not a rule about the emulator, they were a
 * guess about how fast the machine would be.
 *
 * And when the deadline really does pass, this raises. A thread still running at teardown is
 * exactly the race these waits exist to prevent, so saying so, with the thread's name, beats
 * letting the test fail later for a reason nobody can read.
 */

/** How long a wait may take in all. Generous on purpose: the wait ends as soon as it can. */
const val DEFAULT_THREAD_WAIT_MS = 10_000L

/**
 * Waits until [snapshot] has no live thread left, or the deadline passes.
 *
 * [snapshot] is read again on every turn, so a thread started while waiting is waited for too.
 *
 * @param what names the waiter in the failure, for a reader who has only the stack trace
 * @param timeoutMs the budget for the whole wait, not for each thread
 * @throws IllegalStateException when something is still running at the deadline
 */
fun awaitThreadsFinished(what: String, timeoutMs: Long = DEFAULT_THREAD_WAIT_MS, snapshot: () -> List<Thread>) {
    val deadline = System.nanoTime() + timeoutMs * 1_000_000
    while (true) {
        val alive = snapshot().filter { it.isAlive }
        if (alive.isEmpty()) return
        val leftMs = (deadline - System.nanoTime()) / 1_000_000
        if (leftMs <= 0) {
            throw IllegalStateException(
                "$what: ${alive.size} thread(s) still running after ${timeoutMs}ms: " +
                    alive.joinToString(", ") { it.name },
            )
        }
        // Wait on one of them rather than sleeping: a thread that ends early wakes us at once.
        alive.first().join(leftMs.coerceAtMost(THREAD_WAIT_SLICE_MS))
    }
}

/**
 * How long one turn of the loop waits before it looks at the list again.
 *
 * It only bounds how quickly a newly started thread is noticed. It does not bound the wait.
 */
private const val THREAD_WAIT_SLICE_MS = 50L
