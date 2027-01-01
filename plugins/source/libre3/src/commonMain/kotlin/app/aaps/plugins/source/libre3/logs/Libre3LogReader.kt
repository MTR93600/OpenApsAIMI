package app.aaps.plugins.source.libre3.logs

import app.aaps.plugins.source.libre3.Libre3LogMarkers
import app.aaps.plugins.source.libre3.ports.Libre3AppLog

/**
 * Reads the Libre 3 lines back out of the AAPS log file.
 *
 * AAPS writes one log file for the whole app ([Libre3AppLog]). A Libre 3
 * line looks like `10:23:45.123 [main] I/LIBRE3: LIBRE3_SESSION: [***BCD] …`. The logger name is the
 * one between the level and the colon. The driver writes all its lines with `Libre3Log`, under the
 * logger [Libre3LogMarkers.TAG], so that name is what this class keeps.
 *
 * Two rules shape this class:
 *
 * - The file can be five megabytes. It is never read whole. Only the last [TAIL_BYTES] are read,
 *   and only the last [MAX_LINES] kept lines are given back, so the screen stays cheap to open.
 * - A failure line written with a cause has its stack trace on the lines that follow, and those
 *   lines have no prefix of their own. They are kept with the line they belong to.
 *
 * Written after `DriverLogReader` of the Dexcom G7 driver in nightscout/AndroidAPS (branch `dexcom`).
 */
object Libre3LogReader {

    /** How much of the end of the file to read. */
    const val TAIL_BYTES = 512L * 1024L

    /** How many lines to keep, newest last. */
    const val MAX_LINES = 1000

    private val LINE_START = Regex("""^\d{2}:\d{2}:\d{2}\.\d{3} \[[^]]*] [A-Z]/([^:]+): """)

    /** The kept lines, oldest first. An empty list when there is no log yet. */
    fun read(log: Libre3AppLog): List<String> = keep(log.lastLines(TAIL_BYTES), MAX_LINES)

    /**
     * Keeps the Libre 3 lines, and the lines that carry on from them.
     *
     * @param maxLines how many lines to give back at most, counted from the end.
     */
    fun keep(lines: List<String>, maxLines: Int): List<String> {
        val kept = ArrayList<String>()
        var carrying = false
        for (line in lines) {
            val match = LINE_START.find(line)
            if (match != null) {
                carrying = match.groupValues[1] == Libre3LogMarkers.TAG
                if (carrying) kept.add(line)
            } else if (carrying && line.isNotBlank()) {
                kept.add(line)
            }
        }
        return if (kept.size > maxLines) kept.subList(kept.size - maxLines, kept.size).toList() else kept
    }
}
