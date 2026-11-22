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
}
