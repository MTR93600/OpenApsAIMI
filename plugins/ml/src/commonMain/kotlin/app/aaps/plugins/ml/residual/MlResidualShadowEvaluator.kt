// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.inference.SmbFeatureVector
import app.aaps.plugins.aimilearning.inference.SmbInput
import app.aaps.plugins.aimilearning.registry.ResidualShadowEvidence
import app.aaps.plugins.aimilearning.registry.ResidualShadowEvidenceBuilder
import app.aaps.plugins.aimilearning.registry.ResidualShadowTick
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import app.aaps.plugins.ml.MlHistorySource
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.serving.MlShadowSkip
import app.aaps.plugins.ml.serving.ShadowCheckGate
import app.aaps.plugins.ml.serving.ShadowEvidenceWrite
import app.aaps.plugins.ml.serving.ShadowRange
import app.aaps.plugins.ml.serving.ShadowSchedule
import app.aaps.plugins.ml.serving.readShadowPages
import app.aaps.plugins.ml.serving.shadowRange
import app.aaps.plugins.ml.toSampleDecisionOrigin
import app.aaps.plugins.ml.toSmbTickValues
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The result of [MlResidualShadowEvaluator.evaluateNow]. */
sealed interface MlResidualShadowCheck {

    data class Skipped(val reason: MlShadowSkip) : MlResidualShadowCheck

    /** Evidence was computed for [modelId] and given to the registry writer, which did [write]. */
    data class Evaluated(val modelId: String, val evidence: ResidualShadowEvidence, val write: ShadowEvidenceWrite) : MlResidualShadowCheck
}

/**
 * The silent evaluation of the RESIDUAL challenger of the OpenAPS SMB host (spec 6 section 5.4).
 * It measures and records: it never changes a dose. The registry writer
 * ([MlResidualModelHolder.recordResidualEvidence]) makes the challenger READY when the promotion rule
 * passes; only the user can then turn it on.
 *
 * Same schedule and same range of ticks as [app.aaps.plugins.ml.value.MlShadowEvaluator] (a check at most every
 * [ShadowSchedule.CHECK_EVERY_MS], ticks from the shadow start to
 * [ShadowSchedule.EVIDENCE_LAG_MS] before now and before the oldest tick the capture still holds
 * in memory), driven by the OpenAPS SMB tick ([onTick], memory work only).
 *
 * The difference: the challenger is never run on the tick (the serving path, `MlResidualPath`, runs
 * only the ACTIVE model). So the check runs the challenger itself on the stored ticks:
 * for each native OpenAPS SMB row of feature schema 1, [SmbFeatureVector.prepare] on the stored
 * values, then the kernel ([MlResidualModelHolder.predictResidual]) gives the raw output `r(t)`. A row
 * where the model is not called (a missing required feature, a value out of domain, BG outside the
 * trained range) or where the kernel gives no finite value has no answer and is not counted. The
 * evidence is built with [ResidualShadowEvidenceBuilder] and the training reference stored with the
 * model, then written by [MlResidualModelHolder.recordResidualEvidence].
 *
 * The stored rows are the values of the tick as the host sent them, with the TDD and the last carb
 * age added by the writer, so the model sees the same values as it would have seen live. Only native
 * rows count: an imported row is never shadow evidence.
 */
