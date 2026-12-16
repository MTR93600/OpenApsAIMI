package app.aaps.plugins.source

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.libre3.Libre3GlucoseSample

/**
 * The watcher that received the reading is the token, and it stays with a queued insert.
 * A generation read at the start of the call can change before the accept.
 * [AapsLock] because this phone has no `synchronized`.
 *
 * ⚠️ ASYNC IMPACT: [rotate], [decide] and [ifCurrent] share one lock. [rotate] resets
 * [Libre3Ingest] and writes the disk mark before it returns.
 */
internal class Libre3IngestEpoch {

    enum class Decision { ACCEPTED, RETIRED, REPEATED }

    private val lock = AapsLock()
    private var current: Any? = null

    fun adopt(owner: Any) = lock.withLock { current = owner }

    /** @return the watcher that was just retired. */
    fun rotate(next: Any, resetDisk: () -> Unit): Any? = lock.withLock {
        val previous = current
        current = next
        Libre3Ingest.reset()
        resetDisk()
        previous
    }

    /** The owner is checked first, so a retired reading cannot raise the mark. */
    fun decide(owner: Any, sample: Libre3GlucoseSample): Decision = lock.withLock {
        if (owner !== current) return@withLock Decision.RETIRED
        if (!Libre3Ingest.shouldAccept(sample)) return@withLock Decision.REPEATED
        Decision.ACCEPTED
    }

    fun stillCurrent(owner: Any): Boolean = lock.withLock { owner === current }

    /** The lock is held across [block], so a swap cannot store the retired sensor's mark. */
    fun ifCurrent(owner: Any, block: () -> Unit) = lock.withLock {
        if (owner !== current) return@withLock
        block()
    }
}
