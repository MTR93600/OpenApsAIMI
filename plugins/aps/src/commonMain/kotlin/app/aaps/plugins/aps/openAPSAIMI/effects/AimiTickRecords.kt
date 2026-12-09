package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.plugins.aps.openAPSAIMI.ISF.SensitivityRatioEstimator
import app.aaps.plugins.aps.openAPSAIMI.advisor.auditor.AuditorJsonlExport
import app.aaps.plugins.aps.openAPSAIMI.autodrive.learning.AutodriveDataLake
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalAdaptiveRecordsCsv
import app.aaps.plugins.aps.openAPSAIMI.learning.BasalLearner
import app.aaps.plugins.aps.openAPSAIMI.ml.AimiTrainingCsvWriter
import app.aaps.plugins.aps.openAPSAIMI.physio.CircadianMealProfileStore
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdCsvLogger
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealthKind
import app.aaps.plugins.aps.openAPSAIMI.report.ReportRecords
import app.aaps.plugins.aps.openAPSAIMI.retention.AimiAppendCap
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleCsvLogger
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleLearner
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * The records the tick gives back for its telemetry and training files, and for the state files of
 * its learners. This is the tick side: pure functions that make a record from a line the tick has
 * built. They write nothing and read no clock. The shell gives each record to [AimiTickRecordWriter.write].
 *
 * In this Kotlin interim the payload of every stream is the text of the line, as the tick built it
 * (and the header line for the two training files). So the bytes in the file are the same as when
 * the tick wrote the line itself. A later step must change the payload to the values of the line and
 * move the building of the text to the shell.
 */
internal object AimiTickRecords {

    /** The decision line of the tick, for `AIMI_Decisions.jsonl`. */
    const val DECISION_LINE = "AimiDecisionLine"

    /** One row of the SMB training corpus, `oapsaimiML2_records.csv`. */
    const val SMB_TRAINING_ROW = "SmbTrainingRow"

    /** One row of the SMB record file, `oapsaimi2_records.csv`. */
    const val SMB_RECORD_ROW = "SmbRecordRow"

    /** One row of the PK/PD log, `oapsaimi_pkpd_records.csv`. */
    const val PKPD_ROW = "PkPdRow"

    /** One row of the basal learning records, `basal_adaptive_records.csv`. */
    const val BASAL_ADAPTIVE_ROW = "BasalAdaptiveRow"

    /** One row of the Autodrive dataset, `autodrive_dataset.csv`. */
    const val AUTODRIVE_ROW = "AutodriveRow"

    /** One row of the cycle log, `oapsaimi_wcycle.csv`. */
    const val CYCLE_ROW = "CycleRow"

    /** The state of the basal learner: the whole new content of `aimi_basal_learner.json`. */
    const val BASAL_LEARNER_STATE = "BasalLearnerState"

    /** The state of the cycle learner: the whole new content of `oapsaimi_wcycle_learned.json`. */
    const val CYCLE_LEARNER_STATE = "CycleLearnerState"

    /** The learned meal hours: the whole new content of `circadian_meal_profile.json`. */
    const val CIRCADIAN_MEAL_PROFILE_STATE = "CircadianMealProfileState"

    /** The state of the sensitivity ratio estimator: the whole new content of `sensitivity_ratio_state.json`. */
    const val SENSITIVITY_RATIO_STATE = "SensitivityRatioState"

    /**
     * The streams that hold the state of a learner. The learner has already changed its state in
     * memory when the tick gives such a record. The shell writes it before it gives the decision of
     * the tick to the loop, as the tick did when it wrote the file itself, see
     * [AimiTickEffectApplier.applyBeforeResult]. So the file is there before the next tick, also for
     * an engine that starts again and loads it.
     */
    val STATE_STREAMS: Set<String> = setOf(BASAL_LEARNER_STATE, CYCLE_LEARNER_STATE, CIRCADIAN_MEAL_PROFILE_STATE, SENSITIVITY_RATIO_STATE)

    const val LINE = "line"
    const val HEADER = "header"

    /** Fields of [CYCLE_ROW] only: the time and the time zone of the tick, and whether a failed write is counted. */
    const val TICK_TIME = "t"
    const val TICK_ZONE = "zone"
    const val COUNT_FAILURE = "countFailure"

