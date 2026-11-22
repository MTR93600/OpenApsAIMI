// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.ml.keys.MlStringKey

/** One model: its id and the SHA-256 of its file. */
data class BoundModel(val modelId: String, val sha256: String)

/**
 * The ACTIVE model that was turned on on this phone. It lives in the private settings of the app,
 * not next to the registry: whoever can write the registry file cannot write this record.
 *
 * Only [MlValueModelHolder] writes it: when the user turns a model on or off on the status screen
 * ([MlValueModelHolder.turnOnByUser], [MlValueModelHolder.turnOffByUser]), and after an automatic
 * rollback or a safety stop of the model it names.
 */
interface ActiveModelBinding {

    /** The record, or null when no model was turned on here. Never throws. */
    fun read(): BoundModel?

    /** Replaces the record. Null clears it. */
    fun write(model: BoundModel?)
}

/** [ActiveModelBinding] in [MlStringKey.AimiActiveModel]. */
class PreferenceActiveModelBinding(private val preferences: Preferences) : ActiveModelBinding {

    override fun read(): BoundModel? = runCatching { decode(preferences.get(MlStringKey.AimiActiveModel)) }.getOrNull()

    override fun write(model: BoundModel?) {
        preferences.put(MlStringKey.AimiActiveModel, model?.let { encode(it) } ?: "")
    }

    companion object {

        private const val SEPARATOR = '|'

        fun encode(model: BoundModel): String = "${model.modelId}$SEPARATOR${model.sha256}"

        /** Null for an empty or broken value. */
        fun decode(value: String): BoundModel? {
            val at = value.lastIndexOf(SEPARATOR)
            if (at <= 0 || at == value.length - 1) return null
            return BoundModel(value.substring(0, at), value.substring(at + 1))
        }
    }
}
