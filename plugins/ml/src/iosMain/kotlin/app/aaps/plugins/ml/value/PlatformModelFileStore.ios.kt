// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.plugins.aimilearning.registry.ModelFileStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.cinterop.BooleanVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Foundation.NSData
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.memcpy

/** The store on [location], over Foundation. */
internal actual fun platformModelFileStore(location: MlModelLocation): ModelFileStore =
    RootedModelFileStore(anchor = location.anchor, fs = FoundationModelFileOps, rootRelative = location.rootRelative)

/**
 * The Documents folder of the app, as the other AAPS iOS files resolve it (`iosTickAimiRoot`,
 * `IosPrefsFileAccess`, `IosLogFiles`). The ML files go to `Documents/AAPS/ml/aimi`. The app
 * sandbox belongs to this install only, so there is no other folder to fall back to.
 */
@ContributesBinding(AppScope::class)
@Inject
@OptIn(ExperimentalForeignApi::class)
class IosMlModelFolder : MlModelFolder {

    private val location: MlModelLocation by lazy {
        val documents = NSSearchPathForDirectoriesInDomains(NSDocumentDirectory, NSUserDomainMask, true).firstOrNull() as? String
        MlModelLocation(anchor = documents?.trimEnd('/'), rootRelative = RootedModelFileStore.ML_ROOT)
    }

    override fun location(): MlModelLocation = location

    override fun chosenFolder(): String? = location.shownPath
}

/** [ModelFileOps] over Foundation. Never throws. */
@OptIn(ExperimentalForeignApi::class)
internal object FoundationModelFileOps : ModelFileOps {

    private val manager: NSFileManager get() = NSFileManager.defaultManager

    override fun exists(path: String): Boolean = manager.fileExistsAtPath(path)

    override fun isDirectory(path: String): Boolean = memScoped {
        val dir = alloc<BooleanVar>()
        manager.fileExistsAtPath(path, isDirectory = dir.ptr) && dir.value
    }

    override fun listNames(path: String): List<String>? =
        manager.contentsOfDirectoryAtPath(path, error = null)?.mapNotNull { it as? String }

    override fun readBytes(path: String): ByteArray? {
        val data = NSData.dataWithContentsOfFile(path) ?: return null
        val size = data.length.toInt()
        val out = ByteArray(size)
        if (size == 0) return out
        val source = data.bytes ?: return null
        out.usePinned { pinned -> memcpy(pinned.addressOf(0), source, data.length) }
        return out
    }

    /**
     * `atomically = true`: Foundation writes a temporary file with a unique name, then renames it
     * over [path].
     */
    override fun writeAtomically(path: String, bytes: ByteArray): Boolean {
        val data = if (bytes.isEmpty()) {
            NSData()
        } else {
            bytes.usePinned { pinned -> NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong()) }
        }
        return data.writeToFile(path, atomically = true)
    }

    override fun makeDirectories(path: String): Boolean {
        if (isDirectory(path)) return true
        return manager.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null) || isDirectory(path)
    }

    override fun delete(path: String): Boolean = manager.removeItemAtPath(path, error = null)
}
