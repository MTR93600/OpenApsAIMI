// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

/**
 * The files of the ML plugin, seen as plain bytes. The plugin implements it on each platform
 * (later lot); this module only uses it.
 *
 * Paths are relative to the ML root `Documents/AAPS/ml/aimi/` (spec 7 section 3) and use `/`.
 * [ModelPaths] builds them. An implementation must refuse a path with `..` or a leading `/`.
 * None of these functions throws: a failure is [StoreRead.Failed] or `false`.
 *
 * A read tells "the file is not there" ([StoreRead.Missing]) from "the file may be there but
 * cannot be read" ([StoreRead.Failed]). The two must never be mixed: a registry that cannot be read
 * is not an empty registry.
 */
interface ModelFileStore {

    /** The bytes of [path]: [StoreRead.Found], [StoreRead.Missing] when there is no such file, or [StoreRead.Failed]. */
    fun read(path: String): StoreRead<ByteArray>

    /**
     * Writes [bytes] to [path] so that a reader sees the old file or the new one, never a part
     * (write a temporary file, then rename). Creates the folder when needed. True on success.
     */
    fun writeAtomically(path: String, bytes: ByteArray): Boolean

    /**
     * The file names (not paths) directly inside the folder [dir]: [StoreRead.Found] (maybe an
     * empty list), [StoreRead.Missing] when the folder does not exist, or [StoreRead.Failed].
     */
    fun list(dir: String): StoreRead<List<String>>

    /** Deletes [path]. True when the file is gone after the call (also when it did not exist). */
    fun delete(path: String): Boolean
}

/** The result of a read on a [ModelFileStore]. */
sealed interface StoreRead<out T> {

    /** The file or folder was read. Not a data class: the value can be a byte array. */
    class Found<out T>(val value: T) : StoreRead<T>

    /** The file or folder does not exist. */
    data object Missing : StoreRead<Nothing>

    /** The file or folder may exist but could not be read (no permission, I/O error, bad path). */
    data class Failed(val reason: String) : StoreRead<Nothing>
}

/** The paths of spec 7 section 3: `<hostId>/<modelId>.aimi` and `<hostId>/model_registry.json`. */
object ModelPaths {

    /** Spec 4 section 2.1: the registry file name, next to the model files. */
    const val REGISTRY_FILE_NAME = "model_registry.json"

    /** The folder of [hostId], or null when the id is not safe as a folder name. */
    fun hostDir(hostId: String): String? = hostId.takeIf { RegistryRules.isValidHostId(it) }

    fun registryFile(hostId: String): String? = hostDir(hostId)?.let { "$it/$REGISTRY_FILE_NAME" }

    fun modelFile(hostId: String, modelId: String): String? {
        val dir = hostDir(hostId) ?: return null
        if (!RegistryRules.isValidModelId(modelId)) return null
        return "$dir/${RegistryRules.fileNameOf(modelId)}"
    }
}

/** A registry and the SHA-256 of the file bytes it was read from ([RegistryFiles.ABSENT] when there was no file). */
class ReadRegistry(val registry: ModelRegistry, val contentSha256: String)

/**
 * Glue between [ModelFileStore] and the pure registry. No platform code: it only calls the store.
 */
object RegistryFiles {

    /** [ReadRegistry.contentSha256] when there is no registry file. Never a valid SHA-256 text. */
    const val ABSENT = "absent"

    /**
     * The registry of [hostId].
     *
     * - An empty registry only when the registry file is really absent ([StoreRead.Missing]).
     * - Null when the folder or the file cannot be read ([StoreRead.Failed]), or when the file
     *   cannot be decoded or belongs to another host (see [ModelRegistryJson.decode]). Then no model
     *   of the host is served, and the host keeps its fallback.
     * - The empty registry of the host when the file is obsolete ([ModelRegistryJson.decodeObsolete]).
     */
    fun load(store: ModelFileStore, hostId: String): ModelRegistry? = loadWithHash(store, hostId)?.registry

