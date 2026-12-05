// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

import app.aaps.plugins.aimilearning.registry.StoreRead
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Android store on a real folder of the host (a temporary folder, removed after each test). */
class JavaModelFileOpsTest {

    private val anchor: File = Files.createTempDirectory("aimi-ml-store").toFile()
    private val store = RootedModelFileStore(anchor = anchor.absolutePath, fs = JavaModelFileOps)

    @AfterTest
    fun cleanUp() {
        anchor.deleteRecursively()
    }

    @Test
    fun writeReplacesTheFileAndLeavesNoTemporaryFile() {
        assertTrue(store.writeAtomically("AIMI/model_registry.json", "one".encodeToByteArray()))
        assertTrue(store.writeAtomically("AIMI/model_registry.json", "two".encodeToByteArray()))
        val found = assertIs<StoreRead.Found<ByteArray>>(store.read("AIMI/model_registry.json"))
        assertContentEquals("two".encodeToByteArray(), found.value)
        val names = assertIs<StoreRead.Found<List<String>>>(store.list("AIMI")).value
        assertEquals(listOf("model_registry.json"), names)
        assertTrue(File(anchor, "AAPS/ml/aimi/AIMI/model_registry.json").isFile)
    }

    @Test
    fun missingIsMissingAndAnAnchorThatIsGoneIsAFailure() {
        assertEquals(StoreRead.Missing, store.read("AIMI/model_registry.json"))
        assertEquals(StoreRead.Missing, store.list("AIMI"))
        val gone = RootedModelFileStore(anchor = File(anchor, "not-there").absolutePath, fs = JavaModelFileOps)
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

    @Test
    fun manyWritesLeaveOnlyTheTargetFile() {
        repeat(20) { i -> assertTrue(store.writeAtomically("AIMI/model_registry.json", "v$i".encodeToByteArray())) }
        assertEquals(listOf("model_registry.json"), File(anchor, "AAPS/ml/aimi/AIMI").list()!!.toList())
        val found = assertIs<StoreRead.Found<ByteArray>>(store.read("AIMI/model_registry.json"))
        assertContentEquals("v19".encodeToByteArray(), found.value)
    }

    @Test
    fun folderRuleKeepsDocumentsWhenThisInstallCanUseIt() {
        val choice = MlModelFolderRule.choose(documents = "/docs", appExternal = "/app", usable = { true })
        assertEquals(MlModelLocation("/docs", "AAPS/ml/aimi"), choice.location)
        assertNull(choice.reason)
    }

    @Test
    fun folderRuleFallsBackToTheAppFolder() {
        val seen = mutableListOf<String>()
        val choice = MlModelFolderRule.choose(documents = "/docs", appExternal = "/app", usable = { seen += it; false })
        assertEquals(listOf("/docs/AAPS/ml/aimi"), seen)
        assertEquals(MlModelLocation("/app", "ml/aimi", isFallback = true), choice.location)
        assertEquals("/app/ml/aimi", choice.location.shownPath)
        assertNotNull(choice.reason)
        // A probe that throws is "not usable", never a crash.
        val thrown = MlModelFolderRule.choose(documents = "/docs", appExternal = "/app", usable = { error("storage gone") })
        assertEquals(MlModelLocation("/app", "ml/aimi", isFallback = true), thrown.location)
    }

    @Test
    fun folderRuleWithNoAppFolderKeepsDocumentsAndSaysWhy() {
        val choice = MlModelFolderRule.choose(documents = "/docs", appExternal = null, usable = { false })
        assertEquals(MlModelLocation("/docs", "AAPS/ml/aimi"), choice.location)
        assertNotNull(choice.reason)
        val none = MlModelFolderRule.choose(documents = null, appExternal = "/app", usable = { true })
        assertEquals(MlModelLocation("/app", "ml/aimi", isFallback = true), none.location)
    }

    @Test
    fun aRealFolderOfThisProcessIsUsable() {
        assertTrue(MlModelFolderRule.isUsableJavaFolder(File(anchor, "AAPS/ml/aimi").absolutePath))
        assertTrue(File(anchor, "AAPS/ml/aimi").isDirectory)
        // A file where the folder should be cannot be used.
        val blocked = File(anchor, "blocked").apply { writeText("x") }
        assertFalse(MlModelFolderRule.isUsableJavaFolder(File(blocked, "ml/aimi").absolutePath))
    }
}
