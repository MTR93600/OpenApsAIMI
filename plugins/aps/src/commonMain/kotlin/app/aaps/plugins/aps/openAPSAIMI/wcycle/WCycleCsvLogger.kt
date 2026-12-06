package app.aaps.plugins.aps.openAPSAIMI.wcycle

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage

/**
 * The cycle log, `oapsaimi_wcycle.csv`. The tick builds a row with [row] and gives it back as a
 * record (`AimiTickRecords.cycleRow`). The shell appends it with [appendRow].
 */
class WCycleCsvLogger(
    private val storage: AimiStorage,
    private val log: AAPSLogger? = null
) {

    private val file: AimiPath by lazy { storage.file("oapsaimi_wcycle.csv") }

    /**
     * Appends one row, as [row] built it, to the log. A new file gets the header first, in the same
     * write. This is the shell side: the shell calls it for each record of the tick.
     *
     * @return false when the row could not be written
     */
    fun appendRow(row: String): Boolean {
        val headerNeeded = !storage.exists(file)

        if (!storage.createDirectories(storage.directory())) {
            log?.warn(LTag.AIMI, "WCycleCsvLogger: cannot create directory for ${storage.displayPath(file)}")
            return false
        }
        val ok = storage.appendText(file, if (headerNeeded) HEADER + row else row)
        if (!ok) log?.warn(LTag.AIMI, "WCycleCsvLogger: write failed at ${storage.displayPath(file)}")
        return ok
    }

    companion object {

        private val KEYS = listOf(
            "ts","trackingMode","cycleDay","phase","contraceptive","thyroid","verneuil",
            "bg","delta5","iob","tdd24h","isfProfile","dynIsf",
            "basalBase","smbBase","basalLearn","smbLearn",
            "basalApplied","smbApplied",
            "needBasalScale","needSmbScale",   // ← colonnes utiles pour l'apprentissage offline
            "applied","reason"
        )

        private val HEADER = KEYS.joinToString(",") + "\n"

        /**
         * The row of the log for [values], with its line break. It writes nothing and reads no
         * clock: the caller gives the time of the row in "ts". A column with no value stays empty.
         */
        fun row(values: Map<String, Any?>): String = KEYS.joinToString(",") { (values[it] ?: "").toString() } + "\n"
    }
}