class MlResidualShadowEvaluator(
    private val samples: MlSampleStore,
    private val history: MlHistorySource,
    private val holder: MlResidualModelHolder,
    private val isPluginEnabled: () -> Boolean,
    private val oldestUnwrittenTickMs: suspend () -> Long?,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val log: (String) -> Unit,
    private val logError: (String) -> Unit,
) {

    private val gate = ShadowCheckGate(ShadowSchedule.CHECK_EVERY_MS)

    /** On the OpenAPS SMB tick: posts a check at most every [ShadowSchedule.CHECK_EVERY_MS]. Memory work only. */
    fun onTick(nowMs: Long) {
        if (gate.isRunning || !isPluginEnabled()) return
        if (!gate.takeSlot(nowMs)) return
        scope.launch {
            try {
                evaluateNow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("AIMI_ML SMB shadow evaluation failed: ${e.message}")
            }
        }
    }

    /** Runs one check now. Off the tick only. */
    suspend fun evaluateNow(): MlResidualShadowCheck =
        gate.runAlone<MlResidualShadowCheck>(MlResidualShadowCheck.Skipped(MlShadowSkip.ALREADY_RUNNING)) { check() }

    private suspend fun check(): MlResidualShadowCheck {
        if (!isPluginEnabled()) return MlResidualShadowCheck.Skipped(MlShadowSkip.PLUGIN_OFF)
        val challenger = holder.readChallenger() ?: return MlResidualShadowCheck.Skipped(MlShadowSkip.NO_CHALLENGER)
        val fromMs = challenger.shadowStartedAtMs ?: return MlResidualShadowCheck.Skipped(MlShadowSkip.NO_CHALLENGER)
        val reference = challenger.trainingReference?.takeIf { it.isFinite } ?: return MlResidualShadowCheck.Skipped(MlShadowSkip.NO_REFERENCE)
        val nowMs = now()
        val range = when (val r = shadowRange(fromMs, challenger.residualEvidence?.toMs, nowMs, oldestUnwrittenTickMs)) {
            is ShadowRange.Skip  -> return MlResidualShadowCheck.Skipped(r.reason)
            is ShadowRange.Judge -> r
        }
        if (!holder.kernelAvailable()) return MlResidualShadowCheck.Skipped(MlShadowSkip.KERNEL_MISSING)
        val model = holder.loadModel(challenger) ?: return MlResidualShadowCheck.Skipped(MlShadowSkip.MODEL_NOT_READABLE)
        val builder = ResidualShadowEvidenceBuilder(fromMs = range.fromMs, toMs = range.toMs, glucoseKnownUntilMs = nowMs, reference = reference)
        try {
            val complete = readShadowPages<ResidualShadowTick>(
                samples = samples,
                history = history,
                hostId = HOST,
                fromMs = range.fromMs,
                toMs = range.toMs,
                isPluginEnabled = isPluginEnabled,
                // A kernel failure is no answer; a value that is not finite is left out by toResidualShadowTick.
                toTicks = { page ->
                    page.mapNotNull { row -> row.sample.toResidualShadowTick { features -> (holder.predictResidual(model, features) as? KernelResult.Ok<Float>)?.value?.toDouble() } }
                },
                tickMs = { it.tickMs },
                add = builder::add,
            )
            if (!complete) return MlResidualShadowCheck.Skipped(MlShadowSkip.PLUGIN_TURNED_OFF)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("AIMI_ML SMB shadow evaluation of ${challenger.modelId}: data not read, tried again later: ${e.message}")
            return MlResidualShadowCheck.Skipped(MlShadowSkip.DATA_NOT_READ)
        }
        val evidence = builder.build(recordedAtMs = now())
        log(
            "AIMI_ML SMB shadow evaluation of ${challenger.modelId}: ${builder.answeredTicks} answers, ${evidence.predictions} predictions, " +
                "MAE model ${evidence.modelMaeU} U, constant ${evidence.constantMaeU} U, hypo set ${evidence.hypo.hypoSetTicks}, veto events ${evidence.hypo.vetoEvents}",
        )
        val write = holder.recordResidualEvidence(challenger.modelId, evidence)
        return MlResidualShadowCheck.Evaluated(challenger.modelId, evidence, write)
    }

    companion object {

        const val HOST = MlResidualModelHolder.HOST
    }
}

/**
 * The stored sample as a [ResidualShadowTick], or null when it is still pending or is not a tick the
 * challenger can answer: only resolved rows recorded live by this phone ([MlSample.Provenance.NATIVE]) of the OpenAPS SMB
 * host, RESIDUAL head, feature schema 1, where [SmbFeatureVector.prepare] says to call the model and
 * [predict] gives a finite raw output `r(t)` in U.
 *
 * The applied adjustment is `predictedActiveU`, the same value as in the corpus
 * (`toResidualCorpusSample`): the capture sets it only on a tick where an ACTIVE model decided the
 * dose (origin ML). The builder reads it with the origin through the rule of the corpus
 * (`ResidualCorpusBuilder.isMlInfluenced`).
 */
internal fun MlSample.toResidualShadowTick(predict: (List<Double>) -> Double?): ResidualShadowTick? {
    // A pending row has no result yet.
    if (resolvedAtMs == null) return null
    if (provenance != MlSample.Provenance.NATIVE || hostId != MlResidualShadowEvaluator.HOST) return null
    if (headMode != MlHeadMode.RESIDUAL || schemaVersion != SmbFeatureSchemaV1.SCHEMA_VERSION) return null
    val input = SmbFeatureVector.prepare(toSmbTickValues()) as? SmbInput.UseModel ?: return null
    val residual = predict(input.features)?.takeIf { it.isFinite() } ?: return null
    return ResidualShadowTick(
        tickMs = timestamp,
        provenance = CorpusProvenance.NATIVE,
        residualU = residual,
        baselineSmbU = baselineSmbU,
        outcomeBg30Mgdl = outcomeBg30Mgdl,
        predBg30Mgdl = predBg30Mgdl,
        sensUsedMgdlPerU = sensUsedMgdlPerU,
        exclusionFlags = exclusionFlags,
        decisionOrigin = decisionOrigin.toSampleDecisionOrigin(),
        appliedAdjustmentU = predictedActiveU,
    )
}
