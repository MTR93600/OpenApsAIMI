package app.aaps.plugins.source

import kotlin.native.concurrent.FutureState
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.time.Clock
import platform.posix.usleep

/**
 * Kotlin/Native has no `kotlin.concurrent.thread` in this version. A worker runs the blocking
 * driver off the main thread. [G6CgmDriver.stop][app.aaps.plugins.dexcomg6.G6CgmDriver.stop] is
 * what makes [join] return.
 */
@OptIn(ObsoleteWorkersApi::class)
actual fun startDexcomG6Worker(block: () -> Unit): DexcomG6JoinHandle {
    val worker = Worker.start(name = "DexcomG6")
    val future = worker.execute(TransferMode.SAFE, { block }) { it() }
    return DexcomG6JoinHandle { timeoutMs ->
        val deadline = Clock.System.now().toEpochMilliseconds() + timeoutMs
        while (future.state == FutureState.SCHEDULED) {
            if (Clock.System.now().toEpochMilliseconds() >= deadline) {
                worker.requestTermination(processScheduledJobs = false)
                return@DexcomG6JoinHandle false
            }
            usleep(20_000u)
        }
        runCatching { future.result }
        worker.requestTermination(processScheduledJobs = false)
        true
    }
}
