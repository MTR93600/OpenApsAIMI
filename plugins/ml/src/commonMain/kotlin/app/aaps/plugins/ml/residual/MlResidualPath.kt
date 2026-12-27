// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSmbAdjustment
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.cap.AdjustmentCap
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.inference.SmbFeatureVector
import app.aaps.plugins.aimilearning.inference.SmbInput
import app.aaps.plugins.aimilearning.inference.SmbTickValues
import app.aaps.plugins.aimilearning.progress.CoverageLevel
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.TickAnswer
import app.aaps.plugins.aimilearning.registry.TickModelSelector
import app.aaps.plugins.ml.MlTickDecision
import app.aaps.plugins.ml.kernel.KernelFailure
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.serving.MlLastAnswer
import app.aaps.plugins.ml.serving.MlSmbTickFacts
import app.aaps.plugins.ml.aimi.MlAimiPath
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** The coverage level of each context, for the cap of the tick. Memory reads only. */
interface MlCoverageFacts {

    /** On the tick: may ask for a new read, off the tick. */
    fun onTick(nowMs: Long)

    /** The level of [context] at [nowMs], or null when it is not known. */
    fun levelAt(context: SampleContext, nowMs: Long): CoverageLevel?
}

/**
 * The OpenAPS SMB answer of one tick (spec 6, RESIDUAL mode): the adjustment `a(t)` of the model the
 * user turned on, or null (the host keeps its own SMB). Memory work only, never throws.
 *
 * Steps, in this order. Each one that stops gives null, and the tick is recorded with the host SMB
 * alone as its decision:
 * 1. Another host, or not the RESIDUAL mode: nothing is touched.
 * 2. Switch [isSwitchOn] off (the switch `aimi_ml_smb_adjustment`, or the plugin off): no model is
 *    touched, and the holder forgets its models ([MlResidualModelHolder.onSwitchOff]).
 * 3. [TickModelSelector.choose] on the snapshot of [holder]. Only an ACTIVE model answers: a model in
 *    silent evaluation is never run here (the silent evaluation runs it on the stored ticks, off the
 *    tick). An ACTIVE model that was not turned on on this phone, or whose registry was not read
 *    with success recently, gives null ([app.aaps.plugins.ml.serving.ModelSnapshot.activeBlock]).
 * 4. A host SMB of 0 (or not a number) gives null: the model never creates an SMB.
 * 5. The cap: [AdjustmentCap.forTick], the stage 0 cap of the host SMB (at most 0.05 U and a quarter
 *    of the host SMB) times the context factor of the tick. The context comes from [facts]
 *    ([MlSmbTickFacts.contextAt]) and its level from [coverage]. An unknown context or level gives
 *    a factor of 0. A cap of 0 gives null, and the kernel is not called.
 * 6. [SmbFeatureVector.prepare]: [SmbInput.BaselineOnly] gives null.
 * 7. The kernel. A failure gives null. A value that is not finite stops the model for safety
 *    ([MlResidualModelHolder.reportNonFinite]: quarantine and D7-14 rollback, off the tick).
 * 8. `a(t) = clamp(r ; -cap ; cap)`. It is kept for the live hypo veto
 *    ([MlResidualModelHolder.recordActiveTick]) and returned with the cap.
 *
 * The host checks the answer again and applies every one of its own limits after it (spec 6 rules
 * A7 and A8).
 */