    /**
     * Same as [load], with the SHA-256 of the file bytes the registry was decoded from ([ABSENT]
     * when the file is not there). Give this hash to [commit]: it refuses to write when the file
     * changed since this read.
     */
    fun loadWithHash(store: ModelFileStore, hostId: String): ReadRegistry? {
        val path = ModelPaths.registryFile(hostId) ?: return null
        val listed = when (val names = store.list(hostId)) {
            is StoreRead.Found -> ModelPaths.REGISTRY_FILE_NAME in names.value
            StoreRead.Missing -> false
            is StoreRead.Failed -> return null
        }
        return when (val read = store.read(path)) {
            is StoreRead.Found -> {
                val text = read.value.decodeToString()
                // An obsolete file (written for another head mode, spec 7 D7-18) reads as the empty
                // registry of the host, with the hash of the old bytes: the next commit replaces it.
                (ModelRegistryJson.decode(text)?.takeIf { it.hostId == hostId } ?: ModelRegistryJson.decodeObsolete(text, hostId))
                    ?.let { ReadRegistry(it, Sha256.fingerprint(read.value)) }
            }
            // The folder lists the file but the read says it is not there: the store is not
            // consistent, so the registry is not known.
            StoreRead.Missing -> if (listed) null else ModelRegistry.empty(hostId)?.let { ReadRegistry(it, ABSENT) }
            is StoreRead.Failed -> null
        }
    }

    /**
     * The SHA-256 of the registry file of [hostId] as it is now: [ABSENT] when there is no file,
     * null when it cannot be read. No decoding.
     */
    fun contentHash(store: ModelFileStore, hostId: String): String? {
        val path = ModelPaths.registryFile(hostId) ?: return null
        return when (val read = store.read(path)) {
            is StoreRead.Found -> Sha256.fingerprint(read.value)
            StoreRead.Missing -> ABSENT
            is StoreRead.Failed -> null
        }
    }

    /**
     * Writes the registry of an [RegistryOutcome.Applied], then deletes its files (spec 4: files are
     * deleted after the registry is written). Returns false when the registry could not be written;
     * then no file is deleted. A file that cannot be deleted stays: it is no longer served, because
     * the registry marks it deleted.
     *
     * Compare and swap: [expectedContentSha256] is [ReadRegistry.contentSha256] of the read the
     * outcome was computed from. When the file holds other bytes now (another writer changed it in
     * between), nothing is written and the call returns false: the caller reads again and decides
     * again. The check and the write are two calls on the store, so two writers in the same instant
     * can still race; it closes the long window (a whole decision) to a short one.
     *
     * A registry file that exists but cannot be read or decoded is never overwritten: records are
     * never removed (spec 4 section 2.1), so the call returns false and changes nothing.
     */
    fun commit(store: ModelFileStore, outcome: RegistryOutcome.Applied, expectedContentSha256: String): Boolean {
        val hostId = outcome.registry.hostId
        val path = ModelPaths.registryFile(hostId) ?: return false
        val current = loadWithHash(store, hostId) ?: return false
        if (current.contentSha256 != expectedContentSha256) return false
        if (!store.writeAtomically(path, ModelRegistryJson.encode(outcome.registry).encodeToByteArray())) return false
        for (name in outcome.filesToDelete) {
            store.delete("$hostId/$name")
        }
        return true
    }

    /**
     * Reads the file of [entry] and gives its bytes only when they have the stored fingerprint and
     * size. Null when the file is missing or does not match: the caller must not load it, and
     * should call [RegistryMachine.verifyArtifact] to quarantine it.
     */
    fun readVerified(store: ModelFileStore, entry: ModelEntry): ByteArray? {
        if (entry.artifactDeletedAtMs != null) return null
        val path = ModelPaths.modelFile(entry.hostId, entry.modelId) ?: return null
        val bytes = (store.read(path) as? StoreRead.Found)?.value ?: return null
        return bytes.takeIf { RegistryMachine.integrityProblem(entry, Sha256.fingerprint(it), it.size.toLong()) == null }
    }

    /**
     * Model files in the folder of [registry] that no entry with a kept file knows: orphan files
     * (spec 4 section 2.1), and files left behind by a delete that failed. They are never served.
     * Spec 4 asks to create a QUARANTINED record for an orphan; that needs the reader's metadata,
     * so here they are only listed. Null when the folder cannot be read; empty when it does not exist.
     */
    fun orphanFiles(store: ModelFileStore, registry: ModelRegistry): List<String>? {
        val known = registry.models.filter { it.artifactDeletedAtMs == null }.map { it.artifactFileName }.toSet()
        val names = when (val listed = store.list(registry.hostId)) {
            is StoreRead.Found -> listed.value
            StoreRead.Missing -> return emptyList()
            is StoreRead.Failed -> return null
        }
        return names.filter { it.endsWith(RegistryRules.MODEL_FILE_EXTENSION) && it !in known }
    }
}
