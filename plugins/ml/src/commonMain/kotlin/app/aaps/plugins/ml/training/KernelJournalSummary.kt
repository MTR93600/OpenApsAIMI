// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * The few numbers of the kernel journal (`rust/aimi-ml/aimi-ml-train/src/pipeline.rs`) that say why a
 * run ended, as one short line for the training log and the stored outcome:
 * `Kernel: DONNEES_INSUFFISANTES (train or validation set below the minimum) kept=2153 heldout=2020 train=680 val=170`.
 *
 * Only counters and the outcome are read: the seeds and the hashes of the journal are left out.
 */
internal object KernelJournalSummary {

    /** Starts the kernel part of a stored detail; the status screen reads what follows it. */
    const val MARKER = "Kernel: "

    /** Journal field, then the short name written in the line. */
    private val COUNTERS = listOf(
        "rows_provenance_kept" to "kept",
        "rows_heldout_promotion" to "heldout",
        "rows_purge_excluded" to "purge",
        "rows_train_pre_balance" to "train",
        "rows_val" to "val",
        "blocks_val" to "valBlocks",
        "wall_ms" to "ms",
    )

    /** The line, or null when [journal] is not a JSON object. Never throws. */
    fun of(journal: ByteArray): String? {
        val json = runCatching { Json.parseToJsonElement(journal.decodeToString()).jsonObject }.getOrNull() ?: return null
        val outcome = json.text("outcome") ?: "-"
        val detail = json.text("outcome_detail")?.let { " ($it)" }.orEmpty()
        val counters = COUNTERS.mapNotNull { (field, name) -> json.text(field)?.let { "$name=$it" } }.joinToString(" ")
        return "$MARKER$outcome$detail $counters".trim()
    }

    private fun JsonObject.text(field: String): String? {
        val value = get(field) ?: return null
        if (value is JsonNull || value !is JsonPrimitive) return null
        return value.content
    }
}
