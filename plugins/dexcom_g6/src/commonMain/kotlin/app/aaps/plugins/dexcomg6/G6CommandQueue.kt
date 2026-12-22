package app.aaps.plugins.dexcomg6

/**
 * A command the next connection will send, after the transmitter time.
 * A newer start, stop, calibration, or reset replaces the older one of the same kind.
 */
sealed class G6Command {

    /**
     * @param startDexSeconds the transmitter clock to stamp the start with, or [AT_SEND_TIME] to
     *   let the cycle that sends it use the clock it just read. A caller outside the driver has no
     *   fresh transmitter clock of its own, so it passes [AT_SEND_TIME].
     */
    data class StartSensor(
        val startDexSeconds: Long,
        val unixSeconds: Long,
        val sensorCode: G6SensorCode,
    ) : G6Command()

    /** @param stopDexSeconds as [StartSensor.startDexSeconds], including [AT_SEND_TIME]. */
    data class StopSensor(val stopDexSeconds: Long) : G6Command()

    /**
     * [measuredAtMs] is the fingerstick time. A calibration older than five minutes is not sent.
     *
     * @param atDexSeconds as [StartSensor.startDexSeconds], including [AT_SEND_TIME].
     */
    data class Calibrate(val glucoseMgDl: Int, val atDexSeconds: Long, val measuredAtMs: Long) : G6Command()

    data object Reset : G6Command()

    /**
     * Whether a newer [other] replaces this one in the queue.
     *
     * It compares the CLASSES, so a stop does not replace a start: both stay queued and go out in
     * the order they were added. Anyone adding a command has to think about that - two commands of
     * different kinds in one connection is a real case, not an accident.
     */
    fun sameKind(other: G6Command): Boolean = this::class == other::class

    /** What this command is, for a caller that must not match on the class. */
    fun kind(): G6CommandKind = when (this) {
        is StartSensor -> G6CommandKind.START
        is StopSensor  -> G6CommandKind.STOP
        is Calibrate   -> G6CommandKind.CALIBRATE
        Reset          -> G6CommandKind.RESET
    }

    companion object {

        /**
         * Stamp this command with the transmitter clock of the cycle that sends it.
         *
         * The transmitter runs its own clock and a start, a stop and a calibration all carry a time
         * on that clock. Only the cycle knows it: `sendTime()` reads it a moment before
         * `sendCommand()`. A caller that passes a number of its own would be guessing, and a guess
         * of 0 is worse than a refusal - the transmitter answers `STALE_START` to it, which nobody
         * reads. When the cycle has no clock either, the command is kept in the queue and not sent.
         */
        const val AT_SEND_TIME: Long = -1L
    }
}

/** The kinds of command, for a caller that must not match on a sealed class of the driver. */
enum class G6CommandKind { START, STOP, CALIBRATE, RESET }

/** A calibration that was too old to send. */
class G6Dropped(val command: G6Command)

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

    private fun removeStale(nowMs: Long): List<G6Dropped> {
        val dropped = ArrayList<G6Dropped>()
        entries.removeAll { entry ->
            val calibrate = entry.command
            val stale = calibrate is G6Command.Calibrate &&
                waited(calibrate.measuredAtMs, STALE_CALIBRATION_MS, nowMs)
            if (stale) dropped.add(G6Dropped(entry.command))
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
