package app.aaps.plugins.libre3

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

internal actual fun libre3BleExecutor(threadName: String): Libre3BleExecutor =
    Libre3AndroidBleExecutor(threadName)

/**
 * The single-threaded executor the driver has always used, behind [Libre3BleExecutor].
 *
 * Daemon, so a stuck session cannot keep the process alive, and named so a thread dump says which
 * slot is blocked in the handshake. `shutdownNow` still interrupts the running cycle, which is what
 * cuts [libre3Sleep] short.
 */
private class Libre3AndroidBleExecutor(threadName: String) : Libre3BleExecutor {

    private val delegate: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, threadName).apply { isDaemon = true }
    }

    /** Throws `RejectedExecutionException` after [shutdownNow], exactly as before. */
    override fun execute(block: () -> Unit) {
        delegate.execute(block)
    }

    /** Also interrupts the running cycle, which is what cuts `libre3Sleep` short. */
    override fun shutdownNow() {
        delegate.shutdownNow()
    }

    override val isShutdown: Boolean
        get() = delegate.isShutdown
}
