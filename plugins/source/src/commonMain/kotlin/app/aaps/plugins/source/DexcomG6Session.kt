package app.aaps.plugins.source

import app.aaps.plugins.dexcomg6.G6CgmDriver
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
     * Starts the driver, or updates the transmitter id when it is already running.
     * Returns true when this call started the worker.
     */
    fun start(listener: G6ReadingListener, transmitterId: String): Boolean {
        if (runningFlag) {
            driver?.setTransmitterId(transmitterId)
            return false
        }
        val next = driver ?: openDriver().also {
            driver = it
            opened = true
        }
        next.setTransmitterId(transmitterId)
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

    fun applyTransmitterId(id: String) {
        driver?.setTransmitterId(id)
    }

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
