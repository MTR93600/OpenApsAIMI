// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.HypoVetoRule
import app.aaps.plugins.aimilearning.registry.ModelEntry
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.ShadowEvidence
import app.aaps.plugins.ml.MlHistorySource
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.ModelInfo
import app.aaps.plugins.ml.serving.ActiveModelBinding
import app.aaps.plugins.ml.serving.LoadedModel
import app.aaps.plugins.ml.serving.ServedModelHolder
import app.aaps.plugins.ml.serving.ShadowEvidenceWrite
import kotlinx.coroutines.CoroutineScope

/**
 * The [ServedModelHolder] of the AIMI VALUE models (spec 7 section 3). It adds what the VALUE head
 * stores as shadow evidence ([recordShadowEvidence]) and the excess rule of the VALUE live hypo veto
 * ([recordActiveTick]). Everything else (loading, the private record, the gestures, the safety
 * stops) is in [ServedModelHolder].
 */
class MlValueModelHolder(
    store: () -> ModelFileStore,
    kernel: () -> AimiMlKernel,
    binding: ActiveModelBinding,
    history: MlHistorySource,
    scope: CoroutineScope,
    now: () -> Long,
    log: (String) -> Unit,
    logError: (String) -> Unit,
) : ServedModelHolder(
    hostId = HOST,
    headMode = HeadMode.VALUE,
    logTag = "AIMI_ML",
    store = store,
    kernel = kernel,
    binding = binding,
    history = history,
    scope = scope,
    now = now,
    log = log,
    logError = logError,
) {

    override fun factsProblem(entry: ModelEntry, info: ModelInfo): String? = when {
        info.hostId != HOST -> "host ${info.hostId}"
        info.headMode != HeadMode.VALUE -> "head mode ${info.headMode}"
        info.artifactSha256 != entry.artifactSha256 -> "fingerprint"
        info.blockMask != entry.blockMask -> "block mask"
        info.stepsMissingPermille != entry.stepsMissingPermille -> "steps per mille"
        info.schemaId != entry.schemaId -> "schema"
        else -> null
    }

    /**
     * The VALUE evidence. Two evidences measured the same when they have the same predictions,
     * errors and hypo set; only the end and the time it was recorded may differ. The evidence is
     * computed again from the same rows in the same order each time, so equal doubles are
     * expected.
     */
    private val valueEvidence = EvidenceKind<ShadowEvidence>(
        record = RegistryMachine::recordShadowEvidence,
        stored = { it.shadowEvidence },
        fromMs = { it.fromMs },
        predictions = { it.predictions },
        hypo = { it.hypo },
        sameMeasures = { old, new ->
            old.predictions == new.predictions && old.modelMaeU == new.modelMaeU &&
                old.uamModelMaeU == new.uamModelMaeU && old.hypo == new.hypo
        },
    )

    /**
     * The shadow evaluation ([MlShadowEvaluator]) stores [evidence] for the challenger [modelId] and,
     * when [app.aaps.plugins.aimilearning.registry.PromotionRule] passes, makes it READY. The steps are
     * those of [writeShadowEvidence], with [RegistryMachine.recordShadowEvidence]. Never throws.
     */
    fun recordShadowEvidence(modelId: String, evidence: ShadowEvidence): ShadowEvidenceWrite = writeShadowEvidence(modelId, evidence, valueEvidence)

    /**
     * The ACTIVE model [model] gave the dose of the tick at [tickMs]: keeps it for the live hypo veto
     * (D7-14, D7-15). [usedU] is the value the host received, `min(value ; maxSMB)`; [baselineU] is
     * the UAM model value of the host for the same tick. The excess is
     * [HypoVetoRule.valueExcessU]. Memory work only.
     */
    fun recordActiveTick(model: LoadedModel, tickMs: Long, usedU: Double, maxSmbU: Double?, baselineU: Double) =
        recordActiveExcess(model, tickMs, HypoVetoRule.valueExcessU(usedU, maxSmbU, baselineU))

    companion object {

        const val HOST = HostModelKind.HOST_AIMI
    }
}
