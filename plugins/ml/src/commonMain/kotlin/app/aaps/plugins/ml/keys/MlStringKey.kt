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
}
