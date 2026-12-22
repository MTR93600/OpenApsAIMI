package app.aaps.plugins.source

import app.aaps.plugins.dexcomg6.G6CgmDriver
import app.aaps.plugins.dexcomg6.G6Command
import app.aaps.plugins.dexcomg6.G6CommandOutcome
import app.aaps.plugins.dexcomg6.G6ReadingListener
import kotlin.concurrent.Volatile

/**
 * Runs [G6CgmDriver.run] on a worker thread and joins that thread on stop.
 *
 * ⚠️ ASYNC IMPACT: [start] returns as soon as the worker is going. [G6CgmDriver.run] blocks
 * until [stop]. [stop] is safe from another thread. It asks the driver to stop, then waits.
 *
 * [openDriver] is not called from the constructor. The first [start] is what opens Bluetooth.
 */
class DexcomG6Session(
    private val openDriver: () -> G6CgmDriver,
    private val startWorker: (block: () -> Unit) -> DexcomG6JoinHandle = ::startDexcomG6Worker,
    private val onCrashed: (Throwable) -> Unit = {},
) {
    @Volatile
    private var runningFlag = false

    private var driver: G6CgmDriver? = null
    private var joinHandle: DexcomG6JoinHandle? = null

    @Volatile
    var opened: Boolean = false
        private set

    fun isRunning(): Boolean = runningFlag

    /**
     * Starts the driver. Returns true when this call started the worker.
     * A running worker is left alone: changing the transmitter id has to [stop] first,
     * so the old cycle cannot write its clock back after the id has changed.
     */
    fun start(listener: G6ReadingListener, transmitterId: String): Boolean {
        if (runningFlag) return false
        val next = driver ?: openDriver().also {
            driver = it
            opened = true
        }
        next.setTransmitterId(transmitterId)
        // Before the worker exists. A stop() that lands after this and before run() stays set,
        // because run() does not clear it.
        next.rearm()
        runningFlag = true
        joinHandle = startWorker {
            try {
                next.run(listener)
            } catch (t: Throwable) {
                onCrashed(t)
            } finally {
                runningFlag = false
            }
        }
        return true
    }

    /**
     * Puts [command] in the driver's queue. False when there is no driver yet.
     *
     * It NEVER opens the driver. On an iPhone `openDriver` is what creates `G6IosPlatform`, and
     * that is what creates `CBCentralManager`: a button must not switch Bluetooth on as a side
     * effect of being pressed. With no driver the caller gets false and says so.
     *
     * `driver` stays private on purpose. This opens the queue, not `connect`, `stop` or
     * `setTransmitterId` - the screen has no business with those.
     */
    fun enqueue(command: G6Command, notifyIfUndelivered: Boolean = true): Boolean {
        val open = driver ?: return false
        open.enqueue(command, notifyIfUndelivered)
        return true
    }

    /** What the driver can honestly say about the last command. [G6CommandOutcome.None] with no driver. */
    fun commandOutcome(): G6CommandOutcome = driver?.outcome ?: G6CommandOutcome.None

    /** The commands still waiting in the store. Empty with no driver. */
    fun pendingCommands(): List<G6Command> = driver?.pendingCommands().orEmpty()

    /** Asks the driver to stop and waits up to [joinMs]. True when the worker has finished. */
    fun stop(joinMs: Long = JOIN_MS): Boolean {
        driver?.stop()
        val done = joinHandle?.join(joinMs) ?: true
        if (done) runningFlag = false
        return done
    }

    companion object {
        const val JOIN_MS: Long = 5_000L
    }
}
