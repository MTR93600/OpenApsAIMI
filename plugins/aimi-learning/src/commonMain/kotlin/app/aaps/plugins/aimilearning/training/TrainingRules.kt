// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.training

import app.aaps.plugins.aimilearning.registry.DAY_MS
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.PromotionRule
import app.aaps.plugins.aimilearning.registry.RegistryRules

/**
 * The pure decisions of the training on the phone (spec 2 section 3, lot C). No clock, no I/O: the
 * caller gives the times and the registry.
 */
object TrainingRules {

    /** At most one training run per 24 hours, counted from the start of the last run (any outcome). */
    const val MIN_INTERVAL_MS = DAY_MS

    /**
     * A stored start time more than this in the future is read as "never" (spec 2 section 3,
     * `sanitizeTimestamp`), so a clock that was wrong once does not stop the training for good.
     */
    const val CLOCK_SKEW_TOLERANCE_MS = 5L * 60L * 1000L

    /** The window of samples given to the training: the 90 days of spec 2 step 1. */
    const val WINDOW_MS = TrainRunConstants.WINDOW_DAYS * DAY_MS

    /** Prefix of the model ids made on this phone. */
    const val MODEL_ID_PREFIX = "aimi-v"

    /** Hex digits of the run id kept in a model id. */
    private const val RUN_ID_DIGITS = 16

    /**
     * True when a run may start at [nowMs]. [lastStartMs] is the start of the last run, 0 when there
     * was none. A start time more than [CLOCK_SKEW_TOLERANCE_MS] in the future counts as none.
     */
    fun isDue(nowMs: Long, lastStartMs: Long): Boolean {
        if (lastStartMs <= 0L) return true
        if (lastStartMs > nowMs + CLOCK_SKEW_TOLERANCE_MS) return true
        return nowMs - lastStartMs >= MIN_INTERVAL_MS
    }

    /**
     * True when the challenger of [registry] must keep its place: it is in silent evaluation (SHADOW
     * or READY) since less than [PromotionRule.MIN_SHADOW_DAYS] days.
     *
     * Why: a new model replaces the challenger at once ([app.aaps.plugins.aimilearning.registry.RegistryMachine.addChallenger]).
     * The promotion rule needs 14 days of silent evaluation. With one run per day and no wait, no
     * model would ever reach 14 days, and none could ever be promoted.
     */
    fun challengerKeepsItsPlace(registry: ModelRegistry, nowMs: Long): Boolean {
        val start = challengerStartMs(registry) ?: return false
        val age = nowMs - start
        return age >= 0L && age < PromotionRule.MIN_SHADOW_DAYS * DAY_MS
    }

    /**
     * When the challenger of [registry] stops keeping its place ([challengerKeepsItsPlace]): the
     * start of its silent evaluation plus [PromotionRule.MIN_SHADOW_DAYS] days. Null when there is no
     * challenger.
     */
    fun challengerHoldEndsAtMs(registry: ModelRegistry): Long? =
        challengerStartMs(registry)?.let { it + PromotionRule.MIN_SHADOW_DAYS * DAY_MS }

    private fun challengerStartMs(registry: ModelRegistry): Long? {
        val challenger = registry.challenger ?: return null
        return challenger.shadowStartedAtMs ?: challenger.createdAtMs
    }

    /** The model version of the next model: one more than the highest version in [registry]. */
    fun nextModelVersion(registry: ModelRegistry): Long = (registry.models.maxOfOrNull { it.modelVersion } ?: 0L) + 1L

    /**
     * The parent of the next model: the ACTIVE model, or empty when there is none. Also empty when
     * the active id does not fit in the run configuration (more than 32 characters): the run then
     * says "no parent" rather than being refused.
     */
    fun parentModelId(registry: ModelRegistry): String =
        registry.active?.modelId?.takeIf { TrainRunConfig.isValidParentModelId(it) } ?: ""

    /**
     * The id of a model trained here: `aimi-v<version>-<first 16 hex digits of the run id>`. It is
     * short enough to be the parent of a later run. Null when [runIdHex] is not hex or the id is
     * not valid.
     */
    fun modelIdOf(modelVersion: Long, runIdHex: String): String? {
        if (modelVersion < 0L || runIdHex.length < RUN_ID_DIGITS) return null
        val part = runIdHex.take(RUN_ID_DIGITS).lowercase()
        if (part.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        val id = "$MODEL_ID_PREFIX$modelVersion-$part"
        if (!RegistryRules.isValidModelId(id) || !TrainRunConfig.isValidParentModelId(id)) return null
        return id
    }

    /**
     * True when [labelledRows] rows can be enough for a run. Fewer than
     * [TrainRunConstants.MIN_LABELLED_ROWS] can never pass step 6 of the training, so the run is not
     * started at all.
     */
    fun enoughRows(labelledRows: Int): Boolean = labelledRows >= TrainRunConstants.MIN_LABELLED_ROWS
}
