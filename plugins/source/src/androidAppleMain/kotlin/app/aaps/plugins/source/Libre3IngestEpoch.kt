package app.aaps.plugins.source

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.libre3.Libre3GlucoseSample

/**
 * Ties "this reading was accepted" to "this is still the sensor that feeds the loop".
 *
 * [Libre3Ingest] keeps one high-water mark for the whole process, and that mark is the sensor's
 * own minute counter. A new sensor starts the counter again at zero. A reading of the sensor that
 * was just replaced, arriving after the swap, would raise the mark and then every reading of the
 * new sensor would be refused for the rest of its life.
 *
 * The watcher object that received the reading is the token. It travels with the reading, including
 * a reading whose database insert was already queued. A number read at the start of the call would
 * not: the swap can happen after that read and before the accept.
 *
 * Same rule as `Libre3NativePlugin.newProductionEpoch`. This phone cannot use `synchronized`, so
 * the lock is [AapsLock].
 *
 * ⚠️ ASYNC IMPACT: [rotate], [decide] and [ifCurrent] share one lock. [rotate] also resets
 * [Libre3Ingest] and writes the disk mark before it returns.
 */
internal class Libre3IngestEpoch {

    /** What [decide] did with one reading. */
    enum class Decision {
        /** The reading belongs to the sensor in use and was new. */
        ACCEPTED,

        /** The reading belongs to a sensor that has already been replaced. */
        RETIRED,

        /** The reading belongs to the sensor in use, and it was already seen. */
        REPEATED,
    }

    private val lock = AapsLock()
    private var current: Any? = null

    /** The first watcher, before any sensor has been replaced. */
    fun adopt(owner: Any) = lock.withLock { current = owner }

    /**
     * From now on [next] is the sensor that feeds the loop.
     *
     * The repeat guard forgets the old minute counter, and [resetDisk] writes that same "nothing
     * accepted yet" onto the disk, under this lock. A mark of the retired sensor must not land in
     * the new sensor's file.
     *
     * @return the watcher that was just retired.
     */
    fun rotate(next: Any, resetDisk: () -> Unit): Any? = lock.withLock {
        val previous = current
        current = next
        Libre3Ingest.reset()
        resetDisk()
        previous
    }

    /**
     * Accept [sample] only when [owner] is still the sensor in use.
     *
     * The owner is checked before [Libre3Ingest.shouldAccept], so a retired reading cannot raise
     * the mark.
     */
    fun decide(owner: Any, sample: Libre3GlucoseSample): Decision = lock.withLock {
        if (owner !== current) return@withLock Decision.RETIRED
        if (!Libre3Ingest.shouldAccept(sample)) return@withLock Decision.REPEATED
        Decision.ACCEPTED
    }

    /** True when [owner] is still the sensor that feeds the loop. */
    fun stillCurrent(owner: Any): Boolean = lock.withLock { owner === current }

    /**
     * Runs [block] only when [owner] is still current, and holds the lock across it.
     *
     * Used for the disk write of the life counter, so a swap in between cannot store the retired
     * sensor's mark.
     */
    fun ifCurrent(owner: Any, block: () -> Unit) = lock.withLock {
        if (owner !== current) return@withLock
        block()
    }
}
