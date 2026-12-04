package app.aaps.core.interfaces.aps.ml

/**
 * The history of the ML plugin for the AIMI report: its training runs and its models. Implemented by the ML plugin,
 * read by the report, so the report does not depend on the plugin module. Read only.
 */
interface MlTrainingHistory {

    /** Everything the plugin still knows. Empty when the plugin never ran on this phone. */
    suspend fun read(): MlHistory
}

/**
 * @param runs the training runs, oldest first
 * @param models every model in the registries, with the times of its states
 * @param runsKnownFromMs when the run journal started; runs before it are not known (null when it does not exist)
 */
data class MlHistory(
    val runs: List<MlTrainingRun>,
    val models: List<MlModelRecord>,
    val runsKnownFromMs: Long?
) {

    companion object {

        val EMPTY = MlHistory(emptyList(), emptyList(), null)
    }
}

/**
 * One training run.
 *
 * @param outcome the outcome kind (for example `MODEL_ADDED`, `NOT_ENOUGH_DATA`, `INTERNAL_ERROR`)
 * @param failureCode the reason when the run did not add a model
 * @param modelId the model the run added, if any
 * @param corpusRows the rows the run trained on, if known
 */
data class MlTrainingRun(
    val hostId: String,
    val atMs: Long,
    val outcome: String,
    val success: Boolean,
    val failureCode: String?,
    val modelId: String?,
    val corpusRows: Int?
)

/**
 * One model of a registry.
 *
 * @param state its state now (for example `SHADOW`, `READY`, `ACTIVE`, `RETIRED`)
 * @param decisionCode why it is in that state (for example `PROMOTED`, `ACTIVATED_MANUAL`, `ROLLBACK_AUTO`)
 */
data class MlModelRecord(
    val hostId: String,
    val modelId: String,
    val state: String,
    val decisionCode: String,
    val createdAtMs: Long,
    val readyAtMs: Long?,
    val activatedAtMs: Long?,
    val retiredAtMs: Long?
)
