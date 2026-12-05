package app.aaps.plugins.ml.training

import app.aaps.core.interfaces.aps.ml.MlTrainingRun
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.ModelPaths
import app.aaps.plugins.aimilearning.registry.StoreRead
import app.aaps.plugins.aimilearning.training.TrainingOutcome
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * One line per training run in `<host>/training_runs.jsonl`, the newest [MAX_RUNS]. The training log of the status
 * screen keeps only 60 events and the stored state only the last run, so this is what the AIMI report reads.
 *
 * The store has no append: the file is read, extended and written atomically. That is fine at about one run a day,
 * on the worker, never on the loop tick.
 */
internal object TrainingRunJournal {

    const val FILE_NAME = "training_runs.jsonl"

    /** About half a year at one run a day. */
    const val MAX_RUNS = 200

    /** Adds [outcome] for [hostId]. Returns false when it could not be written; the training is not affected. */
    fun append(store: ModelFileStore, hostId: String, outcome: TrainingOutcome): Boolean {
        val path = pathOf(hostId) ?: return false
        val old = when (val read = store.read(path)) {
            is StoreRead.Found -> read.value.decodeToString().lines().filter { it.isNotBlank() }
            StoreRead.Missing  -> emptyList()
            is StoreRead.Failed -> return false
        }
        val line = buildJsonObject {
            put("t", outcome.atMs)
            put("kind", outcome.kind.name)
            put("ok", outcome.isSuccess)
            put("code", outcome.failureCode)
            put("model", outcome.modelId)
            put("rows", outcome.corpusRows)
        }.toString()
        val text = (old + line).takeLast(MAX_RUNS).joinToString(separator = "\n", postfix = "\n")
        return store.writeAtomically(path, text.encodeToByteArray())
    }

    /** The runs of [hostId], oldest first. Broken lines are skipped. */
    fun read(store: ModelFileStore, hostId: String): List<MlTrainingRun> {
        val path = pathOf(hostId) ?: return emptyList()
        val bytes = when (val read = store.read(path)) {
            is StoreRead.Found -> read.value
            else               -> return emptyList()
        }
        return bytes.decodeToString().lines().filter { it.isNotBlank() }.mapNotNull { line ->
            runCatching {
                val o = Json.parseToJsonElement(line).jsonObject
                MlTrainingRun(
                    hostId = hostId,
                    atMs = o.getValue("t").jsonPrimitive.long,
                    outcome = o.getValue("kind").jsonPrimitive.content,
                    success = o.getValue("ok").jsonPrimitive.boolean,
                    failureCode = o["code"]?.jsonPrimitive?.contentOrNull,
                    modelId = o["model"]?.jsonPrimitive?.contentOrNull,
                    corpusRows = o["rows"]?.jsonPrimitive?.intOrNull
                )
            }.getOrNull()
        }.sortedBy { it.atMs }
    }

    private fun pathOf(hostId: String): String? = ModelPaths.hostDir(hostId)?.let { "$it/$FILE_NAME" }
}
