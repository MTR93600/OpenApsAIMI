package app.aaps.plugins.libre3

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import kotlin.concurrent.Volatile

/** iPhone Libre 3 log: 3 files of 1 MB in the folder Send logs already zips. Android does not use it. */
object Libre3FileLog {

    const val FILE_NAME: String = "libre3.log"
    const val MAX_BYTES: Long = 1024L * 1024L
    const val MAX_FILES: Int = 3
    const val TAIL_BYTES: Long = 512L * 1024L
    const val SCREEN_LINES: Int = 1000
    const val MAX_SHARED_CHARACTERS: Int = 200_000

    private val installLock = AapsLock()

    @Volatile
    private var delegate: Libre3RotatingLog? = null

    internal fun install(
        files: Libre3LogFiles,
        maxBytes: Long = MAX_BYTES,
        maxFiles: Int = MAX_FILES,
    ) {
        installLock.withLock {
            if (delegate != null) return
            delegate = Libre3RotatingLog(files, maxBytes = maxBytes, maxFiles = maxFiles)
        }
    }

    internal fun isInstalled(): Boolean = delegate != null

    internal fun append(level: String, message: String): String = try {
        current()?.append(level, message) ?: Libre3FileLogRedaction.redact(message)
    } catch (_: Throwable) {
        Libre3FileLogRedaction.redact(message)
    }

    fun lines(): List<String> = try {
        current()?.recentLines(SCREEN_LINES).orEmpty()
    } catch (_: Throwable) {
        emptyList()
    }

    fun exportText(maxCharacters: Int = MAX_SHARED_CHARACTERS): String = try {
        current()?.exportText(maxCharacters).orEmpty()
    } catch (_: Throwable) {
        ""
    }

    private fun current(): Libre3RotatingLog? {
        delegate?.let { return it }
        libre3EnsureFileLog()
        return delegate
    }
}

internal expect fun libre3EnsureFileLog()

internal expect fun libre3LogStamp(nowMs: Long): String

/** `HH:mm:ss.SSS LEVEL text`, shared by the file and the memory fallback. */
fun libre3LogLine(atMs: Long, level: String, text: String): String =
    "${libre3LogStamp(atMs)} $level $text"
