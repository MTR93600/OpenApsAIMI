package app.aaps.plugins.libre3

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import kotlin.time.Clock

/** One read of the end of a file. [cut] is true when the start of the text is mid-line. */
internal class Libre3LogTail(val text: String, val cut: Boolean)

/**
 * Bytes of one log file. The rotator does not know if they live on disk or in a test.
 * [append] runs under the rotator lock. [readTail] must not use that same handle.
 */
internal interface Libre3LogFiles {

    /** Byte length of [name], or 0 when the file is not there. */
    fun size(name: String): Long

    fun exists(name: String): Boolean

    /** The file text, or empty when it is not there. */
    fun read(name: String): String

    /** The last [maxBytes] of [name]. Does not move the write handle. */
    fun readTail(name: String, maxBytes: Long): Libre3LogTail

    /** Adds [text] at the end. Creates the file when it is missing. */
    fun append(name: String, text: String)

    fun delete(name: String)

    /** Moves [from] onto [to]. [from] missing is a no-op. A file already at [to] is replaced. */
    fun move(from: String, to: String)
}

/**
 * Hides values that must not leave the phone in a log a person can share.
 *
 * [Libre3CommLog.scrub] already cuts a Bluetooth address, a peripheral id and a hex dump. This
 * adds the PIN, the session keys and the receiver id. A line Android already writes without those
 * values is left as it is, including the short address tail [Libre3LogMask] keeps.
 */
internal object Libre3FileLogRedaction {

    private val RECEIVER = Regex("(?i)\\breceiver[_\\s-]?id\\b\\s*[=:]?\\s*-?\\d+")

    /**
     * A labelled secret. The label stays, so a reader can see that a PIN was involved. The value
     * goes. Longer labels are listed before `pin`, so `ble_pin` is not cut down to `pin`.
     */
    private val LABELED = Regex(
        "(?i)\\b(ble[_\\s-]?pin|k[_\\s-]?enc|iv[_\\s-]?enc|phase5[_\\s-]?raw[_\\s-]?key|pin)\\b\\s*[=:]\\s*\\S+",
    )

    fun redact(text: String): String {
        val scrubbed = Libre3CommLog.scrub(text)
        val withoutReceiver = RECEIVER.replace(scrubbed, "receiver id not shown")
        return LABELED.replace(withoutReceiver) { match -> "${match.groupValues[1]} not shown" }
    }
}

/**
 * Appends driver lines to [Libre3FileLog.FILE_NAME] and rotates by size.
 *
 * When the live file reaches [maxBytes], it becomes `.1`, `.1` becomes `.2`, and so on. The
 * oldest file is deleted. At most [maxFiles] files exist, the live one included. A higher number
 * is an older file, the same rule as `aaps.log` on this phone.
 *
 * The lock is blocking. The driver calls [append] from the radio thread, and the screen calls
 * [recentLines] from the UI thread. One line is short, so the wait is one write.
 */
internal class Libre3RotatingLog(
    private val files: Libre3LogFiles,
    private val maxBytes: Long = Libre3FileLog.MAX_BYTES,
    private val maxFiles: Int = Libre3FileLog.MAX_FILES,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {

    private val lock = AapsLock()

    /** Scrubs [message], then writes one line. A failure here must not escape. */
    fun append(level: String, message: String) {
        val safe = Libre3FileLogRedaction.redact(message)
        val line = libre3LogLine(nowMs(), level, safe) + "\n"
        lock.withLock {
            rotateIfNeeded()
            files.append(Libre3FileLog.FILE_NAME, line)
        }
    }

    /** Up to [maxLines] lines, oldest first. Older files are skipped once that many are in hand. */
    fun recentLines(maxLines: Int): List<String> = lock.withLock { recentUnlocked(maxLines) }

    /** Every kept line, oldest first, cut to the last [maxCharacters]. */
    fun exportText(maxCharacters: Int): String {
        val all = lock.withLock { readAllUnlocked() }.joinToString("\n")
        return if (all.length <= maxCharacters) all else all.takeLast(maxCharacters)
    }

    private fun rotateIfNeeded() {
        if (files.size(Libre3FileLog.FILE_NAME) < maxBytes) return
        val oldest = maxFiles - 1
        if (oldest < 1) {
            files.delete(Libre3FileLog.FILE_NAME)
            return
        }
        files.delete(rotated(oldest))
        for (index in oldest - 1 downTo 1) {
            val from = rotated(index)
            if (files.exists(from)) files.move(from, rotated(index + 1))
        }
        if (files.exists(Libre3FileLog.FILE_NAME)) files.move(Libre3FileLog.FILE_NAME, rotated(1))
    }

    private fun recentUnlocked(maxLines: Int): List<String> {
        val parts = ArrayDeque<List<String>>()
        var count = 0
        for (name in namesNewestFirst()) {
            if (!files.exists(name)) continue
            val chunk = nonBlank(files.read(name))
            parts.addFirst(chunk)
            count += chunk.size
            if (count >= maxLines) break
        }
        val all = parts.flatten()
        return if (all.size <= maxLines) all else all.takeLast(maxLines)
    }

    private fun readAllUnlocked(): List<String> =
        namesOldestFirst().flatMap { name ->
            if (files.exists(name)) nonBlank(files.read(name)) else emptyList()
        }

    private fun namesNewestFirst(): List<String> =
        listOf(Libre3FileLog.FILE_NAME) + (1 until maxFiles).map { rotated(it) }

    private fun namesOldestFirst(): List<String> =
        (maxFiles - 1 downTo 1).map { rotated(it) } + Libre3FileLog.FILE_NAME

    private fun rotated(index: Int): String = "${Libre3FileLog.FILE_NAME}.$index"

    private fun nonBlank(text: String): List<String> =
        text.split('\n').filter { it.isNotEmpty() }
}
