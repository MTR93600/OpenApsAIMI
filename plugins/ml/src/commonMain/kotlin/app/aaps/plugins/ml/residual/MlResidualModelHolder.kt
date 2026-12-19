// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelEntry
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.RegistryFiles
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.ResidualShadowEvidence
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import app.aaps.plugins.ml.MlHistorySource
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.kernel.ModelInfo
import app.aaps.plugins.ml.serving.ActiveModelBinding
import app.aaps.plugins.ml.serving.LoadedModel
import app.aaps.plugins.ml.serving.ServedModelHolder
import app.aaps.plugins.ml.serving.ShadowEvidenceWrite
import kotlinx.coroutines.CoroutineScope

/**
 * What differs between the two RESIDUAL hosts: the host id, the feature schema of its models and the
 * start of its log lines. Since spec 7 D7-18 both hosts take RESIDUAL models.
 */
enum class ResidualHost(val hostId: String, val schemaId: String, val featureCount: Int, val logTag: String) {

    /** AIMI: 28 features of `aimi-uam-v1`. */
    AIMI(HostModelKind.HOST_AIMI, AimiUamFeatureSchemaV1.SCHEMA_ID, AimiUamFeatureSchemaV1.FEATURE_COUNT, "AIMI_ML"),

    /** OpenAPS SMB: 20 features of `aimi-smb-core-v1`. */
    OPENAPS_SMB(HostModelKind.HOST_OPENAPS_SMB, SmbFeatureSchemaV1.SCHEMA_ID, SmbFeatureSchemaV1.FEATURE_COUNT, "AIMI_ML SMB"),
}

/**
 * The [ServedModelHolder] of one RESIDUAL host ([host]: AIMI or OpenAPS SMB, spec 6 and spec 7
 * D7-18). Each host has its own registry file and its own holder. The serving part (load off the
 * tick, private record of the model turned on here, gestures of the user, safety stops with the
 * automatic rollback of D7-14, live hypo veto) is in [ServedModelHolder]. This class adds:
 * - the shadow evidence writer of the RESIDUAL head ([recordResidualEvidence]), which also makes a
 *   challenger READY when [app.aaps.plugins.aimilearning.registry.ResidualPromotionRule] passes;
 * - the excess of the live hypo veto: `a(t)`, the adjustment the host received (spec 6 section 5.4,
 *   [recordActiveTick]);
 * - the reads of the shadow evaluation ([readChallenger], [loadModel]) and the one kernel call of a
 *   RESIDUAL model, for the shadow evaluation and the tick ([predictResidual]).
 *
 * A model changes a dose only when it is ACTIVE, which only a gesture of the user does
 * ([turnOnByUser]), and only through the serving path of the host (`MlResidualPath` with the switch
 * `aimi_ml_smb_adjustment` on, `MlAimiPath` with the switch `aimi_ml_aimi_inference` on).
 *
 * Every call except the memory work of the tick ([onTick], [onSwitchOff], [snapshot],
 * [predictResidual], [recordActiveTick], [reportNonFinite]) may touch the disk: call them off the
 * main thread and never from the tick.
 */
