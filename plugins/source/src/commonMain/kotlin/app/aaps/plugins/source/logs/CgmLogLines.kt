package app.aaps.plugins.source.logs

/**
 * Which lines of a driver log to keep.
 *
 * The same rule as the Android log screen: a line belongs to a driver when the logger name between
 * the level and the colon is one of [loggerNames]. A stack trace has no prefix of its own, so it
 * stays with the line it follows.
 */
object CgmLogLines {

    private val LINE_START = Regex("""^\d{2}:\d{2}:\d{2}\.\d{3} \[[^]]*] [A-Z]/([^:]+): """)

    fun keep(lines: List<String>, loggerNames: Set<String>, maxLines: Int): List<String> {
        val kept = ArrayList<String>()
        var carrying = false
        for (line in lines) {
            val match = LINE_START.find(line)
            if (match != null) {
                carrying = match.groupValues[1] in loggerNames
                if (carrying) kept.add(line)
            } else if (carrying && line.isNotBlank()) {
                kept.add(line)
            }
        }
        return if (kept.size > maxLines) kept.subList(kept.size - maxLines, kept.size).toList() else kept
    }
}
