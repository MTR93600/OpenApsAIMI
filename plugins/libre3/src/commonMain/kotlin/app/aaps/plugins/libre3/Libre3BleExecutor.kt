package app.aaps.plugins.libre3

/**
 * The one worker the driver runs its blocking work on.
 *
 * A session is written as a blocking cycle - connect, pair, read a value, wait, go again - so it
 * needs a worker it can hold for minutes. It has to be exactly one worker: two cycles at once on
 * the same sensor would run two handshakes over the same link, which kills both.
 *
 * This is the slice of `Executors.newSingleThreadExecutor` the driver uses and nothing more,
 * because Apple has no such class.
 */
internal interface Libre3BleExecutor {

    /**
     * Queues [block] on this executor's worker, behind everything queued before it.
     *
     * Throws when the executor has already been stopped by [shutdownNow]. On Android that throw is
     * `RejectedExecutionException`, which is what the old executor did. On iOS it is
     * `IllegalStateException`, because Apple has no rejected-execution type.
     */
    fun execute(block: () -> Unit)

    /**
     * Stops the executor for good. Nothing queued runs after this and nothing new is accepted.
     *
     * ⚠️ This is **not** how a running session is stopped, on either platform. The driver stops the
     * session itself first, and that is the signal the cycle reads. Android additionally interrupts
     * the thread, which cuts a wait short; iOS cannot interrupt a thread at all, so there a cycle
     * already running finishes its current wait before it sees that the session is over. Nothing
     * may be built on the interrupt.
     *
     * A stopped executor is never reused: the registry drops the driver and builds a fresh one.
     */
    fun shutdownNow()

    /**
     * True after [shutdownNow].
     *
     * This is `ExecutorService.isShutdown`: new work is refused. A cycle that already started may
     * still be running. The registry uses it to drop a dead driver and build another one.
     */
    val isShutdown: Boolean
}

/**
 * A new executor, stopped only by [Libre3BleExecutor.shutdownNow].
 *
 * [threadName] is the Android thread name (`libre3-ble-prod` or `libre3-ble-presoak`). A bug
 * report uses that name, and a promoted instance keeps the name it was started with. On iOS the
 * same text is the queue label, because there is no thread to name.
 */
internal expect fun libre3BleExecutor(threadName: String): Libre3BleExecutor
