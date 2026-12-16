package app.aaps.plugins.libre3

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import kotlin.concurrent.Volatile

/**
 * The Libre 3 driver log on disk.
 *
 * Android does not use this. There the driver writes through slf4j into `AndroidAPS.log`, and
 * **Maintenance, Send logs** already collects that file. iPhone has no logback, so the iOS sink
 * writes here instead: a few size-bounded files in the same logs folder Send logs already zips.
 *
 * A line is scrubbed before it is written. A full Bluetooth address is cut the same way as on
 * Android ([Libre3LogMask]). A PIN, a session key and a receiver id are not kept at all.
 *
 * The screen reads [lines]. Share reads [exportText], which is capped so a long session cannot
 * break the send. Same cap as the Android driver-log screen.
 */
object Libre3FileLog {

    /** Live file name. Older files are `libre3.log.1`, `libre3.log.2`, and so on. */
    const val FILE_NAME: String = "libre3.log"

    /** One file stops growing at this size. The next line starts a new file. */
    const val MAX_BYTES: Long = 1024L * 1024L

    /** How many files to keep, the live one included. Three files, about 3 MB at most. */
    const val MAX_FILES: Int = 3

    /** How much of the live file the screen reads. Same bound as Android's driver log. */
    const val TAIL_BYTES: Long = 512L * 1024L

    /**
     * How many lines the screen asks for. The Android driver-log screen keeps this many.
     */
    const val SCREEN_LINES: Int = 1000

    /**
     * How much text a share may carry. Same bound as the Android driver-log screen.
     */
    const val MAX_SHARED_CHARACTERS: Int = 200_000

    private val installLock = AapsLock()

    @Volatile
    private var delegate: Libre3RotatingLog? = null

    /** Opens [files] once. A second call is ignored so two threads cannot swap the open file. */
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

    /** Writes one scrubbed line. Does nothing on Android, and nothing until a folder exists. */
    internal fun append(level: String, message: String) {
        try {
            current()?.append(level, message)
        } catch (_: Throwable) {
            // A log line must never take the driver down.
        }
    }

    /** Newest lines, oldest first, for the screen. Empty when this phone has no file log. */
    fun lines(): List<String> = try {
        current()?.recentLines(SCREEN_LINES).orEmpty()
    } catch (_: Throwable) {
        emptyList()
    }

    /**
     * The whole file log as one text, newest characters last, cut to [maxCharacters].
     * Empty when this phone has no file log.
     */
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

/** Opens the platform file log, if this platform has one. Android does not. */
internal expect fun libre3EnsureFileLog()

/** Local `HH:mm:ss.SSS`. The file and the memory fallback both use [libre3LogLine]. */
internal expect fun libre3LogStamp(nowMs: Long): String

/** One driver line: `HH:mm:ss.SSS LEVEL text`. */
fun libre3LogLine(atMs: Long, level: String, text: String): String =
    "${libre3LogStamp(atMs)} $level $text"
