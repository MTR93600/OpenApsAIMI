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
            ",appliedBasalMultiplier,hMult,nMult,nSource"

    /**
     * Appends one row, after the header was brought up to date.
     *
     * @param row the row with its line break
     * @return false when the storage refused the row
     */
    fun append(row: String): Boolean {
        val file = storage.file(FILE_NAME)
        ensureCsvSchema(file)
        return storage.appendText(file, row)
    }

    /**
     * Ensure the CSV header is the current one. Fresh file → write it. Existing file with an older
     * header → replace the header line in place. Old data rows keep their own width; the parser reads
     * by column name, so a column they do not have is read as absent (schema versioning + backfill).
     */
    private fun ensureCsvSchema(file: AimiPath) {
        if (!storage.exists(file)) {
            storage.writeText(file, header + "\n")
            return
        }
        val firstLine = storage.readFirstLine(file) ?: ""
        if (firstLine != header) {
            val lines = storage.readLines(file).toMutableList()
            if (lines.isEmpty()) {
                storage.writeText(file, header + "\n")
            } else {
                lines[0] = header
                storage.writeText(file, lines.joinToString("\n") + "\n")
            }
        }
    }

    private companion object {

        const val FILE_NAME = "basal_adaptive_records.csv"
    }
}
