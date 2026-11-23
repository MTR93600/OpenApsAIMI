// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.StoreRead

/**
 * The few file calls [RootedModelFileStore] needs, on absolute paths with `/`. One implementation
 * per platform (java.io on Android, Foundation on iOS). None of them may throw.
 */
interface ModelFileOps {

    fun exists(path: String): Boolean

    fun isDirectory(path: String): Boolean

    /** The names inside the folder [path], or null when it cannot be listed. */
    fun listNames(path: String): List<String>?

    /** The bytes of the file [path], or null when it cannot be read. */
    fun readBytes(path: String): ByteArray?

    /** Writes a temporary file next to [path], then renames it to [path]. True on success. */
    fun writeAtomically(path: String, bytes: ByteArray): Boolean

    /** Creates the folder [path] and its parents. True when it exists after the call. */
    fun makeDirectories(path: String): Boolean

    /** Deletes the file [path]. True when the call worked. */
    fun delete(path: String): Boolean
}

/**
 * [ModelFileStore] under the ML root `<anchor>/AAPS/ml/aimi` (spec 7 section 3). [anchor] is the
 * Documents folder of the platform; null when the platform gave none, and then every call fails.
 *
 * "Missing" and "failed" are never mixed (see [ModelFileStore]). A path that does not exist is
 * [StoreRead.Missing] only when the folders above it can be listed and one of them really does not
 * hold the next name. If the anchor cannot be listed (no permission, storage not mounted), the
 * answer is [StoreRead.Failed]: a registry that cannot be read is never taken for an empty one.
 *
 * Paths are refused (failed read, false) when they are empty, start with `/`, hold `\`, an empty
 * part, `.` or `..`.
 */
class RootedModelFileStore(
    private val anchor: String?,
    private val fs: ModelFileOps,
    private val rootRelative: String = ML_ROOT,
) : ModelFileStore {

    override fun read(path: String): StoreRead<ByteArray> {
        val abs = absolute(path) ?: return StoreRead.Failed("bad path or no root")
        return when (presence(path)) {
            Presence.PRESENT ->
                if (fs.isDirectory(abs)) StoreRead.Failed("$path is a folder")
                else fs.readBytes(abs)?.let { StoreRead.Found(it) } ?: StoreRead.Failed("cannot read $path")
            Presence.ABSENT -> StoreRead.Missing
            Presence.UNKNOWN -> StoreRead.Failed("cannot check $path")
        }
    }

    override fun writeAtomically(path: String, bytes: ByteArray): Boolean {
        val abs = absolute(path) ?: return false
        val parent = abs.substringBeforeLast('/')
        if (!fs.makeDirectories(parent)) return false
        return fs.writeAtomically(abs, bytes)
    }

    override fun list(dir: String): StoreRead<List<String>> {
        val abs = absolute(dir) ?: return StoreRead.Failed("bad path or no root")
        return when (presence(dir)) {
            Presence.PRESENT ->
                if (!fs.isDirectory(abs)) StoreRead.Failed("$dir is not a folder")
                else fs.listNames(abs)?.let { StoreRead.Found(it) } ?: StoreRead.Failed("cannot list $dir")
            Presence.ABSENT -> StoreRead.Missing
            Presence.UNKNOWN -> StoreRead.Failed("cannot check $dir")
        }
    }

    override fun delete(path: String): Boolean {
        val abs = absolute(path) ?: return false
        return when (presence(path)) {
            Presence.ABSENT -> true
            Presence.UNKNOWN -> false
            Presence.PRESENT -> !fs.isDirectory(abs) && fs.delete(abs) && !fs.exists(abs)
        }
    }

    private enum class Presence { PRESENT, ABSENT, UNKNOWN }

    /**
     * Walks from the anchor down to [path]. ABSENT only when a listed folder does not hold the next
     * name; UNKNOWN when a folder on the way cannot be listed, or when the answers do not agree.
     */
    private fun presence(path: String): Presence {
        val root = anchor ?: return Presence.UNKNOWN
        if (fs.exists("$root/$rootRelative/$path")) return Presence.PRESENT
        if (!fs.isDirectory(root)) return Presence.UNKNOWN
        var current = root
        for (part in "$rootRelative/$path".split('/')) {
            val names = fs.listNames(current) ?: return Presence.UNKNOWN
            if (part !in names) return Presence.ABSENT
            current = "$current/$part"
            // A file where a folder should be: the path cannot exist, but this is not a clean "missing".
            if (current != "$root/$rootRelative/$path" && !fs.isDirectory(current)) return Presence.UNKNOWN
        }
        // Every part is listed, yet exists() said no: the storage does not answer the same twice.
        return Presence.UNKNOWN
    }

    private fun absolute(path: String): String? {
        val root = anchor ?: return null
        if (!isSafe(path)) return null
        return "$root/$rootRelative/$path"
    }

    companion object {

        /** Spec 7 section 3: `Documents/AAPS/ml/aimi/`. */
        const val ML_ROOT = "AAPS/ml/aimi"

        /** True for a relative path made of plain names, separated by `/`. */
        fun isSafe(path: String): Boolean {
            if (path.isEmpty() || path.startsWith('/') || path.contains('\\')) return false
            return path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
        }
    }
}

/**
 * The store of a platform with no ML folder (the desktop). Every read is [StoreRead.Failed] and
 * every write is refused, so the registry is "not known": no model is served, and an empty registry
 * is never written over real data.
 */
class FailingModelFileStore(private val reason: String) : ModelFileStore {

    override fun read(path: String): StoreRead<ByteArray> = StoreRead.Failed(reason)
    override fun writeAtomically(path: String, bytes: ByteArray): Boolean = false
    override fun list(dir: String): StoreRead<List<String>> = StoreRead.Failed(reason)
    override fun delete(path: String): Boolean = false
}
