// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.T0
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.add
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.aimi
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.applied
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.bytesOf
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.valueChallenger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The registry on a [ModelFileStore] (in memory here; the platform stores come later). */
class RegistryFilesTest {

    private val host = HostModelKind.HOST_AIMI

    @Test
    fun paths_follow_spec_seven() {
        assertEquals("AIMI/model_registry.json", ModelPaths.registryFile(host))
        assertEquals("AIMI/3f7c2a10-9b1e.aimi", ModelPaths.modelFile(host, "3f7c2a10-9b1e"))
        assertNull(ModelPaths.modelFile(host, "../x"))
        assertNull(ModelPaths.modelFile("aimi/..", "m1"))
        assertNull(ModelPaths.hostDir("A_HOST_NAME_TOO_LONG"))
    }

    @Test
    fun no_registry_file_gives_an_empty_registry() {
        assertEquals(aimi(), RegistryFiles.load(InMemoryModelFileStore(), host))
    }

    @Test
    fun broken_registry_file_gives_null() {
        val store = InMemoryModelFileStore()
        store.files["AIMI/model_registry.json"] = "not json".encodeToByteArray()
        assertNull(RegistryFiles.load(store, host))
    }

    @Test
    fun folder_that_cannot_be_listed_gives_null_not_empty() {
        val store = InMemoryModelFileStore()
        store.failList = true
        assertNull(RegistryFiles.load(store, host))
    }

    @Test
    fun registry_file_that_cannot_be_read_gives_null_not_empty() {
        val store = InMemoryModelFileStore()
        store.files["AIMI/model_registry.json"] = ModelRegistryJson.encode(add(aimi(), "m1", T0)).encodeToByteArray()
        store.failReads = true
        assertNull(RegistryFiles.load(store, host))
        // Also when the read fails and the file is not there: a failure is never "absent".
        val empty = InMemoryModelFileStore()
        empty.failReads = true
        assertNull(RegistryFiles.load(empty, host))
    }

    @Test
    fun commit_never_overwrites_a_registry_that_cannot_be_read() {
        val store = InMemoryModelFileStore()
        val stored = ModelRegistryJson.encode(add(aimi(), "m1", T0)).encodeToByteArray()
        store.files["AIMI/model_registry.json"] = stored
        store.files["AIMI/m1.aimi"] = bytesOf("m1")
        store.failReads = true
        val out = applied(RegistryMachine.addChallenger(aimi(), valueChallenger("m2"), T0 + DAY))
        assertFalse(RegistryFiles.commit(store, out))
        assertContentEquals(stored, store.files["AIMI/model_registry.json"])
        store.failReads = false
        store.failList = true
        assertFalse(RegistryFiles.commit(store, out))
        assertContentEquals(stored, store.files["AIMI/model_registry.json"])
    }

    @Test
    fun commit_never_overwrites_a_broken_registry_file() {
        val store = InMemoryModelFileStore()
        store.files["AIMI/model_registry.json"] = "not json".encodeToByteArray()
        store.files["AIMI/m1.aimi"] = bytesOf("m1")
        val r1 = add(aimi(), "m1", T0)
        val out = applied(RegistryMachine.addChallenger(r1, valueChallenger("m2"), T0 + DAY))
        assertFalse(RegistryFiles.commit(store, out))
        assertEquals("not json", store.files["AIMI/model_registry.json"]!!.decodeToString())
        assertTrue("AIMI/m1.aimi" in store.files)
    }

    @Test
    fun orphan_files_of_a_folder_that_cannot_be_listed_give_null() {
        val store = InMemoryModelFileStore()
        val r = add(aimi(), "m1", T0)
        assertEquals(emptyList(), RegistryFiles.orphanFiles(store, r))
        store.failList = true
        assertNull(RegistryFiles.orphanFiles(store, r))
    }

    @Test
    fun read_verified_gives_null_when_the_file_cannot_be_read() {
        val store = InMemoryModelFileStore()
        val entry = add(aimi(), "m1", T0).byId("m1")!!
        store.files["AIMI/m1.aimi"] = bytesOf("m1")
        store.failReads = true
        assertNull(RegistryFiles.readVerified(store, entry))
    }

    @Test
    fun registry_of_another_host_in_the_folder_gives_null() {
        val store = InMemoryModelFileStore()
        val smbText = ModelRegistryJson.encode(ModelRegistry.empty(HostModelKind.HOST_OPENAPS_SMB)!!)
        store.files["AIMI/model_registry.json"] = smbText.encodeToByteArray()
        assertNull(RegistryFiles.load(store, host))
    }

    @Test
    fun commit_writes_the_registry_then_deletes_the_files() {
        val store = InMemoryModelFileStore()
        store.files["AIMI/m1.aimi"] = bytesOf("m1")
        store.files["AIMI/m2.aimi"] = bytesOf("m2")
        val r1 = add(aimi(), "m1", T0)
        assertTrue(RegistryFiles.commit(store, RegistryOutcome.Applied(r1)))
        val out = applied(RegistryMachine.addChallenger(r1, valueChallenger("m2"), T0 + DAY))
        assertTrue(RegistryFiles.commit(store, out))
        assertFalse("AIMI/m1.aimi" in store.files)
        assertTrue("AIMI/m2.aimi" in store.files)
        assertEquals(out.registry, RegistryFiles.load(store, host))
    }

    @Test
    fun failed_registry_write_deletes_nothing() {
        val store = InMemoryModelFileStore()
        store.files["AIMI/m1.aimi"] = bytesOf("m1")
        val r1 = add(aimi(), "m1", T0)
        val out = applied(RegistryMachine.addChallenger(r1, valueChallenger("m2"), T0 + DAY))
        store.failWrites = true
        assertFalse(RegistryFiles.commit(store, out))
        assertTrue("AIMI/m1.aimi" in store.files)
    }

    @Test
    fun read_verified_gives_the_bytes_only_when_they_match() {
        val store = InMemoryModelFileStore()
        val r = add(aimi(), "m1", T0)
        val entry = r.byId("m1")!!
        assertNull(RegistryFiles.readVerified(store, entry))
        store.files["AIMI/m1.aimi"] = bytesOf("m1")
        assertContentEquals(bytesOf("m1"), RegistryFiles.readVerified(store, entry))
        store.files["AIMI/m1.aimi"] = bytesOf("other")
        assertNull(RegistryFiles.readVerified(store, entry))
    }

    @Test
    fun orphan_files_are_listed() {
        val store = InMemoryModelFileStore()
        val r = add(aimi(), "m1", T0)
        store.files["AIMI/m1.aimi"] = bytesOf("m1")
        store.files["AIMI/lost.aimi"] = bytesOf("lost")
        store.files["AIMI/model_registry.json"] = ModelRegistryJson.encode(r).encodeToByteArray()
        assertEquals(listOf("lost.aimi"), RegistryFiles.orphanFiles(store, r))
    }

    @Test
    fun file_left_by_a_failed_delete_is_listed() {
        val store = InMemoryModelFileStore()
        val r1 = add(aimi(), "m1", T0)
        val r2 = applied(RegistryMachine.addChallenger(r1, valueChallenger("m2"), T0 + DAY)).registry
        store.files["AIMI/m1.aimi"] = bytesOf("m1")
        store.files["AIMI/m2.aimi"] = bytesOf("m2")
        assertEquals(listOf("m1.aimi"), RegistryFiles.orphanFiles(store, r2))
    }
}
