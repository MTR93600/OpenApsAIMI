package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.model.TE
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.interfaces.db.PersistenceLayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * One therapy event as the AIMI tick reads it: only the fields the note logic uses.
 *
 * @property timestamp when the event starts, in milliseconds.
 * @property duration how long the event lasts, in milliseconds. 0 for an event with no duration.
 * @property type the kind of event. The note logic reads notes and finger stick values.
 * @property note the text of the event, or null. The mode key words are looked for in it.
 */
data class AimiTherapyNote(
    val timestamp: Long,
    val duration: Long,
    val type: TE.Type,
    val note: String?,
)

/**
 * The therapy events of the last day, read by the shell before the tick. This is an input of
 * `DetermineBasalaimiSMB2.determine_basal`: the tick does not read the events itself.
 *
 * [Therapy] turns this value and the time of the tick into the modes (meal, sport, sleep, stop
 * and the others) and their run times.
 *
 * @property events the events from [readAtMs] minus [WINDOW_MS] on, oldest first, without the
 * AIMI context notes (see `TE.isAimiContextNote`).
 * @property readAtMs the time the read was made for, in milliseconds. After a failed read with an
 * older value at hand it is the time of that older read.
 * @property readFailed true when the read failed. [events] are then the events of the last good
 * read of the same reader, or empty when there was none. With an empty list every mode is off.
 */
data class AimiTherapyNotes(
    val events: List<AimiTherapyNote>,
    val readAtMs: Long,
    val readFailed: Boolean,
) {

    companion object {

        /** How far back the events are read: one day. */
        val WINDOW_MS: Long = T.days(1).msecs()

        /** The value of a good read that returned [events]. AIMI context notes are left out. */
        fun of(events: List<TE>, readAtMs: Long): AimiTherapyNotes = AimiTherapyNotes(
            events = events.filterNot { it.isAimiContextNote() }
                .map { AimiTherapyNote(timestamp = it.timestamp, duration = it.duration, type = it.type, note = it.note) },
            readAtMs = readAtMs,
            readFailed = false,
        )

        /** The value of a failed read with no older value at hand: no events, so every mode is off. */
        fun failed(readAtMs: Long): AimiTherapyNotes = AimiTherapyNotes(events = emptyList(), readAtMs = readAtMs, readFailed = true)

        /**
         * A good read that found no events. Only for a caller that has no therapy events by
         * design, like a simulation over old data. A loop must read the real events.
         */
        fun none(readAtMs: Long): AimiTherapyNotes = AimiTherapyNotes(events = emptyList(), readAtMs = readAtMs, readFailed = false)
    }
}

/**
 * Reads [AimiTherapyNotes] from the database for the shell of the AIMI tick. The tick itself never
 * uses this class.
 *
 * It keeps the last good read. That value is what a failed read gives back, and what [latest]
 * gives to code that must not wait for the database. The value belongs to this reader, so two
 * readers do not share it.
 *
 * @param database gives the database at the time of a read.
 */
class AimiTherapyNotesReader(private val database: () -> PersistenceLayer) {

    private val lock = AapsLock()
    private var lastGood: AimiTherapyNotes? = null
    private var refreshInFlight = false
    private val ioScope = CoroutineScope(SupervisorJob() + aapsIoDispatcher)

    /**
     * Reads the events from [nowMs] minus [AimiTherapyNotes.WINDOW_MS] on, oldest first.
     *
     * When the read fails this gives the last good read marked as failed, or
     * [AimiTherapyNotes.failed] when there is none. It only throws when the coroutine is cancelled.
     */
    suspend fun read(nowMs: Long): AimiTherapyNotes =
        try {
            val notes = withContext(aapsIoDispatcher) {
                AimiTherapyNotes.of(database().getTherapyEventDataFromTime(nowMs - AimiTherapyNotes.WINDOW_MS, ascending = true), nowMs)
            }
            lock.withLock { lastGood = notes }
            notes
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            lock.withLock { lastGood }?.copy(readFailed = true) ?: AimiTherapyNotes.failed(nowMs)
        }

    /**
     * The last good read, or null when there was none yet. Does not wait for the database: when
     * the value is older than [MAX_AGE_MS] at [nowMs], or missing, a new read starts in the
     * background and a later call gets its result.
     */
    fun latest(nowMs: Long): AimiTherapyNotes? {
        var startRefresh = false
        val current = lock.withLock {
            val current = lastGood
            if ((current == null || nowMs - current.readAtMs >= MAX_AGE_MS) && !refreshInFlight) {
                refreshInFlight = true
                startRefresh = true
            }
            current
        }
        if (startRefresh) {
            ioScope.launch {
                try {
                    read(aimiWallClockMs())
                } finally {
                    lock.withLock { refreshInFlight = false }
                }
            }
        }
        return current
    }

    private companion object {

        const val MAX_AGE_MS = 30_000L
    }
}
