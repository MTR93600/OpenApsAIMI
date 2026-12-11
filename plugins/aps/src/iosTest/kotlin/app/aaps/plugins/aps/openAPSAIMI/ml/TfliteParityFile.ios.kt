package app.aaps.plugins.aps.openAPSAIMI.ml

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile

/**
 * The text of one file of `src/tfliteParity`. A simulator test is a process of the Mac, so it can
 * read the file of the checkout. Its working folder is a folder of the simulator, so the module
 * folder is found from the place of the test program (`build/bin/...` in the module): the first
 * folder above it that holds the file. The JVM tests have their own function with this name.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun readTfliteParityFile(name: String): String {
    val start = NSBundle.mainBundle.bundlePath
    var folder = start
    while (folder.length > 1) {
        val path = "$folder/src/tfliteParity/$name"
        if (NSFileManager.defaultManager.fileExistsAtPath(path)) {
            return checkNotNull(NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)) { "Cannot read $path" }
        }
        folder = folder.substringBeforeLast('/', "")
    }
    error("No src/tfliteParity/$name above $start")
}

/** A file of `src/tfliteParity` is written by a JVM run only. The JVM tests have their own function with this name. */
internal fun writeTfliteParityFileIfAsked(name: String, text: String): Boolean = false