    const val DECISIONS_FILE = "AIMI_Decisions.jsonl"
    const val SMB_TRAINING_FILE = "oapsaimiML2_records.csv"
    const val SMB_RECORD_FILE = "oapsaimi2_records.csv"

    /** @param jsonLine the line, without its line break */
    fun decisionLine(jsonLine: String): AimiTickEffect.Record = line(DECISION_LINE, jsonLine)

    /**
     * @param headerRow the header the file must have, with its line break
     * @param valuesRow the row, without its line break
     */
    fun smbTrainingRow(headerRow: String, valuesRow: String): AimiTickEffect.Record = row(SMB_TRAINING_ROW, headerRow, valuesRow)

    /** See [smbTrainingRow]. */
    fun smbRecordRow(headerRow: String, valuesRow: String): AimiTickEffect.Record = row(SMB_RECORD_ROW, headerRow, valuesRow)

    /** @param line the row, without its line break, see [PkPdCsvLogger.line] */
    fun pkpdRow(line: String): AimiTickEffect.Record = line(PKPD_ROW, line)

    /** @param row the row, with its line break, as `BasalNeuralLearner.updateLearning` gives it */
    fun basalAdaptiveRow(row: String): AimiTickEffect.Record = line(BASAL_ADAPTIVE_ROW, row)

    /** @param row the row, with its line break, see [AutodriveDataLake.rowFor] */
    fun autodriveRow(row: String): AimiTickEffect.Record = line(AUTODRIVE_ROW, row)

    /** @param state the whole new content of the state file, as `BasalLearner.process` gives it */
    fun basalLearnerState(state: String): AimiTickEffect.Record = line(BASAL_LEARNER_STATE, state)

    /** @param state the whole new content of the state file, as `WCycleLearner.update` gives it */
    fun cycleLearnerState(state: String): AimiTickEffect.Record = line(CYCLE_LEARNER_STATE, state)

    /** @param state the whole new content of the profile file, as `CircadianMealProfileStore.observeMealWindow` gives it */
    fun circadianMealProfileState(state: String): AimiTickEffect.Record = line(CIRCADIAN_MEAL_PROFILE_STATE, state)

    /** @param state the whole new content of the state file, as `SensitivityRatioEstimator.takeStateToSave` gives it */
    fun sensitivityRatioState(state: String): AimiTickEffect.Record = line(SENSITIVITY_RATIO_STATE, state)

    /**
     * @param row the row, with its line break, see [WCycleCsvLogger.row]
     * @param tickMs the time of the tick
     * @param zoneId the id of the time zone of the tick
     * @param countFailure true for the first row of a tick: when the shell cannot write it, the shell
     * counts one `WCYCLE_CSV_FAIL` in the report journal, with [tickMs] and [zoneId]. False for the
     * other rows of the tick, so that a tick is counted once at most.
     */
    fun cycleRow(row: String, tickMs: Long, zoneId: String, countFailure: Boolean): AimiTickEffect.Record =
        AimiTickEffect.Record(CYCLE_ROW, buildJsonObject { put(LINE, row); put(TICK_TIME, tickMs); put(TICK_ZONE, zoneId); put(COUNT_FAILURE, countFailure) })

    /**
     * The count for the report journal when the shell could not write the [CYCLE_ROW] record with
     * this [payload], or null when this row is not counted. Shell side.
     */
    fun cycleRowFailure(payload: JsonObject): AimiTickEffect.Record? {
        if (!payload.getValue(COUNT_FAILURE).jsonPrimitive.boolean) return null
        return ReportRecords.health(
            ReportHealthKind.WCYCLE_CSV_FAIL,
            payload.getValue(TICK_TIME).jsonPrimitive.long,
            payload.getValue(TICK_ZONE).jsonPrimitive.content,
        )
    }

    private fun line(stream: String, text: String) = AimiTickEffect.Record(stream, buildJsonObject { put(LINE, text) })

    private fun row(stream: String, headerRow: String, valuesRow: String) =
        AimiTickEffect.Record(stream, buildJsonObject { put(HEADER, headerRow); put(LINE, valuesRow) })
}

