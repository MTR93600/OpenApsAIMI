// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelEntry
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.ModelRole
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.aimilearning.registry.RegistryFiles
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.ResidualShadowEvidence
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import app.aaps.plugins.ml.MlHistorySource
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.kernel.ModelInfo
import app.aaps.plugins.ml.value.ActiveModelBinding
import app.aaps.plugins.ml.value.LoadedModel
import app.aaps.plugins.ml.value.ServedModelHolder
import app.aaps.plugins.ml.value.ShadowEvidenceWrite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope

/** The verified bytes of a RESIDUAL model file, for the shadow evaluation only. */
class ResidualModelFile(val modelId: String, val bytes: ByteArray)

/**
 * The [ServedModelHolder] of the OpenAPS SMB host (RESIDUAL models, spec 6). The serving part (load
 * off the tick, private record of the model turned on here, gestures of the user, safety stops with
 * the automatic rollback of D7-14, live hypo veto) is the one of the AIMI holder. This class adds:
 * - the shadow evidence writer of the RESIDUAL head ([recordResidualEvidence]), which also makes a
 *   challenger READY when [app.aaps.plugins.aimilearning.registry.ResidualPromotionRule] passes;
 * - the excess of the live hypo veto: `a(t)`, the adjustment the host received (spec 6 section 5.4,
 *   [recordActiveTick]);
 * - the reads of the shadow evaluation ([readChallenger], [loadModel], [predictResidual]).
 *
 * A model changes a dose only when it is ACTIVE, which only a gesture of the user does
 * ([turnOnByUser]), and only through `MlResidualPath` with the switch `aimi_ml_smb_adjustment` on.
 *
 * Every call except the memory reads of the tick ([onTick], [onSwitchOff], [snapshot],
 * [recordActiveTick], [reportNonFinite]) may touch the disk: call them off the main thread and never
 * from the tick. The AIMI registry is another file with its own holder (`MlValueModelHolder`).
 */
