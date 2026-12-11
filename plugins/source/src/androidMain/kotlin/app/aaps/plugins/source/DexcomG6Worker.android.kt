package app.aaps.plugins.source

import kotlin.concurrent.thread

actual fun startDexcomG6Worker(block: () -> Unit): DexcomG6JoinHandle {
    val worker = thread(start = true, isDaemon = true, name = "DexcomG6") { block() }
    return DexcomG6JoinHandle { timeoutMs ->
        worker.join(timeoutMs)
        !worker.isAlive
    }
}
