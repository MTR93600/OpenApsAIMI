package app.aaps.plugins.ml.training

import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.StoreRead
import app.aaps.plugins.aimilearning.training.TrainingOutcome
import app.aaps.plugins.aimilearning.training.TrainingOutcomeKind
import app.aaps.plugins.ml.MlTrainingHistoryImpl
import app.aaps.plugins.ml.serving.MlModelFolder
import app.aaps.plugins.ml.serving.MlModelLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrainingRunJournalTest {

    private class Store : ModelFileStore {

        val files = mutableMapOf<String, ByteArray>()
        var failReads = false

        override fun read(path: String): StoreRead<ByteArray> =
            if (failReads) StoreRead.Failed("test") else files[path]?.let { StoreRead.Found(it.copyOf()) } ?: StoreRead.Missing

        override fun writeAtomically(path: String, bytes: ByteArray): Boolean {
            files[path] = bytes.copyOf()
            return true
        }

        override fun list(dir: String): StoreRead<List<String>> = StoreRead.Missing
        override fun delete(path: String): Boolean = files.remove(path) != null
    }

    private val host = HostModelKind.HOST_AIMI

    @Test
    fun runsAreAppended_andReadBackPerHost() {
        val store = Store()
        assertTrue(TrainingRunJournal.append(store, host, TrainingOutcome(1_000L, TrainingOutcomeKind.MODEL_ADDED, modelId = "m1", corpusRows = 900)))
        assertTrue(TrainingRunJournal.append(store, host, TrainingOutcome(2_000L, TrainingOutcomeKind.INTERNAL_ERROR, failureCode = "X", detail = "boom")))
        val runs = TrainingRunJournal.read(store, host)
        assertEquals(2, runs.size)
        assertTrue(runs[0].success)
        assertEquals("m1", runs[0].modelId)
        assertEquals(900, runs[0].corpusRows)
        assertFalse(runs[1].success)
        assertEquals("X", runs[1].failureCode)
        assertNull(runs[1].modelId)
        assertTrue(TrainingRunJournal.read(store, HostModelKind.HOST_OPENAPS_SMB).isEmpty())
    }

    @Test
    fun onlyTheNewestRunsAreKept() {
        val store = Store()
        repeat(TrainingRunJournal.MAX_RUNS + 3) { TrainingRunJournal.append(store, host, TrainingOutcome(it.toLong(), TrainingOutcomeKind.MODEL_ADDED)) }
        val runs = TrainingRunJournal.read(store, host)
        assertEquals(TrainingRunJournal.MAX_RUNS, runs.size)
        assertEquals(3L, runs.first().atMs)
    }

    @Test
    fun aStoreThatCannotBeReadIsNotOverwritten() {
        val store = Store()
        TrainingRunJournal.append(store, host, TrainingOutcome(1L, TrainingOutcomeKind.MODEL_ADDED))
        store.failReads = true
        assertFalse(TrainingRunJournal.append(store, host, TrainingOutcome(2L, TrainingOutcomeKind.MODEL_ADDED)))
        store.failReads = false
        assertEquals(1, TrainingRunJournal.read(store, host).size)
    }

    @Test
    fun history_readsRunsOfBothHosts_andIsEmptyWithoutFiles() {
        val store = Store()
        val history = MlTrainingHistoryImpl(object : MlModelFolder { override fun location(): MlModelLocation = error("not used") })
        assertTrue(history.readFrom(store).runs.isEmpty())
        TrainingRunJournal.append(store, HostModelKind.HOST_OPENAPS_SMB, TrainingOutcome(5L, TrainingOutcomeKind.MODEL_ADDED))
        TrainingRunJournal.append(store, host, TrainingOutcome(3L, TrainingOutcomeKind.MODEL_ADDED))
        val read = history.readFrom(store)
        assertEquals(listOf(3L, 5L), read.runs.map { it.atMs })
        assertEquals(3L, read.runsKnownFromMs)
    }
}
