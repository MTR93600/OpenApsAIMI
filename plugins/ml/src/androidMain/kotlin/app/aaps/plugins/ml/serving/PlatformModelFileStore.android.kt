// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

import android.content.Context
import android.os.Environment
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.ModelPaths
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/** The store on [location], over java.io. */
internal actual fun platformModelFileStore(location: MlModelLocation): ModelFileStore =
    RootedModelFileStore(anchor = location.anchor, fs = JavaModelFileOps, rootRelative = location.rootRelative)

/**
 * The model folder on Android.
 *
 * Preferred: `Documents/AAPS/ml/aimi`, the same `Documents/AAPS` as the other AAPS files
 * (`FileListProviderImpl`, `AimiModelHandler`). On Android 11 and later a file made by another
 * install (an older build, a restore) can be there but not readable by this one. Then the files go
 * to the app folder on the external storage, `<app external files>/ml/aimi`, which this install
 * always owns. The rule is the one of `AimiStorageDirSelector` (used by `AimiStorageHelper` in
 * `:plugins:aps`), copied here in small, so this module does not depend on `:plugins:aps`.
 *
 * The choice is made once, at the first call (off the tick), then kept for the life of the process.
 */
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class AndroidMlModelFolder(
    private val context: Context,
    private val aapsLogger: AAPSLogger,
) : MlModelFolder {

    @Volatile private var chosen: MlModelLocation? = null

    @Synchronized
    override fun location(): MlModelLocation {
        chosen?.let { return it }
        val documents = runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS) }.getOrNull()
        val appExternal = runCatching { context.getExternalFilesDir(null) }.getOrNull()
        val choice = MlModelFolderRule.choose(
            documents = documents?.absolutePath?.trimEnd('/'),
            appExternal = appExternal?.absolutePath?.trimEnd('/'),
            usable = MlModelFolderRule::isUsableJavaFolder,
        )
        chosen = choice.location
        if (choice.reason == null) aapsLogger.info(LTag.APS, "AIMI_ML model folder: ${choice.location.shownPath}")
        else aapsLogger.warn(LTag.APS, "AIMI_ML model folder: ${choice.location.shownPath} (${choice.reason})")
        return choice.location
    }
}

/** The folder rule of [AndroidMlModelFolder], without Android, so a host test can check it. */
internal object MlModelFolderRule {

    /** Under the app folder: `<app external files>/ml/aimi`. */
    const val APP_ROOT = "ml/aimi"

    class Choice(val location: MlModelLocation, val reason: String?)

    /**
     * 1. `<documents>/AAPS/ml/aimi` when [usable] says yes;
     * 2. else `<appExternal>/ml/aimi` when there is an app folder;
     * 3. else the Documents folder anyway: its reads fail, so no model is served.
     */
    fun choose(documents: String?, appExternal: String?, usable: (String) -> Boolean): Choice {
        val preferred = MlModelLocation(documents, RootedModelFileStore.ML_ROOT)
        val preferredPath = preferred.shownPath
        val why = when {
            preferredPath == null -> "no Documents folder"
            runCatching { usable(preferredPath) }.getOrDefault(false) -> return Choice(preferred, null)
            else -> "Documents/AAPS/ml/aimi cannot be read or written by this install"
        }
        if (appExternal != null) return Choice(MlModelLocation(appExternal, APP_ROOT, isFallback = true), why)
        return Choice(preferred, "$why, and no app folder")
    }

    /**
     * True when this install can use the folder [path]: it exists (or can be made), can be listed,
     * read and written, and the AIMI registry, when it is there, can be read.
     */
    fun isUsableJavaFolder(path: String): Boolean {
        val dir = File(path)
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return false
        if (!dir.canRead() || !dir.canWrite() || dir.list() == null) return false
        val registry = ModelPaths.registryFile(HostModelKind.HOST_AIMI)?.let { File(dir, it) } ?: return false
        return !registry.exists() || registry.canRead()
    }
}

/** [ModelFileOps] over java.io. Never throws: every exception becomes null or false. */
internal object JavaModelFileOps : ModelFileOps {

    override fun exists(path: String): Boolean = runCatching { File(path).exists() }.getOrDefault(false)

    override fun isDirectory(path: String): Boolean = runCatching { File(path).isDirectory }.getOrDefault(false)

    override fun listNames(path: String): List<String>? = runCatching { File(path).list()?.toList() }.getOrNull()

    override fun readBytes(path: String): ByteArray? = runCatching { File(path).readBytes() }.getOrNull()

    /**
     * Writes `.<name>.<unique>.tmp` in the same folder and flushes it to the disk, then moves it over
     * [path] with one atomic rename, then flushes the folder, so the rename itself survives a power
     * cut. A reader sees the old file or the new one, never a part. The temporary name is unique per
     * write, so two writes at the same time never share a temporary file.
     */
    override fun writeAtomically(path: String, bytes: ByteArray): Boolean {
        val target = File(path)
        val dir = target.parentFile ?: return false
        val temp = File(dir, ".${target.name}.${UUID.randomUUID()}.tmp")
        val done = runCatching {
            FileOutputStream(temp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            true
        }.getOrDefault(false)
        if (!done) {
            runCatching { temp.delete() }
            return false
        }
        syncFolder(dir)
        return true
    }

    /** Flushes the folder entry of the rename. Not every file system allows it (not Windows): a failure is ignored. */
    private fun syncFolder(dir: File) {
        runCatching { FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } }
    }

    override fun makeDirectories(path: String): Boolean = runCatching {
        val dir = File(path)
        dir.isDirectory || dir.mkdirs() || dir.isDirectory
    }.getOrDefault(false)

    override fun delete(path: String): Boolean = runCatching { File(path).delete() }.getOrDefault(false)
}
