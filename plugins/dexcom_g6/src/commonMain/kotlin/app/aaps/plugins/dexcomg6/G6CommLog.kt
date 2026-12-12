package app.aaps.plugins.dexcomg6

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock

/**
 * Log tag of this driver, the same shape as the ONE+ markers.
 * Lot 3 filters the shared log screen with [TAG], the way that screen filters DEXCOM_ONEPLUS.
 */
object G6LogMarkers {
    const val TAG: String = "DEXCOM_G6"

    const val SESSION: String = "DEXCOM_G6_SESSION"
    const val WARMUP: String = "DEXCOM_G6_WARMUP"
    const val BG: String = "DEXCOM_G6_BG"
    const val ERROR: String = "DEXCOM_G6_ERROR"

    /** Scan lines. The session machine does not write these. The driver does. */
    const val SCAN: String = "DEXCOM_G6_SCAN"

    /** Reconnect lines. The session machine does not write these. The driver does. */
    const val RECONNECT: String = "DEXCOM_G6_RECONNECT"
}

/** What a protocol step did. The log line says this, so a log screen can see a failure. */
enum class G6DialogueOutcome { OK, FAIL }

/**
 * One step of the protocol dialogue.
 *
 * [text] is the line the log screen shows. It starts with a marker, then OK or FAIL.
 * Lot 3 can list [text] the same way the ONE+ log lists driver lines.
 */
data class G6ProtocolEvent(
    val marker: String,
    val level: String,
    val outcome: G6DialogueOutcome,
    val text: String,
)

/**
 * The newest driver lines, kept in memory, in the same shape as OnePlusCommLog.
 *
 * G6 and ONE+ share that log screen in Lot 3. A line here is at a time, a level, and a text.
 * Nothing in the protocol reads this buffer.
 */
class G6CommLog(
    private val maxLines: Int = MAX_LINES,
    private val maxAgeMs: Long = MAX_AGE_MS,
) {

    data class Line(val atMs: Long, val level: String, val text: String)

    private val lock = AapsLock()
    private val lines = ArrayDeque<Line>()

    fun add(atMs: Long, level: String, text: String) {
        lock.withLock {
            lines.addLast(Line(atMs, level, text))
            prune(atMs)
        }
    }

    fun lines(nowMs: Long): List<Line> = lock.withLock {
        prune(nowMs)
        lines.toList()
    }

    fun clear() {
        lock.withLock { lines.clear() }
    }

    private fun prune(nowMs: Long) {
        while (lines.size > maxLines) lines.removeFirst()
        while (lines.isNotEmpty() && nowMs - lines.first().atMs > maxAgeMs) lines.removeFirst()
    }

    companion object {
        const val MAX_AGE_MS: Long = 24L * 60L * 60L * 1000L
        const val MAX_LINES: Int = 3000

        /** The one buffer a platform log sink can write to, the same idea as OnePlusCommLog.shared. */
        val shared: G6CommLog = G6CommLog()
    }
}
