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

    /** Stores the outcome of the run that just ended. The status screen reads it back (`PreferenceMlTrainingState.record`). */
    fun saveOutcome(outcome: TrainingOutcome)

    /** The master seed of this phone, or null when it was not made yet. */
    fun masterSeed(): Long?

    fun saveMasterSeed(seed: Long)
}

/**
 * The stored training state, as the status screen reads it.
 *
 * @property lastStartMs start of the last run, epoch ms; 0 when there was none
 * @property outcomeText the stored outcome of the last finished run (`TrainingOutcomeText`); empty for none
 */
data class MlTrainingRecord(val lastStartMs: Long, val outcomeText: String)

/**
 * [MlTrainingState] in the private settings of the plugin ([MlLongKey], [MlStringKey]). Each host
 * has its own start time and outcome ([lastStartKey], [outcomeKey]); the master seed is shared
 * ([MlStringKey.AimiTrainMasterSeed]). Use [forAimi] or [forOpenApsSmb].
 */
class PreferenceMlTrainingState private constructor(
    private val preferences: Preferences,
    private val lastStartKey: MlLongKey,
    private val outcomeKey: MlStringKey,
) : MlTrainingState {

    override fun lastStartMs(): Long = runCatching { preferences.get(lastStartKey) }.getOrDefault(0L)

    override fun saveLastStartMs(ms: Long) {
        preferences.put(lastStartKey, ms)
    }

    /** The stored text of the last outcome, also when `TrainingOutcomeText.decode` cannot read it; empty for none. */
    fun lastOutcomeText(): String = runCatching { preferences.get(outcomeKey) }.getOrDefault("")

    /** What the status screen needs. Reads two settings only. */
    fun record(): MlTrainingRecord = MlTrainingRecord(lastStartMs = lastStartMs(), outcomeText = lastOutcomeText())

    override fun saveOutcome(outcome: TrainingOutcome) {
        preferences.put(outcomeKey, TrainingOutcomeText.encode(outcome))
    }

    override fun masterSeed(): Long? = runCatching { decodeSeed(preferences.get(MlStringKey.AimiTrainMasterSeed)) }.getOrNull()

    override fun saveMasterSeed(seed: Long) {
        preferences.put(MlStringKey.AimiTrainMasterSeed, encodeSeed(seed))
    }

    companion object {

        /** The state of the AIMI training (VALUE model). */
        fun forAimi(preferences: Preferences) =
            PreferenceMlTrainingState(preferences, MlLongKey.AimiTrainLastStartMs, MlStringKey.AimiTrainLastOutcome)

        /** The state of the OpenAPS SMB training (RESIDUAL model). */
        fun forOpenApsSmb(preferences: Preferences) =
            PreferenceMlTrainingState(preferences, MlLongKey.SmbTrainLastStartMs, MlStringKey.SmbTrainLastOutcome)

        private const val SEED_DIGITS = 16

        /** 16 lower-case hex digits of the 64 bits. */
        fun encodeSeed(seed: Long): String = seed.toULong().toString(16).padStart(SEED_DIGITS, '0')

        /** Null for an empty or broken value. */
        fun decodeSeed(text: String): Long? =
            if (text.length != SEED_DIGITS) null else text.toULongOrNull(16)?.toLong()
    }
}
