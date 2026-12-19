// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.training

import app.aaps.plugins.aimilearning.registry.DAY_MS
import app.aaps.plugins.aimilearning.registry.HypoVetoRule
import app.aaps.plugins.aimilearning.registry.ModelEntry
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.aimilearning.registry.PromotionBlock
import app.aaps.plugins.aimilearning.registry.PromotionRule
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryRules
import app.aaps.plugins.aimilearning.registry.ResidualPromotionRule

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
     * The hold of a READY model: training does not replace it for this long after it became READY,
     * so the user has time to turn it on.
     */
    const val READY_GRACE_MS = 7L * DAY_MS

    /**
     * Time added to the end of the hold so the shadow evaluation can see the last day of the shadow
     * phase: it reads ticks up to 3 hours before now and runs every 4 hours
     * (`ShadowSchedule.EVIDENCE_LAG_MS` and `ShadowSchedule.CHECK_EVERY_MS` in `:plugins:ml`),
     * plus one hour of margin.
     */
    const val EVIDENCE_GRACE_MS = 8L * 60L * 60L * 1000L

    /** Days added to [PromotionRule.MIN_SHADOW_DAYS] before a challenger makes room for a new model. */
    const val EXTRA_HOLD_DAYS = 7

    /**
     * The usual longest hold of a SHADOW model: the [PromotionRule.MIN_SHADOW_DAYS] days of silent
     * evaluation plus [EXTRA_HOLD_DAYS], plus [EVIDENCE_GRACE_MS] for the evidence of the last day.
     * After that a model that still waits makes room for a new one.
     */
    const val SHADOW_HOLD_MS = (PromotionRule.MIN_SHADOW_DAYS + EXTRA_HOLD_DAYS) * DAY_MS + EVIDENCE_GRACE_MS

    /**
     * The longest hold of a SHADOW model that can only be waiting for the empty set rule of the hypo
     * veto: the 28 days of [HypoVetoRule.EMPTY_SET_SHADOW_DAYS] plus [EVIDENCE_GRACE_MS].
     *
     * Why this one is longer than [SHADOW_HOLD_MS]: when a person has few lows, the hypo set stays
     * under [HypoVetoRule.MIN_HYPO_SET_TICKS] and the rule says INCONCLUSIVE until the shadow lasted
     * [HypoVetoRule.EMPTY_SET_SHADOW_DAYS] days. A model replaced before that day would be destroyed
     * in a state no rule could ever judge, and so would its successor, for ever. See
     * [waitsForTheEmptySetRule].
     */
    const val MAX_SHADOW_HOLD_MS = HypoVetoRule.EMPTY_SET_SHADOW_DAYS * DAY_MS + EVIDENCE_GRACE_MS

    /** The reasons of [ResidualPromotionRule.blocks] that only mean "not enough evidence yet". */
    private val WAITING_BLOCKS = setOf(
        PromotionBlock.SHADOW_TOO_SHORT,
        PromotionBlock.TOO_FEW_PREDICTIONS,
        PromotionBlock.HYPO_VETO_INCONCLUSIVE,
        PromotionBlock.TOO_SOON_AFTER_LAST_ACTIVATION,
    )

    /**
     * True when the challenger of [registry] must keep its place: a new model may not replace it
     * yet.
     *
     * Why: a new model replaces the challenger at once ([app.aaps.plugins.aimilearning.registry.RegistryMachine.addChallenger]).
     * The promotion rule needs at least 14 days and 4 000 predictions of silent evaluation, and the
     * evidence of the last day only arrives some hours later. With one run per day and a fixed hold
     * of 14 days, no model would ever be promoted. Spec 4 says a model that does not pass yet stays
     * in shadow longer ("shadow prolonged").
     *
     * The rule:
     * - a SHADOW model keeps its place during its first [PromotionRule.MIN_SHADOW_DAYS] days;
     * - after that, while the stored evidence only lacks time or data ([WAITING_BLOCKS]), or no
     *   evidence is stored yet, up to [SHADOW_HOLD_MS] after its shadow start, or
     *   [MAX_SHADOW_HOLD_MS] when only the empty set rule of the hypo veto can still be
     *   waited for ([waitsForTheEmptySetRule]). When the evidence
     *   shows that it is not better than its reference (the training constants, read with
     *   [ResidualPromotionRule]), or its errors are not valid, it makes room at once;
     * - a READY model keeps its place for [READY_GRACE_MS] after it became
     *   READY.
     *
     * A start time in the future (clock went back) holds nothing.
     */
    fun challengerKeepsItsPlace(registry: ModelRegistry, nowMs: Long): Boolean {
        val challenger = registry.challenger ?: return false
        val start = challengerStartMs(challenger)
        val end = holdEndMs(challenger)
        if (nowMs < start || nowMs >= end) return false
        if (challenger.state == ModelState.READY) return true
        if (nowMs - start < PromotionRule.MIN_SHADOW_DAYS * DAY_MS) return true
        val lastActivationMs = RegistryMachine.lastActivationOf(registry)
        val blocks = ResidualPromotionRule.blocks(challenger.residualEvidence ?: return true, lastActivationMs, nowMs)
        return blocks.all { it in WAITING_BLOCKS }
    }

    /**
     * The latest time the challenger of [registry] can keep its place ([challengerKeepsItsPlace]):
     * [READY_GRACE_MS] after it became READY, or [SHADOW_HOLD_MS] (or [MAX_SHADOW_HOLD_MS], see
     * [waitsForTheEmptySetRule]) after its shadow start. The
     * hold can end sooner, when the stored evidence says the model is not better. Null when there is
     * no challenger.
     */
    fun challengerHoldEndsAtMs(registry: ModelRegistry): Long? = registry.challenger?.let { holdEndMs(it) }

    private fun holdEndMs(challenger: ModelEntry): Long {
        val readyAt = challenger.readyAtMs
        if (challenger.state == ModelState.READY && readyAt != null) return readyAt + READY_GRACE_MS
        val hold = if (waitsForTheEmptySetRule(challenger)) MAX_SHADOW_HOLD_MS else SHADOW_HOLD_MS
        return challengerStartMs(challenger) + hold
    }

    /**
     * True when [challenger] can still only be waiting for the empty set rule of the hypo veto: its
     * stored evidence holds no veto event, and its hypo set is smaller than
     * [HypoVetoRule.MIN_HYPO_SET_TICKS], so the rule gives INCONCLUSIVE until the shadow lasted
     * [HypoVetoRule.EMPTY_SET_SHADOW_DAYS] days. Such a model gets [MAX_SHADOW_HOLD_MS] instead of
     * [SHADOW_HOLD_MS], so that it reaches the day its verdict can be given.
     *
     * A veto event is not a wait, it is an answer, so it does not lengthen the hold. With no evidence
     * stored the shorter hold is used: nothing says this model needs the longer one.
     */
    private fun waitsForTheEmptySetRule(challenger: ModelEntry): Boolean {
        val hypo = challenger.residualEvidence?.hypo ?: return false
        return hypo.vetoEvents == 0 && hypo.hypoSetTicks < HypoVetoRule.MIN_HYPO_SET_TICKS
    }

    private fun challengerStartMs(challenger: ModelEntry): Long = challenger.shadowStartedAtMs ?: challenger.createdAtMs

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
