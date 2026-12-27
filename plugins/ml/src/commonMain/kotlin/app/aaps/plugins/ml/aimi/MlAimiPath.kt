// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.aimi

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.aps.ml.MlSmbValue
import app.aaps.core.interfaces.aps.ml.MlValueState
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.cap.AdjustmentCap
import app.aaps.plugins.aimilearning.inference.AimiUamFeatureVector
import app.aaps.plugins.aimilearning.inference.AimiUamInput
import app.aaps.plugins.aimilearning.inference.AimiUamTickValues
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.TickAnswer
import app.aaps.plugins.aimilearning.registry.TickModelSelector
import app.aaps.plugins.ml.MlTickDecision
import app.aaps.plugins.ml.kernel.KernelFailure
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.residual.MlCoverageFacts
import app.aaps.plugins.ml.residual.MlResidualModelHolder
import app.aaps.plugins.ml.serving.LoadedModel
import app.aaps.plugins.ml.serving.MlSmbTickFacts
import app.aaps.plugins.ml.serving.MlLastAnswer
import app.aaps.plugins.ml.serving.ModelSnapshot
import app.aaps.plugins.ml.serving.ServedModelHolder
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * The AIMI answer of one tick (spec 7 D7-18). Memory work only, never throws.
 *
 * AIMI asks for a whole dose (`predictValue`, request head mode VALUE) and stays as it is. The model
 * is a RESIDUAL model on the 28 `aimi-uam-v1` features: it gives `r(t)`, the error of the AIMI
 * prediction at 30 minutes in U. The dose is composed here, the same way as the OpenAPS SMB path:
 *
 * `B = clamp(UAM model ; 0 ; maxSMB)`, `a = clamp(r ; -cap ; cap)`, `value = clamp(B + a ; 0 ; maxSMB)`,
 *
 * with `cap` = [AdjustmentCap.forTick] of `B` and of the coverage level of the context of the tick
 * (stage 0 cap: at most 0.05 U and a quarter of `B`, times the context factor). AIMI then applies
 * every one of its own guards and caps after it (D7-7).
 *
 * Steps, in this order:
 * 1. Not the AIMI host, or not a VALUE request: no model is touched.
 * 2. Switch [isInferenceOn] off: no model is touched, and the holder forgets its models
 *    ([ServedModelHolder.onSwitchOff]).
 * 3. [TickModelSelector.choose] on the snapshot of [holder]. NONE: no answer (AIMI keeps the UAM model value).
 *    An ACTIVE model that was not turned on on this phone, or whose registry was not read with
 *    success recently, gives no answer ([ModelSnapshot.activeBlock]); the challenger is still
 *    recorded.
 * 4. maxSMB unknown: no answer. `B` of 0 (or not a number): no answer, the model never creates an
 *    SMB.
 * 5. The cap. An unknown context, or a cap of 0, gives no answer and the kernel is not called.
 * 6. [AimiUamFeatureVector.prepareResidual]; a fall back gives no answer, and its reason is counted.
 * 7. The kernel. A failure gives no answer. A value that is not finite from the ACTIVE model stops
 *    that model ([MlResidualModelHolder.reportNonFinite]: quarantine and D7-14 rollback).
 * 8. An ACTIVE answer keeps the applied adjustment `value - B` for the live hypo veto
 *    ([MlResidualModelHolder.recordActiveTick]).
 *
 * The value is returned in the state of the model (SHADOW or ACTIVE) and always goes into the
 * sample (`pluginValueU`). AIMI uses only an ACTIVE answer. Only an ACTIVE answer marks the row as
 * influenced (origin ML); the corpus finds the applied adjustment again as `pluginValueU - B`.
 * When the ACTIVE model answers, the challenger (if loaded) also runs; its composed value is only
 * recorded (`predictedShadowU`, `shadowModelId`).
 */
