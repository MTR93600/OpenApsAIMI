// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MlTrainingLogTest {

    private var stored = ""
    private var clock = 1_000L
    private val log = MlTrainingLog(load = { stored }, save = { stored = it }, now = { clock })

    @Test
    fun entriesComeBackNewestFirst() {
        log.add("AIMI", "first")
        clock = 2_000L
        log.add("OPENAPS_SMB", "second")

        assertEquals(
            listOf(MlTrainingLogEntry(2_000L, "OPENAPS_SMB", "second"), MlTrainingLogEntry(1_000L, "AIMI", "first")),
            log.entries()
        )
    }

    @Test
    fun onlyTheLastEntriesAreKept() {
        repeat(MlTrainingLog.MAX_ENTRIES + 15) { log.add("AIMI", "event $it") }

        val entries = log.entries()
        assertEquals(MlTrainingLog.MAX_ENTRIES, entries.size)
        assertEquals("event ${MlTrainingLog.MAX_ENTRIES + 14}", entries.first().text)
    }

    @Test
    fun lineBreaksTabsAndLongTextsCannotBreakTheStoredList() {
        log.add("AIMI", "a\tb\nc" + "x".repeat(1_000))

        val entry = log.entries().single()
        assertTrue(entry.text.startsWith("a b c"))
        assertEquals(MlTrainingLog.MAX_TEXT, entry.text.length)
    }

    @Test
    fun aBrokenStoredValueGivesNoEntryAndNoError() {
        stored = "not a line\n12\tAIMI\tok"
        assertEquals(listOf(MlTrainingLogEntry(12L, "AIMI", "ok")), log.entries())
        val failing = MlTrainingLog(load = { error("cannot read") }, save = { error("cannot write") }, now = { 0L })
        failing.add("AIMI", "lost")
        assertTrue(failing.entries().isEmpty())
    }
}
