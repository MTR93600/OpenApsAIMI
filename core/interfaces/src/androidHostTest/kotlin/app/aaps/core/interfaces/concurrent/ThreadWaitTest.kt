package app.aaps.core.interfaces.concurrent

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The wait a test does before it tears the emulator down.
 *
 * Each test here is one of the three ways the old `join(2000)` per thread went wrong. The last one
 * is the one that turned a loaded machine into a red build for a commit that had nothing to do
 * with it.
 */
class ThreadWaitTest {

    private val started = CopyOnWriteArrayList<Thread>()

    private fun runThread(block: () -> Unit): Thread =
        Thread(block).also { started += it; it.start() }

    @Test
    fun `it returns at once when nothing is running`() {
        awaitThreadsFinished("none", timeoutMs = 10_000) { emptyList() }
    }

    @Test
    fun `it waits for work that is still running`() {
        val gate = CountDownLatch(1)
        val done = AtomicBoolean(false)
        val thread = runThread {
            gate.await()
            done.set(true)
        }

        gate.countDown()
        awaitThreadsFinished("one", timeoutMs = 10_000) { listOf(thread) }

        assertTrue(done.get(), "the wait returned before the work had finished")
    }

    @Test
    fun `a thread started during the wait is waited for too`() {
        // The emulator does this: delivering a bolus starts the history events. Reading the list
        // once at the start missed the second thread, and the test tore down underneath it.
        val gate = CountDownLatch(1)
        val secondFinished = AtomicBoolean(false)
        val threads = CopyOnWriteArrayList<Thread>()
        threads += runThread {
            gate.await()
            threads += runThread { secondFinished.set(true) }
        }

        gate.countDown()
        awaitThreadsFinished("two", timeoutMs = 10_000) { threads.toList() }

        assertTrue(secondFinished.get(), "the second thread was not waited for")
    }

    @Test
    fun `the budget covers the whole wait and not each thread`() {
        // Three threads that never finish used to be allowed three times the timeout each.
        val gate = CountDownLatch(1)
        val threads = (1..3).map { runThread { gate.await() } }

        val start = System.nanoTime()
        assertThrows<IllegalStateException> { awaitThreadsFinished("three", timeoutMs = 300) { threads } }
        val tookMs = (System.nanoTime() - start) / 1_000_000

        assertTrue(tookMs < 900, "the wait took ${tookMs}ms, so the budget was spent per thread")
        gate.countDown()
    }

    @Test
    fun `work that never finishes raises and names the threads`() {
        // This is the whole point. Giving up quietly left the test looking at half finished state,
        // and it failed later on an assertion that said nothing about the real cause.
        val gate = CountDownLatch(1)
        val thread = runThread { gate.await() }
        thread.name = "stuck-one"

        val raised = assertThrows<IllegalStateException> {
            awaitThreadsFinished("pump emulator", timeoutMs = 200) { listOf(thread) }
        }

        assertTrue("pump emulator" in raised.message!!, raised.message!!)
        assertTrue("stuck-one" in raised.message!!, raised.message!!)
        gate.countDown()
    }

    @Test
    fun `a finished thread is not waited for again`() {
        val thread = runThread { }
        thread.join()

        awaitThreadsFinished("finished", timeoutMs = 200) { listOf(thread) }

        assertEquals(false, thread.isAlive)
    }

    @AfterEach
    fun stopEveryThread() {
        started.forEach { it.interrupt() }
        started.forEach { runCatching { it.join(2_000) } }
    }
}
