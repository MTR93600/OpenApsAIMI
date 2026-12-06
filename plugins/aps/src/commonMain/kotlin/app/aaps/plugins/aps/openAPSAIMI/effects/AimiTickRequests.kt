package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aps.openAPSAIMI.ml.AimiSmbCorpusMaintenance
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * The work the tick asks the shell to do after it: the start of a training, and the upkeep of the
 * SMB training corpus. This is the tick side: pure functions that make a request. They start
 * nothing, write nothing and read no clock. The shell gives each request to [AimiTickRequestRunner.run].
 */
internal object AimiTickRequests {

    /** Start the training of the SMB model, when it is due. */
    const val TRAIN_SMB_MODEL = "TrainSmbModel"

    /** Start the training of the basal models, when it is due. */
    const val TRAIN_BASAL_MODEL = "TrainBasalModel"

    /** Move the old SMB training corpus aside, one time. */
    const val ARCHIVE_CENSORED_SMB_CORPUS = "ArchiveCensoredSmbCorpus"

    /** Yesterday was a bad day: move its rows out of the SMB training corpus. */
    const val REMOVE_BAD_DAY_FROM_SMB_CORPUS = "RemoveBadDayFromSmbCorpus"

    /** A "delete" note of the user is on: move the rows of its day out of the SMB training corpus. */
    const val SMB_CORPUS_DELETE_NOTE = "SmbCorpusDeleteNote"

    const val MIN_LEARNING_QUALITY = "minLearningQuality"
    const val RELAXED_FILTER = "relaxedFilter"
    const val TICK_TIME = "t"
    const val ZONE = "zone"
    const val NOTE_TIME = "noteTime"
    const val NOTE_TEXT = "note"

    /**
     * @param minLearningQuality the setting `OApsAIMISmbTrainingMinQuality`, as the tick read it
     * @param relaxedFilter the setting `OApsAIMISmbTrainingRelaxedFilter`, as the tick read it
     */
    fun trainSmbModel(minLearningQuality: Double, relaxedFilter: Boolean): AimiTickEffect.Request =
        AimiTickEffect.Request(TRAIN_SMB_MODEL, buildJsonObject { put(MIN_LEARNING_QUALITY, minLearningQuality); put(RELAXED_FILTER, relaxedFilter) })

    fun trainBasalModel(): AimiTickEffect.Request = AimiTickEffect.Request(TRAIN_BASAL_MODEL, JsonObject(emptyMap()))

    /** @param tickTimeMs the time of the tick */
    fun archiveCensoredSmbCorpus(tickTimeMs: Long): AimiTickEffect.Request =
        AimiTickEffect.Request(ARCHIVE_CENSORED_SMB_CORPUS, buildJsonObject { put(TICK_TIME, tickTimeMs) })

    /**
     * @param tickTimeMs the time of the tick
     * @param zoneId the id of the time zone of the tick
     */
    fun removeBadDayFromSmbCorpus(tickTimeMs: Long, zoneId: String): AimiTickEffect.Request =
        AimiTickEffect.Request(REMOVE_BAD_DAY_FROM_SMB_CORPUS, buildJsonObject { put(TICK_TIME, tickTimeMs); put(ZONE, zoneId) })

    /**
     * @param noteTimestamp the time of the "delete" note
     * @param noteText the text of the note
     * @param tickTimeMs the time of the tick
     * @param zoneId the id of the time zone of the tick
     */
    fun smbCorpusDeleteNote(noteTimestamp: Long, noteText: String, tickTimeMs: Long, zoneId: String): AimiTickEffect.Request =
        AimiTickEffect.Request(SMB_CORPUS_DELETE_NOTE, buildJsonObject {
            put(NOTE_TIME, noteTimestamp); put(NOTE_TEXT, noteText); put(TICK_TIME, tickTimeMs); put(ZONE, zoneId)
        })
}

/**
 * The shell side of [AimiTickRequests]: does the work a tick asked for, after the tick. The tick
 * gets no answer from it.
 *
 * One lock around the work: the live loop and a simulated tick can give requests from two threads,
 * and two clean ups of the corpus must not run at the same time. Before, the lock of the tick did this.
 *
 * @param trainSmbModel starts the training of the SMB model when it is due. It must not wait for the training.
 * @param trainBasalModel starts the training of the basal models when it is due. It must not wait for the training.
 */
internal class AimiTickRequestRunner(
    private val corpus: AimiSmbCorpusMaintenance,
    private val trainSmbModel: (minLearningQuality: Float, relaxedFilter: Boolean) -> Unit,
    private val trainBasalModel: () -> Unit,
) {

    private val lock = AapsLock()

    /**
     * Does the work of one request.
     *
     * @return false when [name] is not a request of [AimiTickRequests]: nothing is done then
     * @throws RuntimeException when the work throws, or a field of [payload] is missing. The caller reports it.
     */
    fun run(name: String, payload: JsonObject): Boolean = lock.withLock {
        fun tickTimeMs(): Long = payload.getValue(AimiTickRequests.TICK_TIME).jsonPrimitive.long
        fun zone(): TimeZone = TimeZone.of(payload.getValue(AimiTickRequests.ZONE).jsonPrimitive.content)
        when (name) {
            AimiTickRequests.TRAIN_SMB_MODEL                -> trainSmbModel(
                payload.getValue(AimiTickRequests.MIN_LEARNING_QUALITY).jsonPrimitive.double.toFloat(),
                payload.getValue(AimiTickRequests.RELAXED_FILTER).jsonPrimitive.boolean,
            )

            AimiTickRequests.TRAIN_BASAL_MODEL              -> trainBasalModel()
            AimiTickRequests.ARCHIVE_CENSORED_SMB_CORPUS    -> corpus.archiveCensoredCorpusOnce(tickTimeMs())
            AimiTickRequests.REMOVE_BAD_DAY_FROM_SMB_CORPUS -> corpus.removeBadDay(tickTimeMs(), zone())
            AimiTickRequests.SMB_CORPUS_DELETE_NOTE         -> corpus.handleDeleteNote(
                noteTimestamp = payload.getValue(AimiTickRequests.NOTE_TIME).jsonPrimitive.long,
                noteText = payload.getValue(AimiTickRequests.NOTE_TEXT).jsonPrimitive.content,
                tickTimeMs = tickTimeMs(),
                zone = zone(),
            )

            else                                            -> return@withLock false
        }
        true
    }
}
