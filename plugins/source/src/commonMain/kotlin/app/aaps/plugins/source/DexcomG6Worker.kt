package app.aaps.plugins.source

/**
 * A join handle for the thread that runs [app.aaps.plugins.dexcomg6.G6CgmDriver.run].
 *
 * [join] returns true when that thread has finished.
 */
fun interface DexcomG6JoinHandle {
    fun join(timeoutMs: Long): Boolean
}

/**
 * Starts [block] off the caller thread.
 * The driver blocks inside `run`, so this must not be the main thread.
 */
expect fun startDexcomG6Worker(block: () -> Unit): DexcomG6JoinHandle
