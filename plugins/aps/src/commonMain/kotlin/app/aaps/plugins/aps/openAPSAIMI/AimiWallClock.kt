package app.aaps.plugins.aps.openAPSAIMI

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Clock

/**
 * Wall clock for AIMI commonMain. Do not use java.lang.System here.
 *
 * Reads the system clock, unless [AimiClockSource] has a source set. No source is set in normal
 * use, so the only cost is one volatile read.
 */
fun aimiWallClockMs(): Long {
    val source = AimiClockSource.overrideSource ?: return systemNow()
    return source()
}

private fun systemNow(): Long = Clock.System.now().toEpochMilliseconds()

/**
 * The thread this code runs on, as an object that is equal (`==`) for the same thread and not equal
 * for two different threads.
 *
 * Always compare the result with `==`, never with `===`: on iOS every call gives a new Kotlin object
 * for the same thread, so `===` is never true there.
 */
internal expect fun aimiCurrentThread(): Any

/**
 * Where [aimiWallClockMs] takes its time from, so that one loop tick can be recorded and replayed.
 *
 * With nothing attached [overrideSource] is null and [aimiWallClockMs] reads the system clock, as it
 * always did.
 *
 * **Recording** ([beginRecording], [endRecording]) keeps every value the clock gave to the tick
 * thread, in order. The tick thread is the thread that called [beginRecording]. The tick also loads
 * history on IO threads and those loads read the clock too. They get a normal value, but it is not
 * recorded: their number and order change from run to run.
 *
 * **Replay** ([replayFrom], [stopReplay]) gives the recorded values back, in order, to the thread
 * that called [replayFrom]. Other threads keep reading the system clock, so a background job cannot
 * take a value that belongs to the tick.
 *
 * [untracked] takes the reads of one block out of both.
 *
 * Call the begin and the end function of a pair on the same thread, and do not run two ticks with a
 * recording or a replay at the same time: there is one clock source for the whole process.
 */
@OptIn(ExperimentalAtomicApi::class)
internal object AimiClockSource {

    /** The source [aimiWallClockMs] reads instead of the system clock. Null means the system clock. */
    @Volatile
    var overrideSource: (() -> Long)? = null

    @Volatile
    private var recording: Recording? = null

    @Volatile
    private var replay: Replay? = null

    /**
     * Number of reads the replay thread made after the replayed list ran out, for the replay started
     * by the last [replayFrom]. More than 0 means the replayed tick read the clock more often than the
     * recorded tick. Still readable after [stopReplay].
     */
    val extraReads: Int
        get() = replay?.extraReads ?: 0

    /**
     * Number of reads other threads made while the replay of the last [replayFrom] was on. These
     * reads got the system clock. Still readable after [stopReplay].
     */
    val otherThreadReads: Int
        get() = replay?.otherThreadReads?.load() ?: 0

    /**
     * Starts to record the values [aimiWallClockMs] gives to the calling thread.
     *
     * The values come from the source that was set before (a replay, a test clock) or from the system
     * clock when there was none. A recording that is still open is closed first and its values are
     * dropped.
     */
    fun beginRecording() {
        if (recording != null) endRecording()
        val started = Recording(thread = aimiCurrentThread(), previous = overrideSource)
        recording = started
        overrideSource = started::read
    }

    /**
     * Stops the recording and returns the recorded values in the order they were read. Puts back the
     * source that was set before [beginRecording]. Returns an empty list when nothing was recording.
     */
    fun endRecording(): List<Long> {
        val finished = recording ?: return emptyList()
        recording = null
        overrideSource = finished.previous
        return finished.values.toList()
    }

    /**
     * Makes [aimiWallClockMs] return [values] in order on the calling thread. When the list runs out
     * the last value is returned again and the read is counted in [extraReads]. With an empty list
     * every read is an extra read and returns the system clock.
     */
    fun replayFrom(values: List<Long>) {
        val started = Replay(thread = aimiCurrentThread(), values = values.toList())
        replay = started
        overrideSource = started::read
    }

    /**
     * Ends the replay: [aimiWallClockMs] reads the system clock again. A recording that was started
     * during the replay must be ended first, with [endRecording].
     */
    fun stopReplay() {
        overrideSource = null
    }

    /**
     * Runs [block] with the clock reads of the calling thread kept out of the recording and out of
     * the replay: such a read gets a normal value, is not recorded and takes no replayed value.
     *
     * For code that the tick calls but that a replay does not run again, like the loader side of
     * [DetermineBasalInvocationCaches]. The recorded tick and the replayed tick then make the same
     * number of tracked reads. Does nothing more than run [block] when no recording and no replay
     * belongs to the calling thread.
     */
    fun <T> untracked(block: () -> T): T {
        val here = aimiCurrentThread()
        val ownRecording = recording?.takeIf { it.thread == here }
        val ownReplay = replay?.takeIf { it.thread == here }
        if (ownRecording != null) ownRecording.paused += 1
        if (ownReplay != null) ownReplay.paused += 1
        try {
            return block()
        } finally {
            if (ownRecording != null) ownRecording.paused -= 1
            if (ownReplay != null) ownReplay.paused -= 1
        }
    }

    private class Recording(val thread: Any, val previous: (() -> Long)?) {

        /** Written by the recording thread only. */
        val values = mutableListOf<Long>()

        /** More than 0 inside [untracked]. Written and read by the recording thread only. */
        var paused = 0

        fun read(): Long {
            val now = previous?.invoke() ?: systemNow()
            if (aimiCurrentThread() == thread && paused == 0) values.add(now)
            return now
        }
    }

    private class Replay(val thread: Any, private val values: List<Long>) {

        /** Written by the replay thread only. */
        private var next = 0

        /** More than 0 inside [untracked]. Written and read by the replay thread only. */
        var paused = 0

        @Volatile
        var extraReads = 0
            private set

        val otherThreadReads = AtomicInt(0)

        fun read(): Long {
            if (aimiCurrentThread() != thread) {
                otherThreadReads.fetchAndAdd(1)
                return systemNow()
            }
            if (paused > 0) return systemNow()
            if (next < values.size) return values[next++]
            extraReads += 1
            return values.lastOrNull() ?: systemNow()
        }
    }
}
