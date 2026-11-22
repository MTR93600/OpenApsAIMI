// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.core.interfaces.concurrent.AapsLock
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
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.kernel.ModelInfo
import app.aaps.plugins.ml.value.RegistryStatus
import app.aaps.plugins.ml.value.ShadowEvidenceWrite
import kotlinx.coroutines.CancellationException

/** The verified bytes of a RESIDUAL model file, for the shadow evaluation only. */
class ResidualModelFile(val modelId: String, val bytes: ByteArray)

/**
 * The registry and the model files of the OpenAPS SMB host (RESIDUAL models), for the training, the
 * shadow evaluation and the status screen. There is **no serving path** here: nothing in this class
 * gives a model to the loop tick, and `MlSmbAdjusterImpl.adjust` always answers null. A RESIDUAL
 * model can never become READY or ACTIVE in this version ([RegistryMachine.promoteToReady] refuses
 * it), so it never changes a dose.
 *
 * Every call may touch the disk (and the first one makes the kernel, which on Android loads the
 * native library): call them off the main thread and never from the tick.
 *
 * Every registry write of this host in this process goes through this class, one at a time
 * ([writeLock]), as a compare and swap on the bytes that were read ([RegistryFiles.commit]). The
 * AIMI registry is another file with its own writer (`MlValueModelHolder`).
 */
