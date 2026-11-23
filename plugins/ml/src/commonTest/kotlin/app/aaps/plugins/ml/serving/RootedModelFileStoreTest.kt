// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.RegistryFiles
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.StoreRead
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Missing" and "failed" are never mixed (spec 4 section 2.1); paths stay under the ML root. */
class RootedModelFileStoreTest {

    /** Folders and files in memory. A folder in [unlistable] cannot be listed. */
    private class MemoryFs : ModelFileOps {
        val dirs = mutableSetOf("/docs")
        val files = mutableMapOf<String, ByteArray>()
        val unlistable = mutableSetOf<String>()
        var failWrites = false

        override fun exists(path: String) = path in dirs || path in files
        override fun isDirectory(path: String) = path in dirs
        override fun listNames(path: String): List<String>? {
            if (path in unlistable || path !in dirs) return null
            return (dirs + files.keys).filter { it.substringBeforeLast('/') == path && it != path }.map { it.substringAfterLast('/') }
        }

        override fun readBytes(path: String) = files[path]?.copyOf()
        override fun writeAtomically(path: String, bytes: ByteArray): Boolean {
            if (failWrites) return false
            files[path] = bytes.copyOf()
            return true
        }

        override fun makeDirectories(path: String): Boolean {
            var p = path
            while (p.length > "/docs".length) {
                dirs += p
                p = p.substringBeforeLast('/')
            }
            return true
        }

        override fun delete(path: String) = files.remove(path) != null
    }

    private val fs = MemoryFs()
    private val store = RootedModelFileStore(anchor = "/docs", fs = fs)

    @Test
    fun a_file_under_a_missing_folder_is_missing() {
        assertEquals(StoreRead.Missing, store.read("AIMI/model_registry.json"))
        assertEquals(StoreRead.Missing, store.list("AIMI"))
    }

    @Test
    fun an_anchor_that_cannot_be_listed_is_a_failure_not_a_missing_file() {
        fs.unlistable += "/docs"
        assertIs<StoreRead.Failed>(store.read("AIMI/model_registry.json"))
        assertIs<StoreRead.Failed>(store.list("AIMI"))
        assertFalse(store.delete("AIMI/m1.aimi"))
    }

    @Test
    fun no_anchor_fails_every_call() {
        val none = RootedModelFileStore(anchor = null, fs = fs)
        assertIs<StoreRead.Failed>(none.read("AIMI/model_registry.json"))
        assertFalse(none.writeAtomically("AIMI/model_registry.json", byteArrayOf(1)))
    }

    @Test
    fun write_then_read_and_list() {
        assertTrue(store.writeAtomically("AIMI/m1.aimi", byteArrayOf(1, 2, 3)))
        assertTrue(byteArrayOf(1, 2, 3).contentEquals(assertIs<StoreRead.Found<ByteArray>>(store.read("AIMI/m1.aimi")).value))
        assertEquals(listOf("m1.aimi"), assertIs<StoreRead.Found<List<String>>>(store.list("AIMI")).value)
        assertTrue("/docs/AAPS/ml/aimi/AIMI/m1.aimi" in fs.files)
        assertTrue(store.delete("AIMI/m1.aimi"))
        assertEquals(StoreRead.Missing, store.read("AIMI/m1.aimi"))
        assertTrue(store.delete("AIMI/m1.aimi")) // already gone
    }

    @Test
    fun unsafe_paths_are_refused() {
        for (bad in listOf("", "/AIMI/x", "../x", "AIMI/../x", "AIMI//x", "AIMI/./x", "AIMI\\x")) {
            assertIs<StoreRead.Failed>(store.read(bad), bad)
            assertFalse(store.writeAtomically(bad, byteArrayOf(1)), bad)
            assertFalse(store.delete(bad), bad)
        }
        assertTrue(fs.files.isEmpty())
    }

    @Test
    fun a_registry_behind_an_unreadable_folder_is_not_taken_for_an_empty_one() {
        assertTrue(store.writeAtomically("AIMI/model_registry.json", "{}".encodeToByteArray()))
        fs.unlistable += "/docs/AAPS/ml/aimi/AIMI"
        assertNull(RegistryFiles.load(store, HostModelKind.HOST_AIMI))
        val empty = ModelRegistry.empty(HostModelKind.HOST_AIMI)!!
        assertFalse(RegistryFiles.commit(store, RegistryOutcome.Applied(empty), RegistryFiles.ABSENT))
        assertEquals("{}", fs.files["/docs/AAPS/ml/aimi/AIMI/model_registry.json"]!!.decodeToString())
    }

    @Test
    fun no_folder_yet_gives_an_empty_registry_that_can_be_written() {
        val empty = assertNotNull(RegistryFiles.load(store, HostModelKind.HOST_AIMI))
        assertTrue(RegistryFiles.commit(store, RegistryOutcome.Applied(empty), RegistryFiles.ABSENT))
        assertNotNull(RegistryFiles.load(store, HostModelKind.HOST_AIMI))
    }

    @Test
    fun the_failing_store_never_writes() {
        val failing = FailingModelFileStore("desktop")
        assertNull(RegistryFiles.load(failing, HostModelKind.HOST_AIMI))
        assertFalse(failing.writeAtomically("AIMI/model_registry.json", byteArrayOf(1)))
        assertFalse(RegistryFiles.commit(failing, RegistryOutcome.Applied(ModelRegistry.empty(HostModelKind.HOST_AIMI)!!), RegistryFiles.ABSENT))
    }
}
