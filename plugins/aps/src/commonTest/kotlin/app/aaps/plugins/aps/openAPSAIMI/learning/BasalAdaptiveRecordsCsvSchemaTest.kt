package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What the header check does to a corpus that is already on disk.
 *
 * The corpus is the only copy of months of training rows, it has no retention rule, and the header
 * check runs on every loop tick. The rule these tests hold: the header may be rewritten, the rows
 * may never be lost - and a read that fails must not look like an empty file.
 */
class BasalAdaptiveRecordsCsvSchemaTest {

    /** A header from before the applied-multiplier columns, with two rows under it. */
    private val oldHeader =
        "timestamp,bg,eventualBg,basal,target,accel,duraMin,duraAvg,iob,t3cAgg,basalScale"
    private val rowOne = "1000,120,130,0.6,100,0.1,30,25,1.2,1.0,1.0"
    private val rowTwo = "2000,118,125,0.6,100,0.0,35,30,1.1,1.0,0.98"
    private val oldFile = "$oldHeader\n$rowOne\n$rowTwo\n"

    private fun storageWith(content: String): InMemoryAimiStorage =
        InMemoryAimiStorage().also { it.writeText(it.file(BasalAdaptiveRecordsCsv.FILE_NAME), content) }

    private fun contentOf(storage: AimiStorage): String =
        storage.readLines(storage.file(BasalAdaptiveRecordsCsv.FILE_NAME)).joinToString("\n")

    @Test
    fun anOldHeaderIsBroughtUpToDateAndEveryRowSurvives() {
        val storage = storageWith(oldFile)
        val appended = BasalAdaptiveRecordsCsv(storage).append("3000,115,120,0.6,100,0.0,40,35,1.0,1.0,0.96\n")

        assertTrue(appended)
        val lines = storage.readLines(storage.file(BasalAdaptiveRecordsCsv.FILE_NAME))
        assertTrue(lines[0].endsWith("appliedBasalMultiplier,hMult,nMult,nSource,govTag"), lines[0])
        assertEquals(rowOne, lines[1])
        assertEquals(rowTwo, lines[2])
        assertEquals(4, lines.size, lines.toString())
        // The scratch sibling is swapped in by a rename, so nothing is left beside the corpus.
        assertFalse(storage.exists(storage.file(BasalAdaptiveRecordsCsv.TMP_FILE_NAME)))
    }

    @Test
    fun aSecondTickDoesNotReadTheWholeFileAgain() {
        val storage = storageWith(oldFile)
        val csv = BasalAdaptiveRecordsCsv(storage)
        csv.append("3000,115,120,0.6,100,0.0,40,35,1.0,1.0,0.96\n")
        val readsAfterTheRewrite = storage.wholeFileReads
        csv.append("4000,113,118,0.6,100,0.0,45,40,0.9,1.0,0.95\n")

        // The header now matches, so the tick must stop at the first line. A whole-file read on every
        // tick is what the separate `readFirstLine` exists to avoid.
        assertEquals(readsAfterTheRewrite, storage.wholeFileReads)
    }

    @Test
    fun aFailedReadLeavesTheCorpusAloneInsteadOfReplacingItWithAHeader() {
        val storage = storageWith(oldFile)
        val blind = object : AimiStorage by storage {
            // What the real storage does when the read throws: an empty list, not an error.
            override fun readLines(path: AimiPath): List<String> = emptyList()
        }

        val appended = BasalAdaptiveRecordsCsv(blind).append("3000,115,120,0.6,100,0.0,40,35,1.0,1.0,0.96\n")

        assertTrue(appended, "the row must still be written")
        val lines = storage.readLines(storage.file(BasalAdaptiveRecordsCsv.FILE_NAME))
        // The header could not be rewritten, so it is still the old one - and both rows are still here.
        assertEquals(oldHeader, lines[0])
        assertEquals(rowOne, lines[1])
        assertEquals(rowTwo, lines[2])
    }

    @Test
    fun anUnreadableFirstLineOnANonEmptyFileLeavesTheCorpusAlone() {
        val storage = storageWith(oldFile)
        val blind = object : AimiStorage by storage {
            override fun readFirstLine(path: AimiPath): String? = null
        }

        BasalAdaptiveRecordsCsv(blind).append("3000,115,120,0.6,100,0.0,40,35,1.0,1.0,0.96\n")

        val content = contentOf(storage)
        assertTrue(content.contains(rowOne), content)
        assertTrue(content.contains(rowTwo), content)
    }

    @Test
    fun anExistingButEmptyFileGetsTheHeader() {
        val storage = storageWith("")

        BasalAdaptiveRecordsCsv(storage).append("3000,115,120,0.6,100,0.0,40,35,1.0,1.0,0.96\n")

        val lines = storage.readLines(storage.file(BasalAdaptiveRecordsCsv.FILE_NAME))
        assertTrue(lines[0].startsWith("timestamp,bg,eventualBg"), lines[0])
        assertTrue(lines[0].endsWith("appliedBasalMultiplier,hMult,nMult,nSource,govTag"), lines[0])
    }

    @Test
    fun aMissingFileGetsTheHeaderAndTheRow() {
        val storage = InMemoryAimiStorage()

        BasalAdaptiveRecordsCsv(storage).append("3000,115,120,0.6,100,0.0,40,35,1.0,1.0,0.96\n")

        val lines = storage.readLines(storage.file(BasalAdaptiveRecordsCsv.FILE_NAME))
        assertEquals(2, lines.size, lines.toString())
        assertTrue(lines[0].endsWith("appliedBasalMultiplier,hMult,nMult,nSource,govTag"), lines[0])
    }
}
