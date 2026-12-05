// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

import app.aaps.plugins.aimilearning.registry.StoreRead
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The iOS store on a real folder of the simulator (a temporary folder, removed after each test). */
@OptIn(ExperimentalForeignApi::class)
class FoundationModelFileOpsTest {

    private val anchor: String = NSTemporaryDirectory().trimEnd('/') + "/aimi-ml-store-" + NSUUID().UUIDString

    init {
        NSFileManager.defaultManager.createDirectoryAtPath(anchor, withIntermediateDirectories = true, attributes = null, error = null)
    }

    private val store = RootedModelFileStore(anchor = anchor, fs = FoundationModelFileOps)

    @AfterTest
    fun cleanUp() {
        NSFileManager.defaultManager.removeItemAtPath(anchor, error = null)
    }

    @Test
    fun writeReplacesTheFileAndReadsItBack() {
        assertTrue(store.writeAtomically("AIMI/model_registry.json", "one".encodeToByteArray()))
        assertTrue(store.writeAtomically("AIMI/model_registry.json", "two".encodeToByteArray()))
        val found = assertIs<StoreRead.Found<ByteArray>>(store.read("AIMI/model_registry.json"))
        assertContentEquals("two".encodeToByteArray(), found.value)
        assertEquals(listOf("model_registry.json"), assertIs<StoreRead.Found<List<String>>>(store.list("AIMI")).value)
    }

    @Test
    fun anEmptyFileIsReadAsEmpty() {
        assertTrue(store.writeAtomically("AIMI/empty.aimi", ByteArray(0)))
        assertEquals(0, assertIs<StoreRead.Found<ByteArray>>(store.read("AIMI/empty.aimi")).value.size)
    }

    @Test
    fun missingIsMissingAndAnAnchorThatIsGoneIsAFailure() {
        assertEquals(StoreRead.Missing, store.read("AIMI/model_registry.json"))
        val gone = RootedModelFileStore(anchor = "$anchor/not-there", fs = FoundationModelFileOps)
        assertIs<StoreRead.Failed>(gone.read("AIMI/model_registry.json"))
    }

    @Test
    fun aFolderIsNotReadAsAFile() {
        assertTrue(store.writeAtomically("AIMI/m1.aimi", byteArrayOf(7)))
        assertIs<StoreRead.Failed>(store.read("AIMI"))
        assertFalse(store.delete("AIMI"))
        assertTrue(store.delete("AIMI/m1.aimi"))
        assertEquals(StoreRead.Missing, store.read("AIMI/m1.aimi"))
    }
}
