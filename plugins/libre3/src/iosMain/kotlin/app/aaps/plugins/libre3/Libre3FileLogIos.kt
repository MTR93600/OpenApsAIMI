package app.aaps.plugins.libre3

import app.aaps.core.interfaces.ios.IosAapsDirectories
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSLocale
import platform.Foundation.NSString
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.stringFromDate
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.closeFile
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Foundation.fileHandleForReadingAtPath
import platform.Foundation.fileHandleForWritingAtPath
import platform.Foundation.readDataOfLength
import platform.Foundation.seekToEndOfFile
import platform.Foundation.seekToFileOffset
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeData

private val stampLock = AapsLock()
private val stampFormat = NSDateFormatter().apply {
    locale = NSLocale(localeIdentifier = "en_US_POSIX")
    dateFormat = "HH:mm:ss.SSS"
}

/** Local `HH:mm:ss.SSS`. The formatter is not safe to share across threads. */
@OptIn(ExperimentalForeignApi::class)
internal actual fun libre3LogStamp(nowMs: Long): String = stampLock.withLock {
    stampFormat.stringFromDate(NSDate.dateWithTimeIntervalSince1970(nowMs.toDouble() / 1000.0))
}

/**
 * Puts the rotating Libre 3 log in `Documents/AAPS/logs`, next to `aaps.log`.
 *
 * Send logs already zips that folder. The file name is [Libre3FileLog.FILE_NAME], so the same
 * listing that finds `aaps.log` can find this one too.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun libre3EnsureFileLog() {
    if (Libre3FileLog.isInstalled()) return
    val dir = IosAapsDirectories().logs ?: return
    val manager = NSFileManager.defaultManager
    manager.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
    if (!manager.isWritableFileAtPath(dir)) return
    Libre3FileLog.install(Libre3FoundationLogFiles(dir))
}

/**
 * [Libre3LogFiles] on the real phone.
 *
 * The live file's write handle stays open. It is closed only when that file is moved or deleted,
 * which is a rotation. The size is read from disk every [SIZE_EVERY] writes, not on every line,
 * because this runs on the Bluetooth queue.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private class Libre3FoundationLogFiles(
    private val directory: String,
) : Libre3LogFiles {

    private val manager = NSFileManager.defaultManager
    private var writer: NSFileHandle? = null
    private var writerName: String? = null
    private var cachedSize = 0L
    private var writesSinceSize = SIZE_EVERY

    override fun size(name: String): Long {
        if (name == writerName && writesSinceSize < SIZE_EVERY) return cachedSize
        val measured = measure(name)
        if (name == writerName) {
            cachedSize = measured
            writesSinceSize = 0
            if (measured == 0L && !manager.fileExistsAtPath(path(name))) closeWriter()
        }
        return measured
    }

    override fun exists(name: String): Boolean = manager.fileExistsAtPath(path(name))

    override fun read(name: String): String {
        if (!exists(name)) return ""
        return NSString.stringWithContentsOfFile(path(name), encoding = NSUTF8StringEncoding, error = null) ?: ""
    }

    override fun readTail(name: String, maxBytes: Long): Libre3LogTail {
        val length = measure(name)
        if (length <= 0L) return Libre3LogTail("", false)
        val from = if (length > maxBytes) length - maxBytes else 0L
        val handle = NSFileHandle.fileHandleForReadingAtPath(path(name)) ?: return Libre3LogTail("", false)
        val text = try {
            handle.seekToFileOffset(from.toULong())
            val data = handle.readDataOfLength((length - from).toULong())
            NSString.create(data = data, encoding = NSUTF8StringEncoding)?.toString().orEmpty()
        } catch (_: Throwable) {
            ""
        } finally {
            handle.closeFile()
        }
        return Libre3LogTail(text, cut = from > 0L)
    }

    override fun append(name: String, text: String) {
        val data = NSString.create(string = text).dataUsingEncoding(NSUTF8StringEncoding) ?: return
        val handle = writer(name) ?: return
        try {
            handle.writeData(data)
            cachedSize += data.length.toLong()
            writesSinceSize++
        } catch (_: Throwable) {
            closeWriter()
        }
    }

    override fun delete(name: String) {
        if (name == writerName) closeWriter()
        val file = path(name)
        if (manager.fileExistsAtPath(file)) manager.removeItemAtPath(file, null)
    }

    override fun move(from: String, to: String) {
        if (from == writerName || to == writerName) closeWriter()
        val source = path(from)
        if (!manager.fileExistsAtPath(source)) return
        val target = path(to)
        if (manager.fileExistsAtPath(target)) manager.removeItemAtPath(target, null)
        manager.moveItemAtPath(source, toPath = target, error = null)
    }

    private fun writer(name: String): NSFileHandle? {
        if (writerName == name && writer != null) return writer
        closeWriter()
        val file = path(name)
        if (!manager.fileExistsAtPath(file)) manager.createFileAtPath(file, contents = null, attributes = null)
        val handle = NSFileHandle.fileHandleForWritingAtPath(file) ?: return null
        handle.seekToEndOfFile()
        writer = handle
        writerName = name
        cachedSize = measure(name)
        writesSinceSize = 0
        return handle
    }

    private fun closeWriter() {
        writer?.closeFile()
        writer = null
        writerName = null
        writesSinceSize = SIZE_EVERY
    }

    private fun measure(name: String): Long {
        val file = path(name)
        if (!manager.fileExistsAtPath(file)) return 0L
        return (manager.attributesOfItemAtPath(file, null)?.get(NSFileSize) as? Number)?.toLong() ?: 0L
    }

    private fun path(name: String): String = "$directory/$name"

    private companion object {
        const val SIZE_EVERY = 32
    }
}
