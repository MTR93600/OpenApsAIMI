package app.aaps.pump.medtrum.rustcore

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile

/**
 * A simulator test is a process of the Mac, so it can read the file of the checkout. Its working
 * folder is a folder of the simulator, so the module folder is found from the place of the test
 * program (`build/bin/...` in the module): the first folder above it that holds the file.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun readMedtrumCoreVectorFile(path: String): String {
    val start = NSBundle.mainBundle.bundlePath
    var folder = start
    while (folder.length > 1) {
        val file = "$folder/$path"
        if (NSFileManager.defaultManager.fileExistsAtPath(file)) {
            return checkNotNull(NSString.stringWithContentsOfFile(file, NSUTF8StringEncoding, null)) { "Cannot read $file" }
        }
        folder = folder.substringBeforeLast('/', "")
    }
    error("No $path above $start")
}

/** The file is written by a JVM run only. */
internal actual fun writeMedtrumCoreVectorFileIfAsked(path: String, text: String): Boolean = false
