// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.aps.ml.MlSmbValue
import app.aaps.core.interfaces.aps.ml.MlValueState
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.inference.AimiUamFeatureVector
import app.aaps.plugins.aimilearning.inference.AimiUamInput
import app.aaps.plugins.aimilearning.inference.AimiUamTickValues
import app.aaps.plugins.aimilearning.inference.ValueModelInputPlan
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.TickAnswer
import app.aaps.plugins.aimilearning.registry.TickModelSelector
import app.aaps.plugins.ml.MlTickDecision
import app.aaps.plugins.ml.kernel.KernelFailure
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.serving.LoadedModel
import app.aaps.plugins.ml.serving.MlTickFacts
import app.aaps.plugins.ml.serving.ModelSnapshot
import app.aaps.plugins.ml.serving.ServedModelHolder
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * The AIMI VALUE answer of one tick (spec 7 section 2.1 and 2.2). Memory work only, never throws.
 *
 * Steps, in this order:
 * 1. Switch [isInferenceOn] off, another host, or not the VALUE mode: no model is touched. Switch
 *    off also empties the holder ([MlValueModelHolder.onSwitchOff]).
 * 2. [TickModelSelector.choose] on the snapshot of [holder]. NONE: no answer (the host keeps the UAM model).
 *    An ACTIVE model that was not turned on on this phone, or whose registry was not read with
 *    success for [ServedModelHolder.ACTIVE_MAX_AGE_MS], gives no answer
 *    ([ModelSnapshot.activeBlock]); the challenger is still recorded.
 * 3. [ValueModelInputPlan.fromModelFile] with the block mask and per mille the kernel read from the
 *    file; a plan that is not valid gives no answer.
 * 4. [AimiUamFeatureVector.prepare]; a fall back gives no answer, and its reason is counted.
 * 5. The kernel. A failure gives no answer. A value that is not finite from the ACTIVE model stops
 *    that model ([MlValueModelHolder.reportNonFinite]: quarantine and D7-14 rollback, off the tick).
 * 6. The value is capped to [0, maxSMB of the request]. Unknown maxSMB gives no answer.
 * 7. An ACTIVE answer is kept for the live hypo veto ([MlValueModelHolder.recordActiveTick]).
 *
 * The value is returned in the state of the model (SHADOW or ACTIVE) and always goes into the
 * sample (`pluginValueU`). Only an ACTIVE answer marks the row as influenced (origin ML).
 *
 * When the ACTIVE model answers, the challenger (if loaded) also runs; its value is only recorded
 * (`predictedShadowU`, `shadowModelId`).
 */
