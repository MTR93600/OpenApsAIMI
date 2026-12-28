package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.plugins.aps.openAPSAIMI.ml.SmbRefinementFeatureSchema
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage

/**
 * The file `basal_adaptive_records.csv`: the rows the basal models are trained from. This is the
 * shell side. The tick builds a row with [BasalNeuralLearner.updateLearning] and gives it back as a
 * record; the shell appends it here.
 */
internal class BasalAdaptiveRecordsCsv(private val storage: AimiStorage) {

    /**
     * CSV header: legacy columns, then the physio-context columns (mirror of the SMB schema), then the
     * causal columns of [BasalCsvSchema]. New columns are always appended at the end so an old row
     * stays readable: the parser matches by name, and a name it cannot find is "unknown", not zero.
     */
    private val header: String =
        "timestamp,bg,eventualBg,basal,target,accel,duraMin,duraAvg,iob,t3cAgg,basalScale," +
            (SmbRefinementFeatureSchema.latentFeatureNames +
                SmbRefinementFeatureSchema.modeFeatureNames +
                SmbRefinementFeatureSchema.causalFeatureNames +
                BasalCsvSchema.causalColumns).joinToString(",") +
            // The scaling decision of the tick. Appended last, after every existing block, so a row
            // written before this change keeps parsing: the parser reads by name and guards on the
            // required block only. `basalScale` is NOT replaced; it still holds the heuristic
            // fallback the trainer anchors on today. See BasalNeuralLearner.recordRow.
            ",appliedBasalMultiplier,hMult,nMult,nSource" +
            // Which decision point wrote the row. There are three, and a tick used to be able to
            // write one row at each with the same tick clock, the earlier ones carrying a basal the
            // pump never ran. Only the last row of a tick survives now, and this column says where
            // it came from, so the question can be checked in the data instead of in the code.
            ",govTag"

    /**
     * Appends one row, after the header was brought up to date.
     *
     * @param row the row with its line break
     * @return false when the storage refused the row
     */
    fun append(row: String): Boolean {
        val file = storage.file(FILE_NAME)
        // The row is appended even when the header could not be brought up to date. A stale header
        // only hides the newest columns from the parser, which reads by name; dropping the row would
        // lose a training sample for good. The next tick tries the header again.
        ensureCsvSchema(file)
        return storage.appendText(file, row)
    }

    /**
     * Ensure the CSV header is the current one. Fresh file → write it. Existing file with an older
     * header → replace the header line. Old data rows keep their own width; the parser reads by
     * column name, so a column they do not have is read as absent (schema versioning + backfill).
     *
     * **A read that fails must never look like an empty file.** [AimiStorage.readLines] answers an
     * empty list when the file is unreadable, and [AimiStorage.readFirstLine] answers `null` both for
     * an empty file and for an unreadable one. The code here used to write the header alone in both
     * cases, so one failed read replaced a whole training history with a single line, silently. The
     * file size tells the two apart, and when it cannot, this leaves the file exactly as it is.
     *
     * The rewrite goes through [AimiStorage.rewriteLines], not [AimiStorage.writeText]: the new
     * content is built in a scratch sibling and swapped in with a rename, so a crash or a flat
     * battery during the rewrite leaves the corpus untouched. `writeText` truncates first.
     *
     * Known limit: the rows are still held as a `List<String>` while they are rewritten, so the peak
     * memory is about twice the file size. This file gains a row every loop tick and has no retention
     * rule, so that cost grows for ever. Removing it needs a line *sequence* from the storage layer -
     * `AimiStreamingLines` walks a file with bounded memory but calls back rather than yielding, and
     * a sequence built on it would leak the open file if the consumer stopped early. That is a change
     * of its own.
     *
     * @return `true` when the header on disk is the current one afterwards.
     */
    private fun ensureCsvSchema(file: AimiPath): Boolean {
        if (!storage.exists(file)) return storage.writeText(file, header + "\n")
        val firstLine = storage.readFirstLine(file)
        if (firstLine == header) return true
        if (firstLine == null) {
            // Empty file, or a read that failed. Only the size separates them.
            return if (storage.sizeBytes(file) == 0L) storage.writeText(file, header + "\n") else false
        }
        val lines = storage.readLines(file).toMutableList()
        // `readFirstLine` just proved there is a line to read, so an empty list here is a failed
        // read, not an empty file. The rows are still on disk: leave them there.
        if (lines.isEmpty()) return false
        lines[0] = header
        return storage.rewriteLines(file, storage.file(TMP_FILE_NAME), lines.asSequence())
    }

    internal companion object {

        const val FILE_NAME = "basal_adaptive_records.csv"

        /**
         * The scratch sibling the header rewrite is built in. The name follows the one the Autodrive
         * backfiller already uses (`autodrive_dataset_tmp.csv`), because a temporary file in the AIMI
         * directory is not private: the backup manager walks that directory and decides what to keep
         * from the file name.
         */
        const val TMP_FILE_NAME = "basal_adaptive_records_tmp.csv"
    }
}
