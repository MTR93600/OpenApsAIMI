// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.HypoVetoRule
import app.aaps.plugins.aimilearning.registry.ModelEntry
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.ModelRole
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.aimilearning.registry.RegistryFiles
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.ShadowEvidence
import app.aaps.plugins.ml.MlHistorySource
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.ModelInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope

/**
 * The [ServedModelHolder] of the AIMI VALUE models (spec 7 section 3). It adds the shadow evidence
 * writer of the VALUE head ([recordShadowEvidence]) and the excess rule of the VALUE live hypo veto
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
     * For the shadow evaluation ([MlShadowEvaluator]): the challenger (SHADOW or READY) of the
     * registry file, or null when there is none or when the registry cannot be read. Read only. It
     * touches the disk: call it off the main thread and never from the tick.
     */
    fun readChallenger(): ModelEntry? = RegistryFiles.loadWithHash(store, HOST)?.registry?.challenger

    /**
     * The shadow evaluation ([MlShadowEvaluator]) stores [evidence] for the challenger [modelId] and,
     * when [app.aaps.plugins.aimilearning.registry.PromotionRule] passes, makes it READY (spec 7
     * section 2.2). This class stays the only registry writer of the VALUE path: it holds [writeLock]
     * from the read to the write, and the write is a compare and swap. It touches the disk: call it
     * off the main thread and never from the tick. Never throws.
     *
     * Steps (at most [MAX_ROUNDS] times when another writer changed the registry in between):
     * - reads the registry. When [modelId] is no longer the challenger, or its shadow start is not
     *   [ShadowEvidence.fromMs] (a new model replaced it while the evidence was computed), nothing is
     *   written ([ShadowEvidenceWrite.MOVED_ON]);
     * - [RegistryMachine.recordShadowEvidence]: stores the evidence. A live hypo veto event rejects
     *   the model (`HYPO_VETO_LIVE`, its file is deleted); a READY model whose evidence no longer
     *   passes goes back to SHADOW. Both rules are in the registry machine, not here;
     * - a model still in SHADOW: [RegistryMachine.promoteToReady]. When the rule does not pass, the
     *   evidence alone is written. Nothing here can make a model ACTIVE: only a gesture of the user
     *   does that ([turnOnByUser]);
     * - a rejected model leaves memory before the write, like the other safety actions;
     * - when no new answer changed what was measured and the model keeps its state, nothing is
     *   written ([ShadowEvidenceWrite.UNCHANGED]), so the registry is not rewritten every few hours
     *   while the switch is off. The stored end of the evidence then stays older; this never changes
     *   a decision, because a write that would change the state is always done.
     */
    fun recordShadowEvidence(modelId: String, evidence: ShadowEvidence): ShadowEvidenceWrite = writeLock.withLock {
        try {
            writeEvidence(modelId, evidence)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("AIMI_ML shadow evidence of $modelId not saved: ${e.message}")
            ShadowEvidenceWrite.NOT_SAVED
        }
    }

    private fun writeEvidence(modelId: String, evidence: ShadowEvidence): ShadowEvidenceWrite {
        repeat(MAX_ROUNDS) {
            val read = RegistryFiles.loadWithHash(store, HOST) ?: return ShadowEvidenceWrite.LIST_NOT_READABLE
            val entry = read.registry.byId(modelId)
            if (entry == null || entry.role != ModelRole.CHALLENGER || entry.shadowStartedAtMs != evidence.fromMs) {
                log("AIMI_ML shadow evidence of $modelId not written: the model is no longer the challenger it was")
                return ShadowEvidenceWrite.MOVED_ON
            }
            val nowMs = now()
            val stored = when (val o = RegistryMachine.recordShadowEvidence(read.registry, modelId, evidence, nowMs)) {
                is RegistryOutcome.Refused -> {
                    logError("AIMI_ML shadow evidence of $modelId refused: ${o.reason} ${o.detail}")
                    return ShadowEvidenceWrite.REFUSED
                }
                is RegistryOutcome.Applied -> o
            }
            val after = stored.registry.byId(modelId)?.state
            var toWrite = stored
            val result = when (after) {
                ModelState.REJECTED -> ShadowEvidenceWrite.REJECTED_HYPO_VETO
                ModelState.READY    -> ShadowEvidenceWrite.STILL_READY
                ModelState.SHADOW   -> when (val p = RegistryMachine.promoteToReady(stored.registry, modelId, nowMs)) {
                    is RegistryOutcome.Applied -> {
                        // The promotion deletes no file; keep the files of the first step (none here).
                        toWrite = RegistryOutcome.Applied(p.registry, stored.filesToDelete)
                        ShadowEvidenceWrite.PROMOTED
                    }
                    is RegistryOutcome.Refused -> {
                        log("AIMI_ML model $modelId stays in shadow: ${p.reason} ${p.detail}")
                        if (entry.state == ModelState.READY) ShadowEvidenceWrite.BACK_TO_SHADOW else ShadowEvidenceWrite.STILL_SHADOW
                    }
                }
                else                -> return ShadowEvidenceWrite.REFUSED
            }
            val old = entry.shadowEvidence
            val keepsState = result == ShadowEvidenceWrite.STILL_SHADOW || result == ShadowEvidenceWrite.STILL_READY
            if (keepsState && old != null && sameMeasures(old, evidence)) {
                log("AIMI_ML shadow evidence of $modelId not written: no new answer, the model stays ${entry.state}")
                return ShadowEvidenceWrite.UNCHANGED
            }
            if (result == ShadowEvidenceWrite.REJECTED_HYPO_VETO) {
                logError("AIMI_ML model $modelId rejected by the live hypo veto of its shadow phase: ${evidence.hypo}")
                stopInMemory(modelId, entry.artifactSha256)
            }
            when (commitCompareAndSwap(toWrite, read)) {
                Commit.WRITTEN     -> {
                    registryChanged()
                    log("AIMI_ML shadow evidence of $modelId written: $result, ${evidence.predictions} predictions")
                    return result
                }
                Commit.CHANGED     -> return@repeat
                Commit.NOT_WRITTEN -> return ShadowEvidenceWrite.NOT_SAVED
            }
        }
        return ShadowEvidenceWrite.NOT_SAVED
    }

    /**
     * True when [new] measured the same as [old]: same predictions, errors and hypo set. Only the end
     * of the evidence and the time it was recorded may differ. The evidence is computed again from
     * the same rows in the same order each time, so equal doubles are expected.
     */
    private fun sameMeasures(old: ShadowEvidence, new: ShadowEvidence): Boolean =
        old.predictions == new.predictions && old.modelMaeU == new.modelMaeU &&
            old.tfliteMaeU == new.tfliteMaeU && old.hypo == new.hypo

    /**
     * The ACTIVE model [model] gave the dose of the tick at [tickMs]: keeps it for the live hypo veto
     * (D7-14, D7-15). [usedU] is the value the host received, `min(value ; maxSMB)`; [baselineU] is
     * the TFLite value of the host for the same tick. The excess is
     * [HypoVetoRule.valueExcessU]. Memory work only.
     */
    fun recordActiveTick(model: LoadedModel, tickMs: Long, usedU: Double, maxSmbU: Double?, baselineU: Double) =
        recordActiveExcess(model, tickMs, HypoVetoRule.valueExcessU(usedU, maxSmbU, baselineU))

    companion object {

        const val HOST = HostModelKind.HOST_AIMI

        /** The same as [ServedModelHolder.ACTIVE_MAX_AGE_MS]. */
        const val ACTIVE_MAX_AGE_MS = ServedModelHolder.ACTIVE_MAX_AGE_MS
    }
}