class MlValuePath(
    private val holder: MlValueModelHolder,
    private val context: MlTickFacts,
    private val isInferenceOn: () -> Boolean,
    private val timeZone: () -> TimeZone,
    private val log: (String) -> Unit,
) {

    /** The answer for the host, and what goes into the sample. */
    class Answer(val value: MlSmbValue?, val decision: MlTickDecision)

    private val lock = AapsLock()
    private val counts = mutableMapOf<String, Long>()
    private var lastOutcome: String? = null

    /** How many ticks ended with each outcome (for the status screen and the tests). */
    fun outcomeCounts(): Map<String, Long> = lock.withLock { counts.toMap() }

    /** The outcome of the last tick, or null before the first one. */
    fun lastOutcome(): String? = lock.withLock { lastOutcome }

    fun answer(request: MlSmbRequest, nowMs: Long): Answer =
        try {
            compute(request, nowMs)
        } catch (e: Exception) {
            outcome("$OUTCOME_ERROR${e::class.simpleName}")
            Answer(null, MlTickDecision.BASELINE)
        }

    private fun compute(request: MlSmbRequest, nowMs: Long): Answer {
        if (request.hostId != HOST || request.headMode != MlHeadMode.VALUE) return none(OUTCOME_NOT_VALUE_HOST)
        if (!isInferenceOn()) {
            holder.onSwitchOff(nowMs)
            return none(OUTCOME_SWITCH_OFF)
        }
        holder.onTick(nowMs)
        context.onTick(nowMs)
        val snapshot = holder.snapshot()
        val models = TickModelSelector.choose(snapshot.registry, HOST, HeadMode.VALUE, snapshot.loadedFingerprints)
        if (models.answer == TickAnswer.NONE) return none("$OUTCOME_NO_MODEL${models.noModelReason}")
        val answering = models.answering?.let { snapshot.models[it.modelId] } ?: return none("${OUTCOME_NO_MODEL}NOT_LOADED")
        val active = models.answer == TickAnswer.ACTIVE
        val values = tickValues(request)
        val maxSmb = request.maxSmbU?.takeIf { it.isFinite() && it >= 0.0 }

        // The challenger next to an ACTIVE model: recorded only, never returned, never stopped here.
        var shadowU: Double? = null
        var shadowId: String? = null
        if (active) {
            val shadow = models.shadowOnly?.let { snapshot.models[it.modelId] }
            if (shadow != null && maxSmb != null) {
                val run = run(shadow, values)
                if (run is Run.Value) {
                    shadowU = run.rawU.coerceIn(0.0, maxSmb)
                    shadowId = shadow.modelId
                }
            }
        }
        val noAnswer = MlTickDecision(
            phase = if (active) MlSample.Phase.ACTIVE else MlSample.Phase.SHADOW,
            decisionOrigin = if (active) MlSample.DecisionOrigin.BASELINE else MlSample.DecisionOrigin.SHADOW_BASELINE,
            predictedShadowU = shadowU,
            shadowModelId = shadowId,
        )
        if (active) {
            snapshot.activeBlock(nowMs)?.let { block ->
                outcome("$OUTCOME_ACTIVE_BLOCKED$block")
                return Answer(null, noAnswer)
            }
        }
        val raw = when (val run = run(answering, values)) {
            is Run.Skipped -> {
                outcome(run.reason)
                return Answer(null, noAnswer)
            }
            is Run.NonFinite -> {
                if (active) holder.reportNonFinite(answering, run.detail)
                outcome(OUTCOME_NON_FINITE)
                return Answer(null, noAnswer)
            }
            is Run.Value -> run.rawU
        }
        if (maxSmb == null) {
            outcome(OUTCOME_MAX_SMB_UNKNOWN)
            return Answer(null, noAnswer)
        }
        val valueU = raw.coerceIn(0.0, maxSmb)
        return if (active) {
            holder.recordActiveTick(answering, request.timestamp, valueU, maxSmb, request.baselineSmbU)
            outcome(OUTCOME_ACTIVE)
            Answer(
                MlSmbValue(valueU, answering.modelId, MlValueState.ACTIVE),
                noAnswer.copy(
                    decisionOrigin = MlSample.DecisionOrigin.ML,
                    pluginValueU = valueU,
                    predictedActiveU = valueU,
                    activeModelId = answering.modelId,
                ),
            )
        } else {
            outcome(OUTCOME_SHADOW)
            Answer(
                MlSmbValue(valueU, answering.modelId, MlValueState.SHADOW),
                noAnswer.copy(pluginValueU = valueU, predictedShadowU = valueU, shadowModelId = answering.modelId),
            )
        }
    }

    private sealed interface Run {
        class Value(val rawU: Double) : Run
        class Skipped(val reason: String) : Run
        class NonFinite(val detail: String) : Run
    }

    private fun run(model: LoadedModel, values: AimiUamTickValues): Run {
        val plan = ValueModelInputPlan.fromModelFile(model.info.blockMask, model.info.stepsMissingPermille)
            ?: return Run.Skipped(OUTCOME_PLAN_NOT_VALID)
        val features = when (val input = AimiUamFeatureVector.prepare(values, plan)) {
            is AimiUamInput.FallBackToUamModel -> return Run.Skipped("$OUTCOME_FALLBACK${input.reason}" + (input.featureId?.let { ":$it" } ?: ""))
            is AimiUamInput.UseModel -> input.features
        }
        val floats = FloatArray(features.size) { features[it].toFloat() }
        return when (val r = holder.kernelForTick().predictValue(model.bytes, HOST, floats)) {
            is KernelResult.Ok ->
                if (r.value.isFinite()) Run.Value(r.value.toDouble()) else Run.NonFinite("model ${model.modelId} gave ${r.value}")
            is KernelResult.Failed ->
                if (r.failure == KernelFailure.NUMERIC_FAILURE) Run.NonFinite("model ${model.modelId}: ${r.message}")
                else Run.Skipped("$OUTCOME_KERNEL${r.failure}")
        }
    }

    /** The request as `aimi-uam-v1` tick values (spec 7 section 4). TDD and last carbs come from [context]. */
    private fun tickValues(r: MlSmbRequest): AimiUamTickValues {
        val local = Instant.fromEpochMilliseconds(r.timestamp).toLocalDateTime(timeZone())
        val tdd = context.tddAt(r.timestamp)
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
            lastCarbAgeMin = context.lastCarbAgeMinAt(r.timestamp),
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

    private fun none(reason: String): Answer {
        outcome(reason)
        return Answer(null, MlTickDecision.BASELINE)
    }

    /** Counts [reason] and logs it only when it differs from the last tick, so the log is not flooded. */
    private fun outcome(reason: String) {
        val changed = lock.withLock {
            counts[reason] = (counts[reason] ?: 0L) + 1L
            val changed = lastOutcome != reason
            lastOutcome = reason
            changed
        }
        if (changed && reason != OUTCOME_SWITCH_OFF && reason != OUTCOME_NOT_VALUE_HOST) log("AIMI_ML value: $reason")
    }

    companion object {

        const val HOST = MlValueModelHolder.HOST
        const val OUTCOME_SWITCH_OFF = "switch_off"
        const val OUTCOME_NOT_VALUE_HOST = "not_value_host"
        const val OUTCOME_PLAN_NOT_VALID = "plan_not_valid"
        const val OUTCOME_NON_FINITE = "non_finite"
        const val OUTCOME_MAX_SMB_UNKNOWN = "max_smb_unknown"
        const val OUTCOME_SHADOW = "answered_shadow"
        const val OUTCOME_ACTIVE = "answered_active"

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
