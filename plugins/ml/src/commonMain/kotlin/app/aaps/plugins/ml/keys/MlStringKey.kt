// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.keys

import app.aaps.core.keys.interfaces.StringNonPreferenceKey

/** Values the AIMI ML plugin keeps for itself. Not shown in the settings. */
enum class MlStringKey(
    override val key: String,
    override val defaultValue: String,
    override val exportable: Boolean = false,
) : StringNonPreferenceKey {

    /**
     * The ACTIVE AIMI model that was turned on on this phone: `<model id>|<sha256>`, empty for none.
     * The VALUE path serves an ACTIVE model only when the registry names the same model with the
     * same fingerprint (see `MlValueModelHolder`). So a registry copied from another phone, restored
     * from a backup, or written by another app never gives a dose here.
     *
     * Not exportable on purpose: a settings file from another phone must not carry it.
     */
    AimiActiveModel("aimi_ml_aimi_active_model", ""),

    /**
     * The ACTIVE OpenAPS SMB model that was turned on on this phone: `<model id>|<sha256>`, empty for
     * none. Same rule as [AimiActiveModel], for the RESIDUAL models (see `MlResidualModelHolder`).
     *
     * Not exportable on purpose: a settings file from another phone must not carry it.
     */
    SmbActiveModel("aimi_ml_smb_active_model", ""),

    /**
     * How the last AIMI training run ended, as one line of `TrainingOutcomeText`; empty for never.
     * Kept for the status screen.
     */
    AimiTrainLastOutcome("aimi_ml_aimi_train_last_outcome", ""),

    /**
     * How the last OpenAPS SMB training run ended, as one line of `TrainingOutcomeText`; empty for
     * never. Kept for the status screen.
     */
    SmbTrainLastOutcome("aimi_ml_smb_train_last_outcome", ""),

    /**
     * The master seed of the training on this phone (spec 2 step 11), 16 hex digits; empty until the
     * first run. Shared by the trainings of both hosts. Made once from the secure random source of the phone, never from the clock. The
     * seeds of a run are derived from it, so the same data gives the same model again.
     *
     * Not exportable: each phone has its own.
     */
    AimiTrainMasterSeed("aimi_ml_aimi_train_master_seed", ""),

    /**
     * The last events of the training on this phone, both hosts, one per line (`MlTrainingLog`): why a
     * check did not start a run, the start and the end of each run, and the numbers of the kernel.
     * Kept for the status screen, so a missing model can be explained. Never used for a decision.
     */
    TrainingLog("aimi_ml_training_log", ""),
}
