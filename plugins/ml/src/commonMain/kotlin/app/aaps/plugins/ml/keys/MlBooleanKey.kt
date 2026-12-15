// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.ml.MlStrings

/** The switches of the AIMI ML plugin. Keys follow spec 6: `aimi_ml_<host>_...`. */
enum class MlBooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    override val title: TextRef,
    override val summary: TextRef? = null,
    override val defaultedBySM: Boolean = false,
    override val calculatedDefaultValue: Boolean = false,
    override val engineeringModeOnly: Boolean = false,
    override val showInApsMode: Boolean = true,
    override val showInNsClientMode: Boolean = false,
    override val showInPumpControlMode: Boolean = false,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = true,
    override val exportable: Boolean = false,
) : BooleanPreferenceKey {

    /**
     * Spec 7 section 2.2: lets a VALUE model of the plugin answer on the AIMI ticks. Off by default.
     * Off: no model file is read and the kernel is never called; the tick is only recorded.
     *
     * On does not change a dose by itself: a model in silent evaluation (SHADOW or READY) is only
     * recorded. Only a model the user turned on (ACTIVE) can give a value the host uses.
     *
     * Not exportable: a settings file from another phone must not turn a model path on here.
     */
    AimiInference(
        key = "aimi_ml_aimi_inference",
        defaultValue = false,
        title = MlStrings.aimi_ml_aimi_inference_title,
        summary = MlStrings.aimi_ml_aimi_inference_summary,
    ),

    /**
     * Spec 6: lets the OpenAPS SMB model that the user turned on (ACTIVE) change the SMB of
     * OpenAPS SMB. Off by default. Off: no model file is read and the kernel is never called on the
     * tick; the tick is only recorded, and the training and the silent evaluation go on.
     *
     * On changes nothing by itself: only a model that passed the checks and that the user turned on
     * can change the SMB, by at most `AdjustmentCap.forTick` (0.05 U, a quarter of the SMB of the
     * host, times the context factor), never when the host gives no SMB, and before every cap of the
     * host.
     *
     * Not exportable: a settings file from another phone must not turn a model path on here.
     */
    SmbAdjustment(
        key = "aimi_ml_smb_adjustment",
        defaultValue = false,
        title = MlStrings.aimi_ml_smb_adjustment_title,
        summary = MlStrings.aimi_ml_smb_adjustment_summary,
    ),

    /**
     * Spec 7 D7-19, for experts: lets the user turn an AIMI model on for a direct trial as soon as it
     * exists (SHADOW or READY), without the 14 days of silent evaluation. Off by default. On changes no
     * dose by itself: the user still has to press "Use now" on a model. While a trial runs, the model's
     * value replaces the TFLite value and the `neuralnetwork5` refinement; every AIMI guard stays, and
     * automatic stops end the trial on real outcomes. Also, with this on, the hypo veto of the silent
     * evaluation no longer rejects and deletes the model: it is counted and shown.
     *
     * Only read with [AimiInference] on. Not exportable.
     */
    AimiDirectTrial(
        key = "aimi_ml_aimi_direct_trial",
        defaultValue = false,
        title = MlStrings.aimi_ml_aimi_direct_trial_title,
        summary = MlStrings.aimi_ml_aimi_direct_trial_summary,
        dependency = AimiInference,
    ),

    /**
     * Spec 7 D7-19: the stops of the direct trial on time in range and time below 70. Off by default
     * (the owner wants to test a model for a long time; travel or fatigue move these numbers without
     * the model). When on, they judge a full rolling 24 h after the start and are wide (see
     * `AimiTrialRules`). The stop after a low under 54 mg/dL when the model added insulin is always on.
     */
    AimiTrialOutcomeStops(
        key = "aimi_ml_aimi_trial_outcome_stops",
        defaultValue = false,
        title = MlStrings.aimi_ml_aimi_trial_outcome_stops_title,
        summary = MlStrings.aimi_ml_aimi_trial_outcome_stops_summary,
        dependency = AimiDirectTrial,
    ),
}
