package app.aaps.plugins.source.libre3.logs

import kotlin.test.Test
import kotlin.test.assertEquals

/** The order of the lines on the sensor log screen. */
class Libre3LogEntriesTest {

    @Test
    fun `the newest line comes first`() {
        val lines = listOf(
            "10:00:00.001 [main] I/LIBRE3: first",
            "10:00:00.002 [main] I/LIBRE3: second",
            "10:00:00.003 [main] I/LIBRE3: third",
        )

        assertEquals(listOf(
            "10:00:00.003 [main] I/LIBRE3: third",
            "10:00:00.002 [main] I/LIBRE3: second",
            "10:00:00.001 [main] I/LIBRE3: first",
        ), Libre3LogEntries.newestFirst(lines).map { it.text })
    }

    @Test
    fun `a stack trace stays under its line when the order is turned`() {
        val lines = listOf(
            "10:00:00.001 [main] E/LIBRE3: LIBRE3_ERROR: failed",
            "java.io.IOException: link closed",
            "\tat app.aaps.Some.place(Some.kt:12)",
            "10:00:00.002 [main] I/LIBRE3: next",
        )

        val entries = Libre3LogEntries.newestFirst(lines)

        assertEquals(2, entries.size)
        assertEquals("10:00:00.002 [main] I/LIBRE3: next", entries[0].text)
        assertEquals(
            "10:00:00.001 [main] E/LIBRE3: LIBRE3_ERROR: failed\n" +
                "java.io.IOException: link closed\n" +
                "\tat app.aaps.Some.place(Some.kt:12)"
        , entries[1].text)
    }

    @Test
    fun `a line without the usual start at the top is kept as its own entry`() {
        // The reader can start in the middle of a stack trace.
        val lines = listOf(
            "\tat app.aaps.Some.place(Some.kt:12)",
            "10:00:00.001 [main] I/LIBRE3: next",
        )

        assertEquals(listOf(
            "10:00:00.001 [main] I/LIBRE3: next",
            "\tat app.aaps.Some.place(Some.kt:12)",
        ), Libre3LogEntries.newestFirst(lines).map { it.text })
    }

    @Test
    fun `the same line two times still gives different keys`() {
        // A lazy list stops the app on two equal keys.
        val line = "10:00:00.001 [main] I/LIBRE3: the same"

        assertEquals(2, (Libre3LogEntries.newestFirst(listOf(line, line)).map { it.key }.toSet()).size)
    }

    @Test
    fun `no lines give no entries`() {
        assertEquals(emptyList(), Libre3LogEntries.newestFirst(emptyList()))
    }
}
