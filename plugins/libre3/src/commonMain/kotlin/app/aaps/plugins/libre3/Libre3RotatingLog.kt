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
 * [Libre3CommLog.scrub] cuts a colon address, a peripheral id and a hex dump. This also drops a
 * PIN, a key and a receiver id written with or without `=`, and a 12-hex address with no colons.
 * A Libre 3 service UUID is left whole.
 */
internal object Libre3FileLogRedaction {

    /**
     * A bracket list (`[1, 2, 3]`), a `0x` hex value, a long hex run, or a decimal.
     * A hex run shorter than 8 must contain a digit, so the word `created` is not a secret.
     */
    private const val VALUE = """(?:\[[^\]]*\]|0x[0-9a-fA-F]+|[0-9a-fA-F]{8,}|-?\d+)"""

    private val LABELED = Regex(
        "(?i)\\b(ble[_\\s-]?pin|k[_\\s-]?enc|iv[_\\s-]?enc|phase5[_\\s-]?raw[_\\s-]?key|pin)\\b\\s*[=:]?\\s*$VALUE",
    )

    private val RECEIVER = Regex("(?i)\\breceiver[_\\s-]?id\\b\\s*[=:]?\\s*$VALUE")

    /** 12 hex chars that are not inside a UUID. A UUID group is preceded by `-`. */
    private val BARE_MAC = Regex("(?:^|[^0-9A-Fa-f-])([0-9A-Fa-f]{12})(?![0-9A-Fa-f-])")

    fun redact(text: String): String {
        val scrubbed = Libre3CommLog.scrub(text)
        val withoutLabeled = LABELED.replace(scrubbed) { match -> "${match.groupValues[1]} not shown" }
        val withoutReceiver = RECEIVER.replace(withoutLabeled, "receiver id not shown")
        return BARE_MAC.replace(withoutReceiver) { match ->
            match.value.dropLast(12) + Libre3LogMask.mac(match.groupValues[1])
        }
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
    private val tailBytes: Long = Libre3FileLog.TAIL_BYTES,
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

    /**
     * Up to [maxLines] lines from the end of the live file. Not taken under the write lock:
     * the read uses its own handle, so a line on the Bluetooth queue is not stuck behind it.
     */
    fun recentLines(maxLines: Int): List<String> {
        val tail = files.readTail(Libre3FileLog.FILE_NAME, tailBytes)
        val lines = nonBlank(tail.text).let { if (tail.cut) it.drop(1) else it }
        return if (lines.size <= maxLines) lines else lines.takeLast(maxLines)
    }

    /** The lines [recentLines] would show, cut to the last [maxCharacters]. */
    fun exportText(maxCharacters: Int): String {
        val all = recentLines(Int.MAX_VALUE).joinToString("\n")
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

    private fun rotated(index: Int): String = "${Libre3FileLog.FILE_NAME}.$index"

    private fun nonBlank(text: String): List<String> =
        text.split('\n').filter { it.isNotEmpty() }
}
