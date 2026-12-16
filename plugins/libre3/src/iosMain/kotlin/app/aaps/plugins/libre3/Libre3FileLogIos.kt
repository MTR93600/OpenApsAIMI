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
import platform.Foundation.fileHandleForWritingAtPath
import platform.Foundation.seekToEndOfFile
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
 * [Libre3LogFiles] on the real phone, through Foundation.
 *
 * Called only while the rotator holds its lock.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private class Libre3FoundationLogFiles(
    private val directory: String,
) : Libre3LogFiles {

    private val manager = NSFileManager.defaultManager

    override fun size(name: String): Long {
        val path = path(name)
        if (!manager.fileExistsAtPath(path)) return 0L
        return (manager.attributesOfItemAtPath(path, null)?.get(NSFileSize) as? Number)?.toLong() ?: 0L
    }

    override fun exists(name: String): Boolean = manager.fileExistsAtPath(path(name))

    override fun read(name: String): String {
        if (!exists(name)) return ""
        return NSString.stringWithContentsOfFile(path(name), encoding = NSUTF8StringEncoding, error = null) ?: ""
    }

    override fun append(name: String, text: String) {
        val path = path(name)
        val data = NSString.create(string = text).dataUsingEncoding(NSUTF8StringEncoding) ?: return
        if (!manager.fileExistsAtPath(path)) {
            manager.createFileAtPath(path, contents = data, attributes = null)
            return
        }
        val handle = NSFileHandle.fileHandleForWritingAtPath(path) ?: return
        try {
            handle.seekToEndOfFile()
            handle.writeData(data)
        } catch (_: Throwable) {
            // A full disk drops the line. The driver keeps running.
        } finally {
            handle.closeFile()
        }
    }

    override fun delete(name: String) {
        val path = path(name)
        if (manager.fileExistsAtPath(path)) manager.removeItemAtPath(path, null)
    }

    override fun move(from: String, to: String) {
        val source = path(from)
        if (!manager.fileExistsAtPath(source)) return
        val target = path(to)
        if (manager.fileExistsAtPath(target)) manager.removeItemAtPath(target, null)
        manager.moveItemAtPath(source, toPath = target, error = null)
    }

    private fun path(name: String): String = "$directory/$name"
}
