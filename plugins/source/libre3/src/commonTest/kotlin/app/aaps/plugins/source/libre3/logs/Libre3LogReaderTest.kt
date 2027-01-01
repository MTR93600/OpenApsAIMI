package app.aaps.plugins.source.libre3.logs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the sensor log screen shows, and what it must not lose. */
class Libre3LogReaderTest {

    @Test
    fun `keeps only the lines of the Libre 3 driver`() {
        val lines = listOf(
            "10:00:00.001 [main] I/BGSOURCE: something from another source",
            "10:00:00.002 [main] I/LIBRE3: LIBRE3_SESSION: [***BCD] streaming",
            "10:00:00.003 [main] D/LoopPlugin: something else",
            "10:00:00.004 [main] I/LIBRE3_OTHER: a name that only starts the same",
        )

        assertEquals(listOf("10:00:00.002 [main] I/LIBRE3: LIBRE3_SESSION: [***BCD] streaming"), Libre3LogReader.keep(lines, 100))
    }

    @Test
    fun `a stack trace stays with the line it belongs to`() {
        val lines = listOf(
            "10:00:00.001 [main] E/LIBRE3: LIBRE3_ERROR: [***BCD] saving values failed",
            "java.io.IOException: disk full",
            "\tat app.aaps.plugins.source.libre3.Libre3Manager.storeReadings(Libre3Manager.kt:120)",
            "10:00:00.002 [main] E/OtherPlugin: not ours",
            "java.lang.IllegalStateException: not ours either",
        )

        val kept = Libre3LogReader.keep(lines, 100)

        assertEquals(3, kept.size)
        assertEquals("java.io.IOException: disk full", kept[1])
        assertFalse("java.lang.IllegalStateException: not ours either" in kept, "$kept")
    }

    @Test
    fun `when there are too many lines the newest are kept`() {
        val lines = (1..10).map { "10:00:00.00$it [main] I/LIBRE3: line $it" }

        val kept = Libre3LogReader.keep(lines, 3)

        assertEquals(3, kept.size)
        assertTrue(kept.first().endsWith("line 8"), kept.first())
        assertTrue(kept.last().endsWith("line 10"), kept.last())
    }
}
