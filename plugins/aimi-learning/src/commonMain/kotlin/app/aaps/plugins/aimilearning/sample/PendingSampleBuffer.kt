// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.sample

import kotlin.math.abs

/**
 * Holds the ticks of one host until their outcome is known, then hands them out to be written.
 * Same rules as `SmbTrainingRowBuffer` (spec 1 section 3.8, spec 5 section 1.1):
 *
 * - The outcome is the BG reading closest to tick + 30 min, accepted only between +20 and +45 min.
 *   On a tie, the earlier reading wins. A missing outcome stays null: a reading outside the
 *   window is never used as if it were the outcome.
 * - A tick is handed out once its window is closed (older than 45 min), with or without outcome.
 * - At most [capacity] ticks wait; when full, the oldest is dropped and counted.
 *
 * Ticks must be added in time order. Pure and not thread safe: the caller runs every call on one
 * thread or under one lock.
 * Nothing here does I/O, so the caller can use it from the loop tick.
 */
class PendingSampleBuffer<T>(private val capacity: Int = DEFAULT_CAPACITY) {

    /** One waiting tick. [payload] is everything the caller needs to build the stored sample. */
    data class Resolved<T>(
        val timestamp: Long,
        val payload: T,
        val finalSmbU: Double?,
        val outcomeBgMgdl: Double?,
        val outcomeTimestampMs: Long?,
    )

    private class Pending<T>(val timestamp: Long, val payload: T) {
        var finalSmbU: Double? = null
        var outcomeBgMgdl: Double? = null
        var outcomeTimestampMs: Long? = null
    }

    private val pending = ArrayDeque<Pending<T>>()

    /** Ticks dropped because the buffer was full. */
    var droppedCount: Long = 0
        private set

    val size: Int get() = pending.size

    /** The time of the oldest tick still waiting, or null when none waits. */
    val oldestTimestamp: Long? get() = pending.minOfOrNull { it.timestamp }

    /** The payloads of the waiting ticks, oldest first. */
    fun payloads(): List<T> = pending.map { it.payload }

    /** Adds the tick. A second tick with the same timestamp replaces nothing and is ignored. */
    fun add(timestamp: Long, payload: T) {
        if (pending.any { it.timestamp == timestamp }) return
        if (pending.size >= capacity) {
            pending.removeFirst()
            droppedCount++
        }
        pending.addLast(Pending(timestamp, payload))
    }

    /** Links the final SMB of the host (after its caps) to the tick. Unknown tick: nothing happens. */
    fun setFinalSmb(timestamp: Long, finalSmbU: Double?) {
        pending.firstOrNull { it.timestamp == timestamp }?.finalSmbU = finalSmbU
    }

    /** Offers a BG reading to every waiting tick whose outcome window contains it. */
    fun offerReading(readingTimestamp: Long, bgMgdl: Double) {
        if (!bgMgdl.isFinite() || bgMgdl <= 0.0) return
        for (tick in pending) {
            val age = readingTimestamp - tick.timestamp
            if (age < OUTCOME_MIN_MS || age > OUTCOME_MAX_MS) continue
            val current = tick.outcomeTimestampMs
            val isCloser = current == null ||
                abs(age - OUTCOME_TARGET_MS) < abs(current - tick.timestamp - OUTCOME_TARGET_MS)
            if (isCloser) {
                tick.outcomeBgMgdl = bgMgdl
                tick.outcomeTimestampMs = readingTimestamp
            }
        }
    }

    /** Removes and returns, oldest first, every tick whose outcome window is closed at [nowMs]. */
    fun drainResolved(nowMs: Long): List<Resolved<T>> {
        val out = mutableListOf<Resolved<T>>()
        while (pending.isNotEmpty() && nowMs - pending.first().timestamp > OUTCOME_MAX_MS) {
            val tick = pending.removeFirst()
            out += Resolved(tick.timestamp, tick.payload, tick.finalSmbU, tick.outcomeBgMgdl, tick.outcomeTimestampMs)
        }
        return out
    }

    companion object {

        const val DEFAULT_CAPACITY = 64
        const val OUTCOME_MIN_MS = 20 * 60_000L
        const val OUTCOME_TARGET_MS = 30 * 60_000L
        const val OUTCOME_MAX_MS = 45 * 60_000L
    }
}
