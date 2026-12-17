package app.aaps.plugins.libre3

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import kotlin.time.Clock

/** The end of a file. [cut] means the first line may be only a fragment. */
internal class Libre3LogTail(val text: String, val cut: Boolean)

/** File bytes. [readTail] must not move the write handle [append] keeps open. */
internal interface Libre3LogFiles {

    fun size(name: String): Long
    fun exists(name: String): Boolean
    fun read(name: String): String
    fun readTail(name: String, maxBytes: Long): Libre3LogTail
    fun append(name: String, text: String)
    fun delete(name: String)
    fun move(from: String, to: String)
}

/** Drops a PIN, a key, a receiver id and a bare 12-hex address. A Libre 3 service UUID stays. */
internal object Libre3FileLogRedaction {

    private const val VALUE = """(?:\[[^\]]*\]|0x[0-9a-fA-F]+|[0-9a-fA-F]{8,}|-?\d+)"""

    private val LABELED = Regex(
        "(?i)\\b(ble[_\\s-]?pin|k[_\\s-]?enc|iv[_\\s-]?enc|phase5[_\\s-]?raw[_\\s-]?key|pin)\\b\\s*[=:]?\\s*$VALUE",
    )

    private val RECEIVER = Regex("(?i)\\breceiver[_\\s-]?id\\b\\s*[=:]?\\s*$VALUE")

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

/** Writes `libre3.log` and rotates it by size. [append] holds the lock. [recentLines] does not. */
internal class Libre3RotatingLog(
    private val files: Libre3LogFiles,
    private val maxBytes: Long = Libre3FileLog.MAX_BYTES,
    private val maxFiles: Int = Libre3FileLog.MAX_FILES,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val tailBytes: Long = Libre3FileLog.TAIL_BYTES,
) {

    private val lock = AapsLock()

    fun append(level: String, message: String): String {
        val safe = Libre3FileLogRedaction.redact(message)
        val line = libre3LogLine(nowMs(), level, safe) + "\n"
        lock.withLock {
            rotateIfNeeded()
            files.append(Libre3FileLog.FILE_NAME, line)
        }
        return safe
    }

    fun recentLines(maxLines: Int): List<String> {
        val tail = files.readTail(Libre3FileLog.FILE_NAME, tailBytes)
        val lines = nonBlank(tail.text).let { if (tail.cut) it.drop(1) else it }
        return if (lines.size <= maxLines) lines else lines.takeLast(maxLines)
    }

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