class MlAimiPath(
    private val holder: MlResidualModelHolder,
    private val facts: MlSmbTickFacts,
    private val coverage: MlCoverageFacts,
    private val isInferenceOn: () -> Boolean,
    private val timeZone: () -> TimeZone,
    private val log: (String) -> Unit,
    /** Spec 7 D7-19: the model of the direct trial the user turned on, or null. Memory only. */
    private val trialModelId: () -> String? = { null },
    /** Spec 7 D7-19: called with the tick time and the dose when the direct trial answered. */
    private val onDirect: (tickMs: Long, valueU: Double) -> Unit = { _, _ -> },
) {

    /** The answer for the host, and what goes into the sample. */
    class Answer(val value: MlSmbValue?, val decision: MlTickDecision)

    private val lock = AapsLock()
    private val counts = mutableMapOf<String, Long>()
    private var lastOutcome: String? = null
    private var lastTickMs: Long? = null
    private var lastAnswer: MlLastAnswer? = null

    /** How many ticks ended with each outcome (for the status screen and the tests). */
    fun outcomeCounts(): Map<String, Long> = lock.withLock { counts.toMap() }

    /** The outcome of the last tick, or null before the first one. */
    fun lastOutcome(): String? = lock.withLock { lastOutcome }

    /**
     * The last tick this path was asked about, or null before the first one. Written even when the
     * tick gives no answer, so it can be compared with [lastAnswer]: equal means the model answered
     * the most recent run and is in production; different means it has stopped answering.
     */
    fun lastTickMs(): Long? = lock.withLock { lastTickMs }

    /** The last model that gave the value, with the run it gave it on. Null until one does. */
    fun lastAnswer(): MlLastAnswer? = lock.withLock { lastAnswer }

    /**
     * The answer of this tick, with its outcome code attached to the decision.
     *
     * [compute] calls [outcome] exactly once on every return, so the code read straight afterwards
     * belongs to THIS tick. Ticks are serialized by the loop; two at once would already mix up the
     * counters, which this reads from.
     */
    fun answer(request: MlSmbRequest, nowMs: Long): Answer =
        try {
            val answer = compute(request, nowMs)
            Answer(answer.value, answer.decision.copy(tickOutcome = lastOutcome()))
        } catch (e: Exception) {
            val reason = "$OUTCOME_ERROR${e::class.simpleName}"
            outcome(reason)
            Answer(null, MlTickDecision.BASELINE.copy(tickOutcome = reason))
        }

    private fun compute(request: MlSmbRequest, nowMs: Long): Answer {
        if (request.hostId != HOST || request.headMode != MlHeadMode.VALUE) return none(OUTCOME_NOT_VALUE_HOST)
        lock.withLock { lastTickMs = request.timestamp }
        if (!isInferenceOn()) {
            holder.onSwitchOff(nowMs)
            return none(OUTCOME_SWITCH_OFF)
        }
        holder.onTick(nowMs)
        facts.onTick(nowMs)
        coverage.onTick(nowMs)
        val snapshot = holder.snapshot()
        trialModelId()?.let { id ->
            val model = snapshot.models[id]
            if (model != null) return direct(request, model)
            outcome(OUTCOME_TRIAL_NOT_LOADED)
        }
        val models = TickModelSelector.choose(snapshot.registry, HOST, HeadMode.RESIDUAL, snapshot.loadedFingerprints)
        if (models.answer == TickAnswer.NONE) return none("$OUTCOME_NO_MODEL${models.noModelReason}")
        val answering = models.answering?.let { snapshot.models[it.modelId] } ?: return none("${OUTCOME_NO_MODEL}NOT_LOADED")
        val active = models.answer == TickAnswer.ACTIVE
        val noAnswer = MlTickDecision(
            phase = if (active) MlSample.Phase.ACTIVE else MlSample.Phase.SHADOW,
            decisionOrigin = if (active) MlSample.DecisionOrigin.BASELINE else MlSample.DecisionOrigin.SHADOW_BASELINE,
        )
        if (active) {
            snapshot.activeBlock(nowMs)?.let { block -> return keep(noAnswer, "$OUTCOME_ACTIVE_BLOCKED$block") }
        }
        val maxSmb = request.maxSmbU?.takeIf { it.isFinite() && it >= 0.0 } ?: return keep(noAnswer, OUTCOME_MAX_SMB_UNKNOWN)
        val baselineU = request.baselineSmbU.takeIf { it.isFinite() }?.coerceIn(0.0, maxSmb) ?: 0.0
        if (baselineU <= 0.0) return keep(noAnswer, OUTCOME_BASELINE_ZERO)

        val local = Instant.fromEpochMilliseconds(request.timestamp).toLocalDateTime(timeZone())
        val context = facts.contextAt(request.timestamp, request.bgMgdl, request.shortAvgDeltaMgdl5m, request.cobG, local.hour)
            ?: return keep(noAnswer.copy(adjustmentCapU = 0.0), OUTCOME_CONTEXT_UNKNOWN)
        val capU = AdjustmentCap.forTick(baselineU, coverage.levelAt(context, nowMs))
        if (!capU.isFinite() || capU <= 0.0) return keep(noAnswer.copy(adjustmentCapU = 0.0), "$OUTCOME_CONTEXT_OFF$context")
        val values = tickValues(request, local)

        // The challenger next to an ACTIVE model: recorded only, never returned, never stopped here.
        var shadowU: Double? = null
        var shadowId: String? = null
        if (active) {
            val shadow = models.shadowOnly?.let { snapshot.models[it.modelId] }
            if (shadow != null) {
                val run = run(shadow, values)
                if (run is Run.Value) {
                    shadowU = compose(baselineU, run.residualU, capU, maxSmb)
                    shadowId = shadow.modelId
                }
            }
        }
        val withCap = noAnswer.copy(adjustmentCapU = capU, predictedShadowU = shadowU, shadowModelId = shadowId)
        val residualU = when (val run = run(answering, values)) {
            is Run.Skipped   -> return keep(withCap, run.reason)
            is Run.NonFinite -> {
                if (active) holder.reportNonFinite(answering, run.detail)
                return keep(withCap, OUTCOME_NON_FINITE)
            }
            is Run.Value     -> run.residualU
        }
        val valueU = compose(baselineU, residualU, capU, maxSmb)
        return if (active) {
            holder.recordActiveTick(answering, request.timestamp, valueU - baselineU)
            outcome(OUTCOME_ACTIVE, answering.modelId, request.timestamp)
            Answer(
                MlSmbValue(valueU, answering.modelId, MlValueState.ACTIVE),
                withCap.copy(
                    decisionOrigin = MlSample.DecisionOrigin.ML,
                    pluginValueU = valueU,
                    predictedActiveU = valueU,
                    activeModelId = answering.modelId,
                ),
            )
        } else {
            outcome(OUTCOME_SHADOW, answering.modelId, request.timestamp)
            Answer(
                MlSmbValue(valueU, answering.modelId, MlValueState.SHADOW),
                withCap.copy(pluginValueU = valueU, predictedShadowU = valueU, shadowModelId = answering.modelId),
            )
        }
    }

    /**
     * Spec 7 D7-19, the direct trial: `value = clamp(TFLite + r ; 0 ; maxSMB)`, with no stage 0 cap and
     * no context factor. The host uses it in place of the TFLite value AND of its refinement
     * ([MlSmbValue.direct]); every AIMI guard still applies after it. Unknown maxSMB, a fall back of
     * the features or a kernel failure give no answer: the host keeps its usual value for that tick.
     *
     * Two rules of the ACTIVE path hold here too, and did not before: a host value of 0 gives no
     * answer, because the model never creates an SMB where AIMI asked for none (D7-18); and a model
     * that answers with no number is quarantined and rolled back (D7-14) instead of being retried
     * at every tick. The stage 0 cap and the context factor stay off: that is D7-19 as written.
     */
    private fun direct(request: MlSmbRequest, model: LoadedModel): Answer {
        val noAnswer = MlTickDecision(phase = MlSample.Phase.ACTIVE, decisionOrigin = MlSample.DecisionOrigin.BASELINE)
        val maxSmb = request.maxSmbU?.takeIf { it.isFinite() && it >= 0.0 } ?: return keep(noAnswer, OUTCOME_MAX_SMB_UNKNOWN)
        val tfliteU = request.baselineSmbU.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        // Spec 7 D7-18: with a host value of 0 the model never creates an SMB. D7-19 did not carry
        // the rule over, so a trial could return clamp(0 + r ; 0 ; maxSMB) and give insulin on a
        // tick where AIMI asked for none.
        if (tfliteU <= 0.0) return keep(noAnswer, OUTCOME_BASELINE_ZERO)
        val local = Instant.fromEpochMilliseconds(request.timestamp).toLocalDateTime(timeZone())
        val residualU = when (val run = run(model, tickValues(request, local))) {
            is Run.Skipped   -> return keep(noAnswer, run.reason)
            // As on the ACTIVE path: a model that answers with no number is quarantined and rolled
            // back (D7-14). Without this the trial retried the same broken model at every tick.
            is Run.NonFinite -> {
                holder.reportNonFinite(model, run.detail)
                return keep(noAnswer, OUTCOME_NON_FINITE)
            }
            is Run.Value     -> run.residualU
        }
        val valueU = composeDirect(tfliteU, residualU, maxSmb)
        onDirect(request.timestamp, valueU)
        outcome(OUTCOME_TRIAL, model.modelId, request.timestamp)
        return Answer(
            MlSmbValue(valueU, model.modelId, MlValueState.ACTIVE, direct = true),
            noAnswer.copy(
                decisionOrigin = MlSample.DecisionOrigin.ML,
                pluginValueU = valueU,
                predictedActiveU = valueU,
                activeModelId = model.modelId,
            ),
        )
    }

    private sealed interface Run {
        class Value(val residualU: Double) : Run
        class Skipped(val reason: String) : Run
        class NonFinite(val detail: String) : Run
    }

    private fun run(model: LoadedModel, values: AimiUamTickValues): Run {
        val features = when (val input = AimiUamFeatureVector.prepareResidual(values)) {
            is AimiUamInput.FallBackToUamModel -> return Run.Skipped("$OUTCOME_FALLBACK${input.reason}" + (input.featureId?.let { ":$it" } ?: ""))
            is AimiUamInput.UseModel       -> input.features
        }
        return when (val r = holder.predictResidual(model, features)) {
            is KernelResult.Ok     ->
                if (r.value.isFinite()) Run.Value(r.value.toDouble()) else Run.NonFinite("model ${model.modelId} gave ${r.value}")
            is KernelResult.Failed ->
                if (r.failure == KernelFailure.NUMERIC_FAILURE) Run.NonFinite("model ${model.modelId}: ${r.message}")
                else Run.Skipped("$OUTCOME_KERNEL${r.failure}")
        }
    }

    /** The request as `aimi-uam-v1` tick values (spec 7 section 4). TDD and last carbs come from [facts]. */
    private fun tickValues(r: MlSmbRequest, local: LocalDateTime): AimiUamTickValues {
        val tdd = facts.tddAt(r.timestamp)
        return AimiUamTickValues(
            bgMgdl = r.bgMgdl,
            deltaMgdl5m = r.deltaMgdl5m,
            shortAvgDeltaMgdl5m = r.shortAvgDeltaMgdl5m,
            longAvgDeltaMgdl5m = r.longAvgDeltaMgdl5m,
            iobU = r.iobU,
            cobG = r.cobG,
            targetBgMgdl = r.targetBgMgdl,
            sensUsedMgdlPerU = r.sensUsedMgdlPerU,
            sensitivityRatio = r.sensitivityRatio,
            tdd7dPerHour = tdd?.tdd7dPerHour,
            tdd2dPerHour = tdd?.tdd2dPerHour,
            tddDailyPerHour = tdd?.tddDailyPerHour,
            tdd24hPerHour = tdd?.tdd24hPerHour,
            hourOfDay = local.hour,
            isWeekend = local.dayOfWeek == DayOfWeek.SATURDAY || local.dayOfWeek == DayOfWeek.SUNDAY,
            lastCarbAgeMin = facts.lastCarbAgeMinAt(r.timestamp),
            profileIsfMgdlPerU = r.profileIsfMgdlPerU,
            profileIcGPerU = r.profileIcGPerU,
            profileBasalUPerH = r.profileBasalUPerH,
            insulinEndHours = r.insulinEndHours,
            steps5m = r.steps5m,
            steps10m = r.steps10m,
            steps15m = r.steps15m,
            steps30m = r.steps30m,
            steps60m = r.steps60m,
            steps180m = r.steps180m,
            stepsAvailable = r.stepsAvailable,
            mealSignalAgeMin = r.mealSignalAgeMin,
        )
    }

    private fun none(reason: String): Answer = keep(MlTickDecision.BASELINE, reason)

    private fun keep(decision: MlTickDecision, reason: String): Answer {
        outcome(reason)
        return Answer(null, decision)
    }

    /**
     * Counts [reason] and logs it only when it differs from the last tick, so the log is not flooded.
     *
     * [answeredBy] and [atMs] are given only by the returns where a model really gave the value, so
     * [lastAnswer] holds evidence of what happened and not of what was set up.
     */
    private fun outcome(reason: String, answeredBy: String? = null, atMs: Long? = null) {
        val changed = lock.withLock {
            counts[reason] = (counts[reason] ?: 0L) + 1L
            if (answeredBy != null && atMs != null) lastAnswer = MlLastAnswer(answeredBy, reason, atMs)
            val changed = lastOutcome != reason
            lastOutcome = reason
            changed
        }
        if (changed && reason != OUTCOME_SWITCH_OFF && reason != OUTCOME_NOT_VALUE_HOST) log("AIMI_ML value: $reason")
    }

    companion object {

        const val HOST = HostModelKind.HOST_AIMI

        /** `clamp(B + clamp(r ; -cap ; cap) ; 0 ; maxSMB)`: the dose AIMI receives. */
        fun compose(baselineU: Double, residualU: Double, capU: Double, maxSmbU: Double): Double =
            (baselineU + residualU.coerceIn(-capU, capU)).coerceIn(0.0, maxSmbU)

        /** Spec 7 D7-19: `clamp(TFLite + r ; 0 ; maxSMB)`, the dose of the direct trial (no stage 0 cap). */
        fun composeDirect(tfliteU: Double, residualU: Double, maxSmbU: Double): Double =
            (tfliteU.coerceAtLeast(0.0) + residualU).coerceIn(0.0, maxSmbU)

        /** Spec 7 D7-19: the direct trial gave the dose. */
        const val OUTCOME_TRIAL = "answered_trial"

        /** Spec 7 D7-19: a trial runs but its model is not loaded (yet); the usual path answers. */
        const val OUTCOME_TRIAL_NOT_LOADED = "trial_not_loaded"

        const val OUTCOME_SWITCH_OFF = "switch_off"
        const val OUTCOME_NOT_VALUE_HOST = "not_value_host"
        const val OUTCOME_NON_FINITE = "non_finite"
        const val OUTCOME_MAX_SMB_UNKNOWN = "max_smb_unknown"
        const val OUTCOME_SHADOW = "answered_shadow"
        const val OUTCOME_ACTIVE = "answered_active"

        /** The host baseline (the UAM model for AIMI, the host SMB for OpenAPS SMB) is 0: the model never creates an SMB. */
        const val OUTCOME_BASELINE_ZERO = "baseline_zero"

        /** The context of the tick is not known (the readings in memory are too old): factor 0. */
        const val OUTCOME_CONTEXT_UNKNOWN = "context_unknown"

        /** Followed by the context of the tick: its level gives a factor of 0, or is not known. */
        const val OUTCOME_CONTEXT_OFF = "context_off:"

        /** Followed by [ModelSnapshot.BLOCK_NOT_BOUND] or [ModelSnapshot.BLOCK_STALE]. */
        const val OUTCOME_ACTIVE_BLOCKED = "active_blocked:"

        /** Followed by the `NoModelReason` of the tick, or `NOT_LOADED`. */
        const val OUTCOME_NO_MODEL = "no_model:"

        /** Followed by the reason of `AimiUamInput.FallBackToUamModel`, and the feature id when there is one. */
        const val OUTCOME_FALLBACK = "fallback:"

        /** Followed by the [KernelFailure] of a kernel call that failed (not a numeric failure). */
        const val OUTCOME_KERNEL = "kernel:"

        /** Followed by the class name of an unexpected exception. */
        const val OUTCOME_ERROR = "error:"
    }
}
