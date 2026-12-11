package app.aaps.plugins.dexcomg6

/**
 * A command the next connection will send, after the transmitter time.
 * A newer start, stop, calibration, or reset replaces the older one of the same kind.
 */
sealed class G6Command {

    data class StartSensor(
        val startDexSeconds: Long,
        val unixSeconds: Long,
        val sensorCode: G6SensorCode,
    ) : G6Command()

    data class StopSensor(val stopDexSeconds: Long) : G6Command()

    /**
     * [measuredAtMs] is the fingerstick time. A calibration older than five minutes is not sent.
     */
    data class Calibrate(val glucoseMgDl: Int, val atDexSeconds: Long, val measuredAtMs: Long) : G6Command()

    data object Reset : G6Command()

    fun sameKind(other: G6Command): Boolean = this::class == other::class
}

/** A calibration or a send that never reached the transmitter. */
class G6Dropped(val command: G6Command, val expired: Boolean)

/**
 * Commands waiting for the next connection.
 *
 * A calibration is dropped when more than five minutes have passed since the fingerstick,
 * or when that time is more than one minute in the future. The clock having gone backwards
 * is then treated as an old fingerstick.
 */
class G6CommandQueue {

    private val entries = ArrayList<Entry>()

    fun enqueue(command: G6Command, queuedAtMs: Long, notifyIfUndelivered: Boolean = false) {
        entries.removeAll { it.command.sameKind(command) }
        entries.add(Entry(command, queuedAtMs, notifyIfUndelivered))
    }

    /** The next command, and the calibrations that were dropped before it. */
    fun dequeue(nowMs: Long): Pair<G6Command?, List<G6Dropped>> {
        val dropped = removeStale(nowMs)
        val next = if (entries.isEmpty()) null else entries.removeAt(0).command
        return next to dropped
    }

    /**
     * A start, stop, or reset that is still queued and has waited through three missed cycles.
     * It is still sent. The line exists so the person can see that it has not gone out.
     */
    fun delayed(nowMs: Long): List<G6Command> = entries
        .filter { it.notifyIfUndelivered && waited(it.queuedAtMs, DELAYED_MS, nowMs) }
        .map { it.command }

    fun removeAll() {
        entries.clear()
    }

    private fun removeStale(nowMs: Long): List<G6Dropped> {
        val dropped = ArrayList<G6Dropped>()
        entries.removeAll { entry ->
            val calibrate = entry.command
            val stale = calibrate is G6Command.Calibrate &&
                waited(calibrate.measuredAtMs, STALE_CALIBRATION_MS, nowMs)
            if (stale) dropped.add(G6Dropped(entry.command, expired = true))
            stale
        }
        return dropped
    }

    private fun waited(sinceMs: Long, longerThanMs: Long, nowMs: Long): Boolean {
        val elapsed = nowMs - sinceMs
        return elapsed > longerThanMs || elapsed < -CLOCK_SET_BACK_MS
    }

    private class Entry(val command: G6Command, val queuedAtMs: Long, val notifyIfUndelivered: Boolean)

    companion object {
        const val STALE_CALIBRATION_MS: Long = 5L * 60L * 1000L
        const val DELAYED_MS: Long = 15L * 60L * 1000L
        const val CLOCK_SET_BACK_MS: Long = 60L * 1000L
    }
}