class MlResidualModelHolder(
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
    headMode = HeadMode.RESIDUAL,
    logTag = "AIMI_ML SMB",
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
        info.headMode != HeadMode.RESIDUAL -> "head mode ${info.headMode}"
        info.schemaId != SmbFeatureSchemaV1.SCHEMA_ID || info.schemaId != entry.schemaId -> "schema"
        info.featureCount != SmbFeatureSchemaV1.FEATURE_COUNT -> "feature count ${info.featureCount}"
        info.artifactSha256 != entry.artifactSha256 -> "fingerprint"
        info.modelVersion != entry.modelVersion -> "model version"
        else -> null
    }

    /** The challenger (SHADOW or READY) of the registry file, or null when there is none or the registry cannot be read. */
    fun readChallenger(): ModelEntry? = runCatching { RegistryFiles.loadWithHash(store, HOST) }.getOrNull()?.registry?.challenger

    /**
     * For the shadow evaluation: the file of [entry] when its bytes match the registry
     * ([RegistryFiles.readVerified]) and the kernel reads it as a RESIDUAL model of this host with
     * the facts of [entry]. Null otherwise; the reason is logged. A file that does not match is only
     * not evaluated here; the serving load ([refresh]) has its own checks.
     */
    fun loadModel(entry: ModelEntry): ResidualModelFile? {
        val bytes = runCatching { RegistryFiles.readVerified(store, entry) }.getOrNull()
        if (bytes == null) {
            logError("AIMI_ML SMB model ${entry.modelId} not read: its file is missing or does not match the registry")
            return null
        }
        val info = when (val r = kernel.readModelInfo(bytes, HOST)) {
            is KernelResult.Ok -> r.value
            is KernelResult.Failed -> {
                logError("AIMI_ML SMB model ${entry.modelId} not read: kernel ${r.failure} ${r.message}")
                return null
            }
        }
        factsProblem(entry, info)?.let {
            logError("AIMI_ML SMB model ${entry.modelId} not read: the file and the registry differ ($it)")
            return null
        }
        return ResidualModelFile(entry.modelId, bytes)
    }

    /**
     * For the shadow evaluation: the raw output `r(t)` of [model] for the 20 [features] (schema
     * order, not normalised), in U, before any cap. Null when the kernel fails or the value is not
     * finite.
     */
    fun predictResidual(model: ResidualModelFile, features: List<Double>): Double? {
        val floats = FloatArray(features.size) { features[it].toFloat() }
        return when (val r = kernel.predictResidual(model.bytes, HOST, floats)) {
            is KernelResult.Ok -> r.value.toDouble().takeIf { it.isFinite() }
            is KernelResult.Failed -> null
        }
    }

    /**
     * The ACTIVE model [model] gave the adjustment [adjustmentU] (`a(t)`, after the cap) on the tick at
     * [tickMs]: keeps it for the live hypo veto (spec 6 section 5.4 step 3, `excess = a(t)`). A
     * reading under 70 mg/dL in the 60 minutes after a tick with `a(t)` above 0.02 U stops the model
     * for safety, with the automatic rollback of D7-14. A negative `a(t)` removed insulin, so it can
     * never be a veto event. Memory work only.
     */
    fun recordActiveTick(model: LoadedModel, tickMs: Long, adjustmentU: Double) = recordActiveExcess(model, tickMs, adjustmentU)

    /**
     * The shadow evaluation ([MlResidualShadowEvaluator]) stores [evidence] for the challenger
     * [modelId] ([RegistryMachine.recordResidualShadowEvidence]) and, when
     * [app.aaps.plugins.aimilearning.registry.ResidualPromotionRule] passes, makes it READY
     * ([RegistryMachine.promoteToReady]), like the AIMI holder does for a VALUE model. Nothing here
     * makes a model ACTIVE: only a gesture of the user does ([turnOnByUser]).
     *
     * - A live hypo veto event of the shadow phase rejects the model (its file is deleted), and the
     *   model leaves memory before the write.
     * - A READY model whose new evidence no longer passes goes back to SHADOW (rule in the registry
     *   machine).
     * - Nothing is written ([ShadowEvidenceWrite.UNCHANGED]) when the model keeps its state and the
     *   numbers did not change, and nothing ([ShadowEvidenceWrite.MOVED_ON]) when [modelId] is no
     *   longer the challenger the evidence was computed for.
     *
     * Holds [writeLock] from the read to the write; at most [MAX_ROUNDS] tries when another writer
     * changed the registry in between. Never throws.
     */
    fun recordResidualEvidence(modelId: String, evidence: ResidualShadowEvidence): ShadowEvidenceWrite = writeLock.withLock {
        try {
            writeEvidence(modelId, evidence)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("AIMI_ML SMB shadow evidence of $modelId not saved: ${e.message}")
            ShadowEvidenceWrite.NOT_SAVED
        }
    }

    private fun writeEvidence(modelId: String, evidence: ResidualShadowEvidence): ShadowEvidenceWrite {
        repeat(MAX_ROUNDS) {
            val read = RegistryFiles.loadWithHash(store, HOST) ?: return ShadowEvidenceWrite.LIST_NOT_READABLE
            val entry = read.registry.byId(modelId)
            if (entry == null || entry.role != ModelRole.CHALLENGER || entry.shadowStartedAtMs != evidence.fromMs) {
                log("AIMI_ML SMB shadow evidence of $modelId not written: the model is no longer the challenger it was")
                return ShadowEvidenceWrite.MOVED_ON
            }
            val nowMs = now()
            val stored = when (val o = RegistryMachine.recordResidualShadowEvidence(read.registry, modelId, evidence, nowMs)) {
                is RegistryOutcome.Refused -> {
                    logError("AIMI_ML SMB shadow evidence of $modelId refused: ${o.reason} ${o.detail}")
                    return ShadowEvidenceWrite.REFUSED
                }

                is RegistryOutcome.Applied -> o
            }
            var toWrite = stored
            val result = when (stored.registry.byId(modelId)?.state) {
                ModelState.REJECTED -> ShadowEvidenceWrite.REJECTED_HYPO_VETO
                ModelState.READY    -> ShadowEvidenceWrite.STILL_READY
                ModelState.SHADOW   -> when (val p = RegistryMachine.promoteToReady(stored.registry, modelId, nowMs)) {
                    is RegistryOutcome.Applied -> {
                        // The promotion deletes no file; keep the files of the first step (none here).
                        toWrite = RegistryOutcome.Applied(p.registry, stored.filesToDelete)
                        ShadowEvidenceWrite.PROMOTED
                    }

                    is RegistryOutcome.Refused -> {
                        log("AIMI_ML SMB model $modelId stays in shadow: ${p.reason} ${p.detail}")
                        if (entry.state == ModelState.READY) ShadowEvidenceWrite.BACK_TO_SHADOW else ShadowEvidenceWrite.STILL_SHADOW
                    }
                }

                else                -> return ShadowEvidenceWrite.REFUSED
            }
            val old = entry.residualEvidence
            val keepsState = result == ShadowEvidenceWrite.STILL_SHADOW || result == ShadowEvidenceWrite.STILL_READY
            if (keepsState && old != null && sameMeasures(old, evidence)) {
                log("AIMI_ML SMB shadow evidence of $modelId not written: no new answer, the model stays ${entry.state}")
                return ShadowEvidenceWrite.UNCHANGED
            }
            if (result == ShadowEvidenceWrite.REJECTED_HYPO_VETO) {
                logError("AIMI_ML SMB model $modelId rejected by the hypo veto of its shadow phase: ${evidence.hypo}")
                stopInMemory(modelId, entry.artifactSha256)
            }
            when (commitCompareAndSwap(toWrite, read)) {
                Commit.WRITTEN     -> {
                    registryChanged()
                    log("AIMI_ML SMB shadow evidence of $modelId written: $result, ${evidence.predictions} predictions")
                    return result
                }

                Commit.CHANGED     -> return@repeat
                Commit.NOT_WRITTEN -> return ShadowEvidenceWrite.NOT_SAVED
            }
        }
        return ShadowEvidenceWrite.NOT_SAVED
    }

    /** True when [new] measured the same as [old]; only the end and the time it was recorded may differ. */
    private fun sameMeasures(old: ResidualShadowEvidence, new: ResidualShadowEvidence): Boolean =
        old.predictions == new.predictions && old.modelMaeU == new.modelMaeU && old.constantMaeU == new.constantMaeU &&
            old.modelRmseU == new.modelRmseU && old.constantRmseU == new.constantRmseU && old.hypo == new.hypo

    companion object {

        const val HOST = HostModelKind.HOST_OPENAPS_SMB
    }
}
