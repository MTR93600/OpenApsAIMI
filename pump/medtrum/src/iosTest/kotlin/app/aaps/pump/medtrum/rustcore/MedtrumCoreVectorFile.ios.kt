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
internal actual fun readMedtrumCoreVectorFile(): String {
    val start = NSBundle.mainBundle.bundlePath
    var folder = start
    while (folder.length > 1) {
        val path = "$folder/${MedtrumCoreVectors.FILE_PATH}"
        if (NSFileManager.defaultManager.fileExistsAtPath(path)) {
            return checkNotNull(NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)) { "Cannot read $path" }
        }
        folder = folder.substringBeforeLast('/', "")
    }
    error("No ${MedtrumCoreVectors.FILE_PATH} above $start")
}

/** The file is written by a JVM run only. */
internal actual fun writeMedtrumCoreVectorFileIfAsked(text: String): Boolean = false