/**
 * The shell side of [AimiTickRecords]: writes the records of a tick into their files, with the same
 * writer code the tick used before. The tick gets no answer: a record that cannot be written is a
 * lost line, never a changed decision. A row of the cycle log that cannot be written is also counted
 * in the report journal, by this class.
 *
 * The state of a learner (`AimiTickRecords.STATE_STREAMS`) replaces the whole state file, with the
 * same call of the storage the learner made before. A state that cannot be written is lost for the
 * file only: the learner goes on from its memory, as it always did.
 *
 * One lock around every write: the live loop and a simulated tick can give records from two
 * threads, and the writers keep state (the headers already checked, the rows that wait for the
 * Autodrive dataset). Before, the lock of the tick did this.
 */
internal class AimiTickRecordWriter(
    private val storage: AimiStorage,
    private val appendCap: AimiAppendCap,
    aapsLogger: AAPSLogger,
    private val autodriveDataLake: AutodriveDataLake,
) {

    private val lock = AapsLock()
    private val trainingCsvWriter = AimiTrainingCsvWriter(storage, aapsLogger)
    private val basalAdaptiveRecords = BasalAdaptiveRecordsCsv(storage)
    private val cycleLog = WCycleCsvLogger(storage)

    /**
     * Writes one record of a tick.
     *
     * @param reportRecord takes a record of the report journal: the count of a row of the cycle log
     * that could not be written. Null drops it.
     * @return false when [stream] is not a stream of [AimiTickRecords]: nothing is written then
     * @throws RuntimeException when a writer throws, or a field of [payload] is missing. The caller reports it.
     */
    fun write(stream: String, payload: JsonObject, reportRecord: ((AimiTickEffect.Record) -> Unit)?): Boolean = lock.withLock {
        fun text(field: String): String = payload.getValue(field).jsonPrimitive.content
        when (stream) {
            AimiTickRecords.DECISION_LINE      ->
                AuditorJsonlExport.appendLine(storage, appendCap, storage.file(AimiTickRecords.DECISIONS_FILE), text(AimiTickRecords.LINE))

            AimiTickRecords.SMB_TRAINING_ROW   -> trainingCsvWriter.appendRowWithFallback(
                primary = storage.file(AimiTickRecords.SMB_TRAINING_FILE),
                fallbackFileName = AimiTickRecords.SMB_TRAINING_FILE,
                headerRow = text(AimiTickRecords.HEADER),
                valuesRow = text(AimiTickRecords.LINE),
            )

            AimiTickRecords.SMB_RECORD_ROW     -> trainingCsvWriter.appendRowWithFallback(
                primary = storage.file(AimiTickRecords.SMB_RECORD_FILE),
                fallbackFileName = AimiTickRecords.SMB_RECORD_FILE,
                headerRow = text(AimiTickRecords.HEADER),
                valuesRow = text(AimiTickRecords.LINE),
            )

            AimiTickRecords.PKPD_ROW           -> PkPdCsvLogger.appendLine(text(AimiTickRecords.LINE))
            AimiTickRecords.BASAL_ADAPTIVE_ROW -> basalAdaptiveRecords.append(text(AimiTickRecords.LINE))
            AimiTickRecords.AUTODRIVE_ROW      -> autodriveDataLake.appendRow(text(AimiTickRecords.LINE))
            AimiTickRecords.CYCLE_ROW          ->
                if (!cycleLog.appendRow(text(AimiTickRecords.LINE))) AimiTickRecords.cycleRowFailure(payload)?.let { reportRecord?.invoke(it) }

            AimiTickRecords.BASAL_LEARNER_STATE -> storage.writeText(storage.file(BasalLearner.STATE_FILE_NAME), text(AimiTickRecords.LINE))
            AimiTickRecords.CIRCADIAN_MEAL_PROFILE_STATE ->
                storage.writeText(storage.file(CircadianMealProfileStore.FILE_NAME), text(AimiTickRecords.LINE))

            AimiTickRecords.SENSITIVITY_RATIO_STATE ->
                storage.writeText(storage.file(SensitivityRatioEstimator.STATE_FILE_NAME), text(AimiTickRecords.LINE))

            AimiTickRecords.CYCLE_LEARNER_STATE -> {
                storage.createDirectories(storage.directory())
                storage.writeText(storage.file(WCycleLearner.STATE_FILE_NAME), text(AimiTickRecords.LINE))
            }

            else                               -> return@withLock false
        }
        true
    }
}