class MlResidualModelHolder(
    store: () -> ModelFileStore,
    kernel: () -> AimiMlKernel,
    private val now: () -> Long,
    private val log: (String) -> Unit,
    private val logError: (String) -> Unit,
) {

    /** Made at the first call: on Android the folder choice may touch the disk. */
    private val store: ModelFileStore by lazy(store)

    /** Made at the first call: on Android it loads the native library. */
    private val kernel: AimiMlKernel by lazy(kernel)

    /** One registry writer of this host at a time: the training and the shadow evaluation. */
    private val writeLock = AapsLock()

    /** For the status screen: true when the native kernel of this build is loaded. */
    fun kernelAvailable(): Boolean = kernel.isAvailable

    /**
     * For the status screen: the registry file of the host. No model of this host is ever bound or
     * served, so [RegistryStatus.Known.activeBound] and [RegistryStatus.Known.activeServed] are
     * always false.
     */
    fun readForStatus(): RegistryStatus {
        val registry = runCatching { RegistryFiles.loadWithHash(store, HOST) }.getOrNull()?.registry ?: return RegistryStatus.NotReadable
        return RegistryStatus.Known(registry, activeBound = false, activeServed = false)
    }

    /** The challenger (SHADOW or READY) of the registry file, or null when there is none or the registry cannot be read. */
    fun readChallenger(): ModelEntry? = runCatching { RegistryFiles.loadWithHash(store, HOST) }.getOrNull()?.registry?.challenger

    /**
     * The file of [entry] when its bytes match the registry ([RegistryFiles.readVerified]) and the
     * kernel reads it as a RESIDUAL model of this host with the facts of [entry]. Null otherwise; the
     * reason is logged. A file that does not match is only not evaluated: it is never served anyway.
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

    /** Null when what the kernel read from the file matches [entry], else what differs. */
    private fun factsProblem(entry: ModelEntry, info: ModelInfo): String? = when {
        info.hostId != HOST -> "host ${info.hostId}"
        info.headMode != HeadMode.RESIDUAL -> "head mode ${info.headMode}"
        info.schemaId != SmbFeatureSchemaV1.SCHEMA_ID || info.schemaId != entry.schemaId -> "schema"
        info.featureCount != SmbFeatureSchemaV1.FEATURE_COUNT -> "feature count ${info.featureCount}"
        info.artifactSha256 != entry.artifactSha256 -> "fingerprint"
        info.modelVersion != entry.modelVersion -> "model version"
        else -> null
    }

    /**
     * The raw output `r(t)` of [model] for the 20 [features] (schema order, not normalised), in U,
     * before any cap. Null when the kernel fails or the value is not finite.
     */
    fun predictResidual(model: ResidualModelFile, features: List<Double>): Double? {
        val floats = FloatArray(features.size) { features[it].toFloat() }
        return when (val r = kernel.predictResidual(model.bytes, HOST, floats)) {
            is KernelResult.Ok -> r.value.toDouble().takeIf { it.isFinite() }
            is KernelResult.Failed -> null
        }
    }

    /**
     * For the training (`MlTrainingWorker` of the OpenAPS SMB host): writes the registry that adds a
     * new challenger, with a compare and swap on the bytes the worker read ([readSha256]), under
     * [writeLock]. True when written.
     */
    fun commitTrainedModel(outcome: RegistryOutcome.Applied, readSha256: String): Boolean = writeLock.withLock {
        RegistryFiles.commit(store, outcome, readSha256)
    }

    /**
     * The shadow evaluation ([MlResidualShadowEvaluator]) stores [evidence] for the challenger
     * [modelId] ([RegistryMachine.recordResidualShadowEvidence]). It never makes a model READY. A
     * live hypo veto event rejects the model (its file is deleted). Holds [writeLock] from the read
     * to the write; at most [MAX_ROUNDS] tries when another writer changed the registry in between.
     * Never throws.
     *
     * Nothing is written ([ShadowEvidenceWrite.UNCHANGED]) when the model keeps its state and the
     * numbers did not change, and nothing ([ShadowEvidenceWrite.MOVED_ON]) when [modelId] is no
     * longer the challenger the evidence was computed for.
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
            val stored = when (val o = RegistryMachine.recordResidualShadowEvidence(read.registry, modelId, evidence, now())) {
                is RegistryOutcome.Refused -> {
                    logError("AIMI_ML SMB shadow evidence of $modelId refused: ${o.reason} ${o.detail}")
                    return ShadowEvidenceWrite.REFUSED
                }

                is RegistryOutcome.Applied -> o
            }
            val result = when (stored.registry.byId(modelId)?.state) {
                ModelState.REJECTED -> ShadowEvidenceWrite.REJECTED_HYPO_VETO
                ModelState.SHADOW   -> ShadowEvidenceWrite.STILL_SHADOW
                ModelState.READY    -> ShadowEvidenceWrite.STILL_READY
                else                -> return ShadowEvidenceWrite.REFUSED
            }
            val old = entry.residualEvidence
            if (result != ShadowEvidenceWrite.REJECTED_HYPO_VETO && old != null && sameMeasures(old, evidence)) {
                log("AIMI_ML SMB shadow evidence of $modelId not written: no new answer, the model stays ${entry.state}")
                return ShadowEvidenceWrite.UNCHANGED
            }
            if (result == ShadowEvidenceWrite.REJECTED_HYPO_VETO) {
                logError("AIMI_ML SMB model $modelId rejected by the hypo veto of its shadow phase: ${evidence.hypo}")
            }
            if (RegistryFiles.commit(store, stored, read.contentSha256)) {
                log("AIMI_ML SMB shadow evidence of $modelId written: $result, ${evidence.predictions} predictions")
                return result
            }
            if (RegistryFiles.contentHash(store, HOST) == read.contentSha256) return ShadowEvidenceWrite.NOT_SAVED
            // Another writer changed the registry in between: read it again and decide again.
        }
        return ShadowEvidenceWrite.NOT_SAVED
    }

    /** True when [new] measured the same as [old]; only the end and the time it was recorded may differ. */
    private fun sameMeasures(old: ResidualShadowEvidence, new: ResidualShadowEvidence): Boolean =
        old.predictions == new.predictions && old.modelMaeU == new.modelMaeU && old.constantMaeU == new.constantMaeU &&
            old.modelRmseU == new.modelRmseU && old.constantRmseU == new.constantRmseU && old.hypo == new.hypo

    companion object {

        const val HOST = HostModelKind.HOST_OPENAPS_SMB

        private const val MAX_ROUNDS = 3
    }
}
