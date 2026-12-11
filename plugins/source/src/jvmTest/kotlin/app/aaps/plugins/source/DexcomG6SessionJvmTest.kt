package app.aaps.plugins.source

import app.aaps.plugins.dexcomg6.G6CgmDriver
import app.aaps.plugins.dexcomg6.G6ReadingListener
import app.aaps.plugins.dexcomg6.radio.G6BleScanner
import app.aaps.plugins.dexcomg6.radio.G6ScanHit
import app.aaps.plugins.dexcomg6.radio.G6ScanListener
import app.aaps.plugins.dexcomg6.store.G6SessionStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.Volatile
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The worker is a real thread here. The iOS and Android actuals use the same `thread` call.
 */
class DexcomG6SessionJvmTest {

    @Test
    fun runIsOffTheCallerThreadAndStopJoinsIt() {
        val caller = Thread.currentThread()
        val scanner = BlockingScanner()
        var opens = 0
        val session = DexcomG6Session(openDriver = {
            opens += 1
            driver(scanner)
        })
        assertTrue(session.start(object : G6ReadingListener {}, "8ABCDE"))
        assertTrue(scanner.awaitEntered())
        assertNotEquals(caller, scanner.thread)
        assertEquals("DexcomG6", scanner.thread?.name)
        assertFalse(session.start(object : G6ReadingListener {}, "8ABCDE"))
        assertEquals(1, opens)
        assertTrue(session.stop(2_000L))
        assertFalse(session.isRunning())
    }

    @Test
    fun stopBeforeTheWorkerEntersRunDoesNotLeaveTheLoopRunning() {
        val release = CountDownLatch(1)
        val scans = AtomicInteger(0)
        var worker: Thread? = null
        val scanner = object : G6BleScanner by BlockingScanner() {
            override fun awaitMatch(timeoutMs: Long, accept: (G6ScanHit) -> Boolean): G6ScanHit? {
                scans.incrementAndGet()
                return null
            }
        }
        val session = DexcomG6Session(
            openDriver = { driver(scanner) },
            startWorker = { block ->
                val t = thread(start = true, isDaemon = true, name = "DexcomG6") {
                    release.await()
                    block()
                }
                worker = t
                DexcomG6JoinHandle { timeoutMs ->
                    t.join(timeoutMs)
                    !t.isAlive
                }
            },
        )
        assertTrue(session.start(object : G6ReadingListener {}, "8abcde"))
        assertFalse(session.stop(200L))
        release.countDown()
        worker!!.join(1_000)
        assertFalse(worker!!.isAlive)
        assertEquals(0, scans.get())
        assertFalse(session.isRunning())
    }

    private fun driver(scanner: G6BleScanner) = G6CgmDriver(
        scanner = scanner,
        gatt = IdleGatt(),
        store = G6SessionStore(IdlePrefs()),
        nowMs = { 0L },
        sleep = {},
        echoToPlatform = false,
    )
}

private class BlockingScanner : G6BleScanner {
    private val entered = CountDownLatch(1)
    private val seen = AtomicReference<Thread?>(null)

    @Volatile
    private var stopped = false

    val thread: Thread? get() = seen.get()

    override fun startScan(listener: G6ScanListener) = Unit
    override fun stopScan() {
        stopped = true
    }

    override fun isScanning(): Boolean = !stopped

    override fun awaitMatch(timeoutMs: Long, accept: (G6ScanHit) -> Boolean): G6ScanHit? {
        seen.set(Thread.currentThread())
        entered.countDown()
        while (!stopped) Thread.sleep(20)
        return null
    }

    fun awaitEntered(): Boolean = entered.await(2, TimeUnit.SECONDS)
}