class MlResidualPath(
    private val holder: MlResidualModelHolder,
    private val facts: MlSmbTickFacts,
    private val coverage: MlCoverageFacts,
    private val isSwitchOn: () -> Boolean,
    private val timeZone: () -> TimeZone,
    private val log: (String) -> Unit,
) {

    /** The answer for the host, and what goes into the sample. */
    class Answer(val adjustment: MlSmbAdjustment?, val decision: MlTickDecision)

    private val lock = AapsLock()
    private val counts = mutableMapOf<String, Long>()
    private var lastOutcome: String? = null
    private var lastTickMs: Long? = null
    private var lastAnswer: MlLastAnswer? = null

    /** How many ticks ended with each outcome (for the status screen and the tests). */
    fun outcomeCounts(): Map<String, Long> = lock.withLock { counts.toMap() }

    /** The outcome of the last tick, or null before the first one. */
    fun lastOutcome(): String? = lock.withLock { lastOutcome }

    /** The last tick this path was asked about. Compare with [lastAnswer] to tell a model that still answers from one that stopped. */
    fun lastTickMs(): Long? = lock.withLock { lastTickMs }

    /** The last model that gave the adjustment, with the run it gave it on. Null until one does. */
    fun lastAnswer(): MlLastAnswer? = lock.withLock { lastAnswer }

    /** The answer of this tick, with its outcome code attached: [compute] calls [outcome] once on every return. */
    fun answer(request: MlSmbRequest, nowMs: Long): Answer =
        try {
            val answer = compute(request, nowMs)
            Answer(answer.adjustment, answer.decision.copy(tickOutcome = lastOutcome()))
        } catch (e: Exception) {
            outcome("$OUTCOME_ERROR${e::class.simpleName}")
            Answer(null, MlTickDecision.BASELINE)
        }

    private fun compute(request: MlSmbRequest, nowMs: Long): Answer {
        if (request.hostId != HOST || request.headMode != MlHeadMode.RESIDUAL) return none(OUTCOME_NOT_RESIDUAL_HOST)
        lock.withLock { lastTickMs = request.timestamp }
        if (!isSwitchOn()) {
            holder.onSwitchOff(nowMs)
            return none(OUTCOME_SWITCH_OFF)
        }
        holder.onTick(nowMs)
        facts.onTick(nowMs)
        coverage.onTick(nowMs)
        val snapshot = holder.snapshot()
        val models = TickModelSelector.choose(snapshot.registry, HOST, HeadMode.RESIDUAL, snapshot.loadedFingerprints)
        if (models.answer != TickAnswer.ACTIVE) return none("$OUTCOME_NO_MODEL${models.noModelReason ?: NOT_ACTIVE}")
        val active = models.answering?.let { snapshot.models[it.modelId] } ?: return none("${OUTCOME_NO_MODEL}NOT_LOADED")
        // A model is active: a tick where it does not answer is still marked (phase ACTIVE), on the safe side.
        val noAnswer = MlTickDecision(phase = MlSample.Phase.ACTIVE, decisionOrigin = MlSample.DecisionOrigin.BASELINE)
        snapshot.activeBlock(nowMs)?.let { block -> return keep(noAnswer, "$OUTCOME_ACTIVE_BLOCKED$block") }

        val baselineU = request.baselineSmbU
        if (!baselineU.isFinite() || baselineU <= 0.0) return keep(noAnswer, OUTCOME_BASELINE_ZERO)

        val local = Instant.fromEpochMilliseconds(request.timestamp).toLocalDateTime(timeZone())
        val context = facts.contextAt(request.timestamp, request.bgMgdl, request.shortAvgDeltaMgdl5m, request.cobG, local.hour)
            ?: return keep(noAnswer.copy(adjustmentCapU = 0.0), OUTCOME_CONTEXT_UNKNOWN)
        val capU = AdjustmentCap.forTick(baselineU, coverage.levelAt(context, nowMs))
        if (!capU.isFinite() || capU <= 0.0) return keep(noAnswer.copy(adjustmentCapU = 0.0), "$OUTCOME_CONTEXT_OFF$context")

        val features = when (val input = SmbFeatureVector.prepare(tickValues(request, local.hour, local.dayOfWeek))) {
            is SmbInput.BaselineOnly -> return keep(noAnswer, "$OUTCOME_FALLBACK${input.reason}:${input.featureId}")
            is SmbInput.UseModel     -> input.features
        }
        val residualU = when (val r = holder.predictResidual(active, features)) {
            is KernelResult.Ok     -> r.value.toDouble()
            is KernelResult.Failed -> {
                if (r.failure == KernelFailure.NUMERIC_FAILURE) {
                    holder.reportNonFinite(active, "model ${active.modelId}: ${r.message}")
                    return keep(noAnswer, OUTCOME_NON_FINITE)
                }
                return keep(noAnswer, "$OUTCOME_KERNEL${r.failure}")
            }
        }
        if (!residualU.isFinite()) {
            holder.reportNonFinite(active, "model ${active.modelId} gave $residualU")
            return keep(noAnswer, OUTCOME_NON_FINITE)
        }
        val adjustmentU = residualU.coerceIn(-capU, capU)
        holder.recordActiveTick(active, request.timestamp, adjustmentU)
        outcome(OUTCOME_ACTIVE, active.modelId, request.timestamp)
        return Answer(
            MlSmbAdjustment(adjustmentU = adjustmentU, capU = capU, modelId = active.modelId),
            noAnswer.copy(
                decisionOrigin = MlSample.DecisionOrigin.ML,
                predictedActiveU = adjustmentU,
                activeModelId = active.modelId,
                adjustmentCapU = capU,
            ),
        )
    }

    /** The request as `aimi-smb-core-v1` tick values. TDD and last carbs come from [facts], like the capture. */
    private fun tickValues(r: MlSmbRequest, hour: Int, day: DayOfWeek): SmbTickValues {
        val tdd = facts.tddAt(r.timestamp)
        return SmbTickValues(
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
            hourOfDay = hour,
            isWeekend = day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY,
            lastCarbAgeMin = facts.lastCarbAgeMinAt(r.timestamp),
            profileIsfMgdlPerU = r.profileIsfMgdlPerU,
            profileIcGPerU = r.profileIcGPerU,
            profileBasalUPerH = r.profileBasalUPerH,
            insulinEndHours = r.insulinEndHours,
        )
    }

    private fun none(reason: String): Answer {
        outcome(reason)
        return Answer(null, MlTickDecision.BASELINE)
    }

    private fun keep(decision: MlTickDecision, reason: String): Answer {
        outcome(reason)
        return Answer(null, decision)
    }

    /**
     * Counts [reason] and logs it only when it differs from the last tick, so the log is not flooded.
     *
     * [answeredBy] and [atMs] are given only by the return where a model really gave the adjustment.
     */
    private fun outcome(reason: String, answeredBy: String? = null, atMs: Long? = null) {
        val changed = lock.withLock {
            counts[reason] = (counts[reason] ?: 0L) + 1L
            if (answeredBy != null && atMs != null) lastAnswer = MlLastAnswer(answeredBy, reason, atMs)
            val changed = lastOutcome != reason
            lastOutcome = reason
            changed
        }
        if (changed && reason != OUTCOME_SWITCH_OFF && reason != OUTCOME_NOT_RESIDUAL_HOST) log("AIMI_ML SMB adjustment: $reason")
    }

    companion object {

        const val HOST = HostModelKind.HOST_OPENAPS_SMB

        // The codes this path shares with the AIMI path have the same text, so the screen reads both alike.
        const val OUTCOME_SWITCH_OFF = MlAimiPath.OUTCOME_SWITCH_OFF
        const val OUTCOME_NON_FINITE = MlAimiPath.OUTCOME_NON_FINITE
        const val OUTCOME_ACTIVE = MlAimiPath.OUTCOME_ACTIVE
        const val OUTCOME_ACTIVE_BLOCKED = MlAimiPath.OUTCOME_ACTIVE_BLOCKED
        const val OUTCOME_NO_MODEL = MlAimiPath.OUTCOME_NO_MODEL
        const val OUTCOME_FALLBACK = MlAimiPath.OUTCOME_FALLBACK
        const val OUTCOME_KERNEL = MlAimiPath.OUTCOME_KERNEL
        const val OUTCOME_ERROR = MlAimiPath.OUTCOME_ERROR

        const val OUTCOME_NOT_RESIDUAL_HOST = "not_residual_host"

        /** The host gave no SMB (0 U): the model never creates one. */
        const val OUTCOME_BASELINE_ZERO = MlAimiPath.OUTCOME_BASELINE_ZERO

        /** The context of the tick is not known (the readings in memory are too old): factor 0. */
        const val OUTCOME_CONTEXT_UNKNOWN = MlAimiPath.OUTCOME_CONTEXT_UNKNOWN

        /** Followed by the [SampleContext] of the tick: its level gives a factor of 0, or is not known. */
        const val OUTCOME_CONTEXT_OFF = MlAimiPath.OUTCOME_CONTEXT_OFF

        /** After [OUTCOME_NO_MODEL]: a model exists but none is ACTIVE (only a model in silent evaluation). */
        const val NOT_ACTIVE = "NOT_ACTIVE"
    }
}
