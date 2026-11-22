// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aimilearning.training.TrainingOutcome
import app.aaps.plugins.aimilearning.training.TrainingOutcomeText
import app.aaps.plugins.ml.keys.MlLongKey
import app.aaps.plugins.ml.keys.MlStringKey

/** What the training keeps between runs and app restarts. None of these calls throws. */
interface MlTrainingState {

    /** Start of the last run, epoch ms; 0 when there was none. */
    fun lastStartMs(): Long

    fun saveLastStartMs(ms: Long)

    /** The last outcome, or null when there was no run (or the stored text is broken). */
    fun lastOutcome(): TrainingOutcome?

    fun saveOutcome(outcome: TrainingOutcome)

    /** The master seed of this phone, or null when it was not made yet. */
    fun masterSeed(): Long?

    fun saveMasterSeed(seed: Long)
}

/** [MlTrainingState] in the private settings of the plugin ([MlLongKey], [MlStringKey]). */
class PreferenceMlTrainingState(private val preferences: Preferences) : MlTrainingState {

    override fun lastStartMs(): Long = runCatching { preferences.get(MlLongKey.AimiTrainLastStartMs) }.getOrDefault(0L)

    override fun saveLastStartMs(ms: Long) {
        preferences.put(MlLongKey.AimiTrainLastStartMs, ms)
    }

    override fun lastOutcome(): TrainingOutcome? =
        runCatching { TrainingOutcomeText.decode(preferences.get(MlStringKey.AimiTrainLastOutcome)) }.getOrNull()

    override fun saveOutcome(outcome: TrainingOutcome) {
        preferences.put(MlStringKey.AimiTrainLastOutcome, TrainingOutcomeText.encode(outcome))
    }

    override fun masterSeed(): Long? = runCatching { decodeSeed(preferences.get(MlStringKey.AimiTrainMasterSeed)) }.getOrNull()

    override fun saveMasterSeed(seed: Long) {
        preferences.put(MlStringKey.AimiTrainMasterSeed, encodeSeed(seed))
    }

    companion object {

        private const val SEED_DIGITS = 16

        /** 16 lower-case hex digits of the 64 bits. */
        fun encodeSeed(seed: Long): String = seed.toULong().toString(16).padStart(SEED_DIGITS, '0')

        /** Null for an empty or broken value. */
        fun decodeSeed(text: String): Long? =
            if (text.length != SEED_DIGITS) null else text.toULongOrNull(16)?.toLong()
    }
}
