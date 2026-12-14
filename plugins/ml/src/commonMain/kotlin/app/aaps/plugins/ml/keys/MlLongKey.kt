// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.keys

import app.aaps.core.keys.interfaces.LongNonPreferenceKey

/** Numbers the AIMI ML plugin keeps for itself. Not shown in the settings. */
enum class MlLongKey(
    override val key: String,
    override val defaultValue: Long,
    override val exportable: Boolean = false,
) : LongNonPreferenceKey {

    /**
     * When the last AIMI training run started (epoch ms), whatever its outcome; 0 for never. The
     * training starts at most once per 24 hours from this time (see `MlTrainingWorker`).
     *
     * Not exportable: the training clock of another phone means nothing here.
     */
    AimiTrainLastStartMs("aimi_ml_aimi_train_last_start_ms", 0L),

    /**
     * When the last OpenAPS SMB training run started (epoch ms), whatever its outcome; 0 for never.
     * Same rule as [AimiTrainLastStartMs], for the RESIDUAL model of the OpenAPS SMB host.
     *
     * Not exportable, for the same reason.
     */
    SmbTrainLastStartMs("aimi_ml_smb_train_last_start_ms", 0L),

    /**
     * Spec 7 D7-19: when the user turned the current AIMI direct trial on (epoch ms); 0 when no trial
     * runs. Not exportable: a trial belongs to this phone.
     */
    AimiTrialStartMs("aimi_ml_aimi_trial_start_ms", 0L),

    /** Spec 7 D7-19: how many times an automatic stop ended a direct trial on this phone. Display only. */
    AimiTrialStops("aimi_ml_aimi_trial_stops", 0L),
}