class MlResidualModelHolder(
    val host: ResidualHost,
    store: () -> ModelFileStore,
    kernel: () -> AimiMlKernel,
    binding: ActiveModelBinding,
    history: MlHistorySource,
    scope: CoroutineScope,
    now: () -> Long,
    log: (String) -> Unit,
    logError: (String) -> Unit,
    /**
     * Spec 7 D7-19: true while the user allows the direct trial. The hypo veto of the silent
     * evaluation then counts events instead of rejecting and deleting the model.
     */
    private val keepUnderVeto: () -> Boolean = { false },
    /**
     * Spec 7 D7-19: the model of a direct trial. A new challenger supersedes it without deleting its
     * file, so it must stay loaded or the trial would answer nothing.
     */
    keepLoadedIds: () -> Set<String> = { emptySet() },
) : ServedModelHolder(
    hostId = host.hostId,
    headMode = HeadMode.RESIDUAL,
    logTag = host.logTag,
    store = store,
    kernel = kernel,
    binding = binding,
    history = history,
    scope = scope,
    now = now,
    log = log,
    logError = logError,
    keepLoadedIds = keepLoadedIds,
) {

    override fun factsProblem(entry: ModelEntry, info: ModelInfo): String? = when {
        info.hostId != host.hostId -> "host ${info.hostId}"
        info.headMode != HeadMode.RESIDUAL -> "head mode ${info.headMode}"
        info.schemaId != host.schemaId || info.schemaId != entry.schemaId -> "schema"
        info.featureCount != host.featureCount -> "feature count ${info.featureCount}"
        info.blockMask != entry.blockMask || info.stepsMissingPermille != entry.stepsMissingPermille -> "block fields"
        info.artifactSha256 != entry.artifactSha256 -> "fingerprint"
        info.modelVersion != entry.modelVersion -> "model version"
        else -> null
    }

    /**
     * For the shadow evaluation: the file of [entry] when its bytes match the registry
     * ([RegistryFiles.readVerified]) and the kernel reads it as a RESIDUAL model of this host with
     * the facts of [entry] ([readInfo]). Null otherwise; the reason is logged. A file that does not
     * match is only not evaluated here; the serving load ([refresh]) has its own checks.
     */
    fun loadModel(entry: ModelEntry): LoadedModel? {
        val bytes = runCatching { RegistryFiles.readVerified(store, entry) }.getOrNull()
        if (bytes == null) {
            logError("${host.logTag} model ${entry.modelId} not read: its file is missing or does not match the registry")
            return null
        }
        return readInfo(entry, bytes, Sha256.fingerprint(bytes))
    }

    /**
     * The raw output `r(t)` of [model] for the [features] of the host schema (schema order, not
     * normalised), in U, before any cap. The one call of the kernel for a RESIDUAL model: the shadow
     * evaluation and the tick (`MlResidualPath`, `MlAimiPath`) both use it. Memory work only: [model] holds bytes already read, so it
     * may run on the tick. The caller decides what a failure or a value that is not finite means.
     */
    fun predictResidual(model: LoadedModel, features: List<Double>): KernelResult<Float> =
        kernelForTick().predictResidual(model.bytes, host.hostId, FloatArray(features.size) { features[it].toFloat() })

    /**
     * The ACTIVE model [model] gave the adjustment [adjustmentU] (`a(t)`, after the cap) on the tick at
     * [tickMs]: keeps it for the live hypo veto (spec 6 section 5.4 step 3, `excess = a(t)`). A
     * reading under 70 mg/dL in the 60 minutes after a tick with `a(t)` above 0.02 U stops the model
     * for safety, with the automatic rollback of D7-14. A negative `a(t)` removed insulin, so it can
     * never be a veto event. Memory work only.
     */
    fun recordActiveTick(model: LoadedModel, tickMs: Long, adjustmentU: Double) = recordActiveExcess(model, tickMs, adjustmentU)

    /**
     * The RESIDUAL evidence. Two evidences measured the same when they have the same predictions,
     * errors and hypo set; only the end and the time it was recorded may differ.
     */
    private val residualEvidence = EvidenceKind<ResidualShadowEvidence>(
        record = { registry, modelId, evidence, nowMs ->
            RegistryMachine.recordResidualShadowEvidence(registry, modelId, evidence, nowMs, keepUnderVeto())
        },
        stored = { it.residualEvidence },
        fromMs = { it.fromMs },
        predictions = { it.predictions },
        hypo = { it.hypo },
        sameMeasures = { old, new ->
            old.predictions == new.predictions && old.modelMaeU == new.modelMaeU && old.constantMaeU == new.constantMaeU &&
                old.modelRmseU == new.modelRmseU && old.constantRmseU == new.constantRmseU && old.hypo == new.hypo
        },
    )

    /**
     * The shadow evaluation ([MlResidualShadowEvaluator]) stores [evidence] for the challenger
     * [modelId] ([RegistryMachine.recordResidualShadowEvidence]) and, when
     * [app.aaps.plugins.aimilearning.registry.ResidualPromotionRule] passes, makes it READY, with
     * the steps of [writeShadowEvidence]. Nothing here makes a model ACTIVE: only a gesture of the
     * user does ([turnOnByUser]). Never throws.
     */
    fun recordResidualEvidence(modelId: String, evidence: ResidualShadowEvidence): ShadowEvidenceWrite =
        writeShadowEvidence(modelId, evidence, residualEvidence)
}
