package app.aaps.plugins.source.libre3.platform

import app.aaps.plugins.source.libre3.ports.Libre3AppLog
import java.io.File
import java.io.RandomAccessFile

/** @param directory the folder `logback.xml` writes to, from `LoggerUtils.logDirectory`. */
class AndroidLibre3AppLog(private val directory: () -> String) : Libre3AppLog {

    /**
     * The first line of the block is dropped, because reading from a byte offset almost always starts in the middle of a
     * line. Nothing is dropped when the whole file fits in the block.
     */
    override fun lastLines(maxBytes: Long): List<String> {
        val file = File(directory(), CURRENT_FILE)
        if (!file.isFile) return emptyList()
        val length = file.length()
        val from = if (length > maxBytes) length - maxBytes else 0L
        val block = RandomAccessFile(file, "r").use { handle ->
            handle.seek(from)
            val bytes = ByteArray((length - from).toInt())
            handle.readFully(bytes)
            String(bytes, Charsets.UTF_8)
        }
        val lines = block.split("\n")
        return if (from > 0L) lines.drop(1) else lines
    }

    companion object {

        /** The name of the file that is being written now. Older ones are zipped. */
        const val CURRENT_FILE = "AndroidAPS.log"
    }
}
