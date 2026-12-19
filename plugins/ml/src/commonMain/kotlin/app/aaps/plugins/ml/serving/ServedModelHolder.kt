// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimilearning.registry.DecisionBy
import app.aaps.plugins.aimilearning.registry.DecisionCode
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HypoVetoRule
import app.aaps.plugins.aimilearning.registry.HypoVetoSummary
import app.aaps.plugins.aimilearning.registry.ModelEntry
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.ModelPaths
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.ModelRole
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.aimilearning.registry.ObservedArtifact
import app.aaps.plugins.aimilearning.registry.ReadRegistry
import app.aaps.plugins.aimilearning.registry.RegistryFiles
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.registry.StoreRead
import app.aaps.plugins.aimilearning.registry.TickAnswer
import app.aaps.plugins.aimilearning.registry.TickModelSelector
import app.aaps.plugins.aimilearning.registry.VetoTick
import app.aaps.plugins.ml.MlHistorySource
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.kernel.ModelInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** One model file in memory: the verified bytes, what the kernel read from them, and their fingerprint. */
class LoadedModel(
    val modelId: String,
    val bytes: ByteArray,
    val info: ModelInfo,
    val fingerprint: String,
)

/**
 * What the tick reads: the registry and the models whose bytes were checked. Never changed after it
 * is made; the holder replaces it as a whole.
 *
 * - [activeBound]: the ACTIVE model of [registry] is the one turned on on this phone
 *   ([ActiveModelBinding]).
 * - [checkedAtMs]: when the registry was last read with success (also when it had not changed).
 */
class ModelSnapshot(
    val registry: ModelRegistry?,
    val models: Map<String, LoadedModel>,
    val activeBound: Boolean = false,
    val checkedAtMs: Long = Long.MIN_VALUE,
) {

    /** For [TickModelSelector.choose]. */
    val loadedFingerprints: Map<String, String> = models.mapValues { it.value.fingerprint }

    /**
     * Why the ACTIVE model must not answer at [nowMs], or null when it may:
     * - [BLOCK_NOT_BOUND]: the registry names an ACTIVE model that was not turned on on this phone;
     * - [BLOCK_STALE]: the last good read of the registry is [ServedModelHolder.ACTIVE_MAX_AGE_MS]
     *   old or more (the worker is stuck, or the storage fails): what this snapshot says may be false.
     */
    fun activeBlock(nowMs: Long): String? {
        if (!activeBound) return BLOCK_NOT_BOUND
        if (checkedAtMs == Long.MIN_VALUE) return BLOCK_STALE
        val age = nowMs - checkedAtMs
        if (age < 0 || age >= ServedModelHolder.ACTIVE_MAX_AGE_MS) return BLOCK_STALE
        return null
    }

    fun without(modelId: String) = ModelSnapshot(registry, models - modelId, activeBound, checkedAtMs)

    companion object {

        val EMPTY = ModelSnapshot(registry = null, models = emptyMap())
        const val BLOCK_NOT_BOUND = "not_bound"
        const val BLOCK_STALE = "stale"
    }
}

/** The registry for the status screen ([ServedModelHolder.readForStatus]). */
sealed interface RegistryStatus {

    /**
     * The registry was read. An empty [ModelRegistry.models] means "no model yet".
     * - [activeBound]: the ACTIVE model of [registry] is the one turned on on this phone.
     * - [activeServed]: the holder would give the ACTIVE model to the tick now. True only when the
     *   worker loaded the registry less than [ServedModelHolder.ACTIVE_MAX_AGE_MS] ago while serving
     *   (switch and plugin on), the ACTIVE model is bound, its checked bytes are in memory and it was
     *   not stopped for safety. Read from the file, it is always false: the file alone cannot say that
     *   the model is served.
     */
    data class Known(val registry: ModelRegistry, val activeBound: Boolean, val activeServed: Boolean) : RegistryStatus

    /** The registry file could not be read or decoded. Then no model is served. */
    data object NotReadable : RegistryStatus
}

/**
 * Keeps the models of one host in memory (spec 7 section 3) and does every file and registry action
 * of its serving path, off the tick. Used by `MlResidualModelHolder`, one instance per host (AIMI
 * and OpenAPS SMB, both RESIDUAL since spec 7 D7-18): each host has its own registry file, its own
 * private record ([ActiveModelBinding]) and its own instance. The shadow evidence writer is shared
 * ([writeShadowEvidence]); a subclass gives what its head mode stores ([EvidenceKind]) and checks
 * the facts of a model file ([factsProblem]).
 *
 * Why off the tick, with one tick of delay: the host contract says `predictValue` does no I/O and
 * never waits (spec 6 rule A12, the same for `adjust`). Reading a model file and checking its
 * SHA-256 takes milliseconds to tens of milliseconds on a slow phone and can block on storage. So
 * the tick only does [onTick] (a time check that may post a job) and [snapshot] (a memory read). All
 * work runs, one job at a time, on one coroutine of `scope`. Until the first load is done, the snapshot is empty: the tick gets
 * "no model" and the host keeps its own value (AIMI its UAM model value, OpenAPS SMB its own SMB),
 * which is today's behaviour. The price is that a new model starts to answer one loop run after its
 * registry changed.
 *
 * What a load does ([refresh]):
 * - reads the registry file; when its bytes have the same SHA-256 as at the last load, and no file
 *   is waiting for a new try, nothing more is done (the check runs at most every [CHECK_EVERY_MS],
 *   or at once after [registryChanged]);
 * - [RegistryFiles.loadWithHash]: a registry that cannot be read gives an empty snapshot (no model),
 *   never an empty registry that could be written over the real one;
 * - for the active model and the challenger: [RegistryFiles.readVerified]. A file whose bytes really
 *   do not match the registry goes to [RegistryMachine.verifyArtifact] (quarantine, and the D7-14
 *   automatic rollback when it was the active model), then [RegistryFiles.commit]. A file that is
 *   missing or could not be read this time is only not served, and is tried again at the next check;
 * - [AimiMlKernel.readModelInfo] once per file (a file already in memory with the same fingerprint is
 *   kept as it is); a file the kernel refuses, or whose facts do not match the registry, is not served.
 *
 * Safety rules for the ACTIVE model (the one that changes doses):
 * - it answers only when the registry names the model turned on on this phone ([ActiveModelBinding]);
 * - it answers only when the last good registry read is younger than [ACTIVE_MAX_AGE_MS];
 * - when the switch or the plugin is off ([onSwitchOff]), the snapshot is emptied and the registry
 *   hash forgotten, so the first tick after "on" never uses what was in memory before;
 * - a value that is not finite ([reportNonFinite]) and the live hypo veto ([recordActiveExcess],
 *   D7-14 and D7-15) take the model out of memory at once, on the tick or on the worker, so the next
 *   tick cannot use it even if the registry write later fails. The registry action (quarantine or
 *   `BASELINE_ONLY_AUDIT`, with the automatic rollback) runs as a job.
 *
 * Every registry write is a compare and swap on the bytes that were read ([RegistryFiles.commit]):
 * when another writer changed the file in between, the holder reads it again and decides again.
 * Inside this process, the worker, the user gestures, the shadow evaluation of the subclass and the
 * training ([commitTrainedModel]) write one at a time ([writeLock]).
 */
abstract class ServedModelHolder(
    /** The host of the registry, for example `HostModelKind.HOST_AIMI`. */
    protected val hostId: String,
    /** The head mode of the host. Only a model file of this head mode is served. */
    protected val headMode: HeadMode,
    /** The start of every log line, for example `AIMI_ML`. */
    private val logTag: String,
    store: () -> ModelFileStore,
    kernel: () -> AimiMlKernel,
    private val binding: ActiveModelBinding,
    private val history: MlHistorySource,
    scope: CoroutineScope,
    protected val now: () -> Long,
    protected val log: (String) -> Unit,
    protected val logError: (String) -> Unit,
    /**
     * Model ids to keep loaded although the registry no longer names them active or challenger: the
     * model of a direct trial, which a new challenger supersedes without deleting its file (spec 7
     * D7-19). Without this the trial would answer nothing and the screen would not say so.
     */
    private val keepLoadedIds: () -> Set<String> = { emptySet() },
) {

    /** Made on the worker at the first load: on Android the folder choice may touch the disk. */
    protected val store: ModelFileStore by lazy(store)

    /** Made on the worker at the first load: on Android it loads the native library. */
    protected val kernel: AimiMlKernel by lazy(kernel)

    private val lock = AapsLock()

    /**
     * Only one registry writer at a time in this process: a user gesture ([turnOnByUser],
     * [turnOffByUser]), the shadow evaluation of the subclass and the safety writes of the
     * worker ([commit], [stopActive]) take it around their read, check and write. The training takes
     * it around its check and write ([commitTrainedModel]). [RegistryFiles.commit] is a compare and swap made of two store
     * calls, so two writers of this process could still both pass the check; this lock closes that.
     * The compare and swap stays as the guard against a writer outside this lock.
     *
     * Never taken on the tick. Order: take it before [lock], never while holding [lock].
     */
    protected val writeLock = AapsLock()

    /**
     * Grows each time a user gesture changes the private record ([ActiveModelBinding]). A load reads
     * the record outside [lock]; when this number changed meanwhile, what it read may be old, so it
     * does not mark the ACTIVE model as bound ([publish], [markChecked]).
     */
    private var bindingGeneration = 0L
    private var current: ModelSnapshot = ModelSnapshot.EMPTY
    private var registryHash: String? = null
    private var lastCheckMs = Long.MIN_VALUE
    private var lastVetoAskMs = Long.MIN_VALUE
    private var forceReload = false

    /** False after [onSwitchOff] until the next [onTick]: a load that ends meanwhile is not published. */
    private var serving = false

    /** A model file was missing or could not be read: read the files again at the next check. */
    private var retryFiles = false

    /** The last registry problem written to the log, so the same problem is logged once. */
    private var loggedRegistryProblem: String? = null

    /** Models whose missing or unreadable file was already logged, so a retry every check does not flood the log. */
    private val loggedFileProblems = mutableSetOf<String>()

    /** Models stopped by a safety action in this process: model id to fingerprint. Never served again. */
    private val stopped = mutableMapOf<String, String>()

    /** Ticks where the ACTIVE model gave the dose, waiting for their 60 minutes of glucose. */
    private val activeTicks = ArrayDeque<ActiveTick>()

    private val jobs = Channel<Job>(Channel.UNLIMITED)

    /**
     * One tick of the ACTIVE model for the live hypo veto. [excessU] is the insulin the model added
     * on this tick, as the subclass reads it (AIMI: `min(value ; maxSMB) - UAM model`; OpenAPS SMB:
     * `a(t)`, spec 6 section 5.4).
     */
    private class ActiveTick(
        val modelId: String,
        val fingerprint: String,
        val tickMs: Long,
        val excessU: Double,
    )

    private sealed interface Job {
        data object Refresh : Job
        data object VetoOnly : Job
        data class NonFinite(val modelId: String, val fingerprint: String, val detail: String) : Job
    }

    protected enum class Commit { WRITTEN, CHANGED, NOT_WRITTEN }

    /**
     * What differs between the shadow evidence of two head modes, for [writeShadowEvidence]. The
     * VALUE head stores a `ShadowEvidence`, the RESIDUAL head a `ResidualShadowEvidence`.
     *
     * - [record]: the registry machine function that stores the evidence of a model;
     * - [stored]: the evidence already stored in a model entry, or null;
     * - [fromMs]: the shadow start the evidence was computed for;
     * - [predictions] and [hypo]: for the log only;
     * - [sameMeasures]: true when the new evidence measured the same as the stored one (only its end
     *   and the time it was recorded may differ).
     */
    protected class EvidenceKind<E : Any>(
        val record: (registry: ModelRegistry, modelId: String, evidence: E, nowMs: Long) -> RegistryOutcome,
        val stored: (ModelEntry) -> E?,
        val fromMs: (E) -> Long,
        val predictions: (E) -> Int,
        val hypo: (E) -> HypoVetoSummary,
        val sameMeasures: (old: E, new: E) -> Boolean,
    )

    init {
        scope.launch { work() }
    }

    /** The kernel, for the tick. Only touched once a snapshot holds a model, so after the first load. */
    fun kernelForTick(): AimiMlKernel = kernel

    /** On the tick, switch on: posts a load when one is due. Memory work only. */
    fun onTick(nowMs: Long) {
        val due = lock.withLock {
            serving = true
            val due = forceReload || lastCheckMs == Long.MIN_VALUE || nowMs - lastCheckMs >= CHECK_EVERY_MS || nowMs < lastCheckMs
            if (due) {
                lastCheckMs = nowMs
                forceReload = false
            }
            due
        }
        if (due) jobs.trySend(Job.Refresh)
    }

    /**
     * On the tick, switch or plugin off: forgets the models and the registry hash, so the first tick
     * after "on" answers no model and a fresh load reads the registry again. Memory work only.
     *
     * Ticks of the ACTIVE model that still wait for their glucose are kept: the live hypo veto still
     * runs for them (a job at most every [CHECK_EVERY_MS]), so a model that caused a low is stopped
     * even when the user turned the switch off just after.
     */
    fun onSwitchOff(nowMs: Long) {
        val askVeto = lock.withLock {
            serving = false
            current = ModelSnapshot.EMPTY
            registryHash = null
            lastCheckMs = Long.MIN_VALUE
            forceReload = false
            val due = activeTicks.isNotEmpty() &&
                (lastVetoAskMs == Long.MIN_VALUE || nowMs - lastVetoAskMs >= CHECK_EVERY_MS || nowMs < lastVetoAskMs)
            if (due) lastVetoAskMs = nowMs
            due
        }
        if (askVeto) jobs.trySend(Job.VetoOnly)
    }

    /** The models the tick may use. Memory read only. */
    fun snapshot(): ModelSnapshot = lock.withLock { current }

    /**
     * For the status screen: true when the native kernel of this build is loaded. The first call
     * makes the kernel (on Android it loads the native library): call it off the main thread and
     * never from the tick.
     */
    fun kernelAvailable(): Boolean = kernel.isAvailable

    /**
     * For the status screen: the registry as the holder sees it. Read only: it changes nothing in
     * the holder and writes nothing.
     *
     * When the worker read the registry with success less than [ACTIVE_MAX_AGE_MS] ago, the answer
     * comes from memory, and [RegistryStatus.Known.activeServed] uses the same rules as the tick
     * ([TickModelSelector.choose] and [ModelSnapshot.activeBlock]). Otherwise (switch off, no
     * load yet, or a stale load) the registry file is read with the same store and the same
     * [RegistryFiles.loadWithHash] as a load, and the ACTIVE model is never said to be served. This
     * may touch the disk: call it off the main thread and never from the tick.
     */
    fun readForStatus(nowMs: Long): RegistryStatus {
        val fresh = lock.withLock {
            val s = current
            val age = nowMs - s.checkedAtMs
            if (serving && s.registry != null && s.checkedAtMs != Long.MIN_VALUE && age >= 0 && age < ACTIVE_MAX_AGE_MS) s else null
        }
        if (fresh != null) {
            val registry = fresh.registry ?: return RegistryStatus.NotReadable
            val served = fresh.activeBlock(nowMs) == null &&
                TickModelSelector.choose(registry, hostId, headMode, fresh.loadedFingerprints).answer == TickAnswer.ACTIVE
            return RegistryStatus.Known(registry, activeBound = fresh.activeBound, activeServed = served)
        }
        val registry = runCatching { RegistryFiles.loadWithHash(store, hostId) }.getOrNull()?.registry ?: return RegistryStatus.NotReadable
        return RegistryStatus.Known(registry, activeBound = isBound(registry, binding.read()), activeServed = false)
    }

    /** Someone changed the registry (training, a gesture of the user): load it again at the next tick. */
    fun registryChanged() {
        lock.withLock { forceReload = true }
    }

    /**
     * The user turns on the READY model [modelId] (a gesture on the status screen, spec 7 section
     * 2.2). This reads files and writes the registry: call it off the main thread and never from the
     * tick. It holds [writeLock] the whole time, so no safety write of the worker runs in between.
     * Steps:
     * - reads the registry, checks that [modelId] is still READY;
     * - refuses while the ACTIVE model is stopped in memory but the registry does not say so yet
     *   ([safetyStopPending]): replacing that model now would write it as replaced by the user and
     *   lose its safety stop, and then it could be turned on again later;
     * - reads the model file and checks its fingerprint and size. When they do not match, the file is
     *   read once more, like a load does ([fileNotVerified]): one bad read is not damage, and gives
     *   [ModelGestureResult.FILE_NOT_READABLE]. Only a second read that still does not match stops the
     *   model (in memory, then [RegistryMachine.verifyArtifact] with `QUARANTINE_HASH`) and gives
     *   [ModelGestureResult.FILE_DAMAGED], or [ModelGestureResult.NOT_SAVED] when that write failed;
     * - a model stopped for safety in this process is never turned on;
     * - asks the kernel to read the file, and checks that its facts match the registry, so a file the
     *   engine cannot use is never turned on;
     * - [RegistryMachine.activateByUser] (it checks [app.aaps.plugins.aimilearning.registry.PromotionRule]
     *   again), then a compare and swap write. When another writer changed the registry in between,
     *   it starts again, at most [MAX_ROUNDS] times;
     * - writes the private record ([ActiveModelBinding]) with the id and fingerprint, then asks for a
     *   load at the next tick ([registryChanged]).
     *
     * The record is written after the registry: until then the new model is not bound, so it does
     * not answer. Never throws.
     */
    fun turnOnByUser(modelId: String): ModelGestureResult = writeLock.withLock {
        try {
            turnOn(modelId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("$logTag turn on of $modelId failed: ${e.message}")
            ModelGestureResult.NOT_SAVED
        }
    }

    private fun turnOn(modelId: String): ModelGestureResult {
        val path = ModelPaths.modelFile(hostId, modelId) ?: return ModelGestureResult.LIST_CHANGED
        repeat(MAX_ROUNDS) {
            val read = RegistryFiles.loadWithHash(store, hostId) ?: return ModelGestureResult.LIST_NOT_READABLE
            val entry = read.registry.byId(modelId)
            if (entry == null || entry.state != ModelState.READY) return ModelGestureResult.LIST_CHANGED
            if (safetyStopPending(read.registry)) {
                log("$logTag model $modelId not turned on: the active model was just stopped for safety, its write is not done yet")
                return ModelGestureResult.LIST_CHANGED
            }
            val bytes = (store.read(path) as? StoreRead.Found)?.value ?: return ModelGestureResult.FILE_NOT_READABLE
            val fingerprint = Sha256.fingerprint(bytes)
            val size = bytes.size.toLong()
            if (RegistryMachine.integrityProblem(entry, fingerprint, size) != null) {
                // Read once more, like a load: one bad read is not damage.
                val again = (store.read(path) as? StoreRead.Found)?.value
                val againFingerprint = again?.let { Sha256.fingerprint(it) }
                val problem =
                    if (again != null && againFingerprint != null) RegistryMachine.integrityProblem(entry, againFingerprint, again.size.toLong())
                    else null
                if (again == null || againFingerprint == null || problem == null) {
                    log("$logTag model $modelId not turned on: one read of its file did not match, nothing written; the user can try again")
                    return ModelGestureResult.FILE_NOT_READABLE
                }
                // Out of memory first, like a load. Not ACTIVE, so no automatic rollback is needed.
                stopInMemory(modelId, entry.artifactSha256)
                val outcome = RegistryMachine.verifyArtifact(read.registry, modelId, againFingerprint, again.size.toLong(), now())
                when (commit(outcome, read, "fingerprint of $modelId at turn on ($problem)")) {
                    Commit.CHANGED     -> return@repeat
                    Commit.WRITTEN     -> {
                        registryChanged()
                        return ModelGestureResult.FILE_DAMAGED
                    }
                    // Stopped in memory only: the list still says READY.
                    Commit.NOT_WRITTEN -> return ModelGestureResult.NOT_SAVED
                }
            }
            if (isStopped(entry)) {
                log("$logTag model $modelId not turned on: it was stopped for safety in this process")
                return ModelGestureResult.CHECKS_NOT_PASSED
            }
            if (!kernel.isAvailable) return ModelGestureResult.NO_ENGINE
            val engineProblem = when (val r = kernel.readModelInfo(bytes, hostId)) {
                is KernelResult.Ok     -> factsProblem(entry, r.value)?.let { "the file and the registry differ ($it)" }
                is KernelResult.Failed -> "kernel ${r.failure} ${r.message}"
            }
            if (engineProblem != null) {
                logError("$logTag model $modelId not turned on: $engineProblem")
                return ModelGestureResult.ENGINE_REFUSED
            }
            val outcome = RegistryMachine.activateByUser(read.registry, modelId, fingerprint, size, now())
            if (outcome !is RegistryOutcome.Applied) {
                val refused = outcome as RegistryOutcome.Refused
                log("$logTag model $modelId not turned on: ${refused.reason} ${refused.detail}")
                return turnOnRefusal(refused)
            }
            // Checked again just before the write: the kernel read above can take some time.
            if (safetyStopPending(read.registry)) {
                log("$logTag model $modelId not turned on: the active model was just stopped for safety, its write is not done yet")
                return ModelGestureResult.LIST_CHANGED
            }
            when (commitCompareAndSwap(outcome, read)) {
                Commit.WRITTEN     -> {
                    binding.write(BoundModel(modelId, entry.artifactSha256))
                    unbindInMemory()
                    registryChanged()
                    log("$logTag model $modelId turned on by the user")
                    return ModelGestureResult.DONE
                }
                Commit.CHANGED     -> return@repeat
                Commit.NOT_WRITTEN -> return ModelGestureResult.NOT_SAVED
            }
        }
        return ModelGestureResult.LIST_CHANGED
    }

    /**
     * The user turns off the ACTIVE model (a gesture on the status screen). The host then uses its
     * usual value. This writes the registry: call it off the main thread and never from the tick. It holds
     * [writeLock] the whole time. Steps:
     * - first, in memory, the ACTIVE model is no longer bound, so the next tick cannot use it, and
     *   the private record is cleared. This happens even when the registry write fails later. A load
     *   that read the old record meanwhile cannot mark it bound again ([bindingGeneration]);
     * - then [RegistryMachine.deactivate] by [DecisionBy.USER] (`BASELINE_ONLY_MANUAL`) on the model
     *   that is ACTIVE now, with a compare and swap write (at most [MAX_ROUNDS] tries). A model turned
     *   off this way is never brought back by the automatic rollback
     *   ([RegistryMachine.autoRollbackTarget]);
     * - when the ACTIVE model was just stopped for safety and that write is not done yet
     *   ([safetyStopPending]), nothing is written here: the safety write retires it, with its safety
     *   mark. The model is already not used on this phone.
     *
     * It turns off whatever model is ACTIVE when it runs, also one that an automatic rollback put
     * back after the screen was read: the user asked for no model. Never throws.
     */
    fun turnOffByUser(): ModelGestureResult = writeLock.withLock {
        unbindInMemory()
        try {
            try {
                binding.write(null)
            } finally {
                // Again after the write: a load that read the old record in between is not kept.
                unbindInMemory()
            }
            registryChanged()
            turnOff()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("$logTag turn off failed: ${e.message}")
            ModelGestureResult.OFF_LIST_NOT_SAVED
        }
    }

    private fun turnOff(): ModelGestureResult {
        repeat(MAX_ROUNDS) {
            val read = RegistryFiles.loadWithHash(store, hostId) ?: return ModelGestureResult.OFF_LIST_NOT_SAVED
            // Nothing is active (a safety stop came first): it is off already.
            if (read.registry.active == null) return ModelGestureResult.DONE
            if (safetyStopPending(read.registry)) {
                log("$logTag model turned off by the user; the safety write of the active model is not done yet, it will retire it")
                return ModelGestureResult.DONE
            }
            val outcome = RegistryMachine.deactivate(read.registry, DecisionBy.USER, now())
            if (outcome !is RegistryOutcome.Applied) {
                val refused = outcome as RegistryOutcome.Refused
                logError("$logTag turn off refused: ${refused.reason} ${refused.detail}")
                return ModelGestureResult.OFF_LIST_NOT_SAVED
            }
            when (commitCompareAndSwap(outcome, read)) {
                Commit.WRITTEN     -> {
                    registryChanged()
                    log("$logTag model turned off by the user")
                    return ModelGestureResult.DONE
                }
                Commit.CHANGED     -> return@repeat
                Commit.NOT_WRITTEN -> return ModelGestureResult.OFF_LIST_NOT_SAVED
            }
        }
        return ModelGestureResult.OFF_LIST_NOT_SAVED
    }

    /**
     * True when the ACTIVE model of [registry] was stopped for safety in this process
     * ([stopInMemory]) but the registry still names it ACTIVE: the safety write is waiting for
     * [writeLock], or it failed. A gesture must not write over that model then.
     */
    private fun safetyStopPending(registry: ModelRegistry): Boolean {
        val active = registry.active ?: return false
        return isStopped(active)
    }

    /**
     * After a gesture changed the private record: the ACTIVE model of the snapshot is no longer
     * bound, and [bindingGeneration] grows, so a load that read the record before the change does
     * not mark it bound again. Memory work only.
     */
    private fun unbindInMemory() {
        lock.withLock {
            bindingGeneration++
            val s = current
            current = ModelSnapshot(s.registry, s.models, activeBound = false, checkedAtMs = s.checkedAtMs)
        }
    }

    /**
     * Writes the registry of a user gesture or of the shadow evaluation of the subclass with
     * a compare and swap on the bytes of [read], under [writeLock].
     */
    protected fun commitCompareAndSwap(outcome: RegistryOutcome.Applied, read: ReadRegistry): Commit = writeLock.withLock {
        when {
            RegistryFiles.commit(store, outcome, read.contentSha256)      -> Commit.WRITTEN
            RegistryFiles.contentHash(store, hostId) != read.contentSha256 -> Commit.CHANGED
            else                                                          -> Commit.NOT_WRITTEN
        }
    }

    /**
     * For the shadow evaluation of the subclass: the challenger (SHADOW or READY) of the registry
     * file, or null when there is none or when the registry cannot be decoded. A store that fails
     * throws; the shadow evaluation logs it and tries again later. Read only. It touches the disk:
     * call it off the main thread and never from the tick.
     */
    fun readChallenger(): ModelEntry? = RegistryFiles.loadWithHash(store, hostId)?.registry?.challenger

    /**
     * The shadow evaluation of the subclass stores [evidence] for the challenger [modelId] and, when
     * the promotion rule of the head passes, makes it READY (spec 7 section 2.2). The holder stays
     * the only registry writer of its host: it holds [writeLock] from the read to the write, and the
     * write is a compare and swap. It touches the disk: call it off the main thread and never from
     * the tick. Never throws.
     *
     * Steps (at most [MAX_ROUNDS] times when another writer changed the registry in between):
     * - reads the registry. When [modelId] is no longer the challenger, or its shadow start is not
     *   the start of [evidence] (a new model replaced it while the evidence was computed), nothing
     *   is written ([ShadowEvidenceWrite.MOVED_ON]);
     * - [EvidenceKind.record]: stores the evidence. A live hypo veto event rejects the model
     *   (`HYPO_VETO_LIVE`, its file is deleted); a READY model whose evidence no longer passes goes
     *   back to SHADOW. Both rules are in the registry machine, not here;
     * - a model still in SHADOW: [RegistryMachine.promoteToReady]. When the rule does not pass, the
     *   evidence alone is written. Nothing here can make a model ACTIVE: only a gesture of the user
     *   does that ([turnOnByUser]);
     * - a rejected model leaves memory before the write, like the other safety actions;
     * - when no new answer changed what was measured and the model keeps its state, nothing is
     *   written ([ShadowEvidenceWrite.UNCHANGED]), so the registry is not rewritten every few hours
     *   while the switch is off. The stored end of the evidence then stays older; this never changes
     *   a decision, because a write that would change the state is always done.
     */
    protected fun <E : Any> writeShadowEvidence(modelId: String, evidence: E, kind: EvidenceKind<E>): ShadowEvidenceWrite = writeLock.withLock {
        try {
            writeEvidence(modelId, evidence, kind)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("$logTag shadow evidence of $modelId not saved: ${e.message}")
            ShadowEvidenceWrite.NOT_SAVED
        }
    }

    private fun <E : Any> writeEvidence(modelId: String, evidence: E, kind: EvidenceKind<E>): ShadowEvidenceWrite {
        repeat(MAX_ROUNDS) {
            val read = RegistryFiles.loadWithHash(store, hostId) ?: return ShadowEvidenceWrite.LIST_NOT_READABLE
            val entry = read.registry.byId(modelId)
            if (entry == null || entry.role != ModelRole.CHALLENGER || entry.shadowStartedAtMs != kind.fromMs(evidence)) {
                log("$logTag shadow evidence of $modelId not written: the model is no longer the challenger it was")
                return ShadowEvidenceWrite.MOVED_ON
            }
            val nowMs = now()
            val stored = when (val o = kind.record(read.registry, modelId, evidence, nowMs)) {
                is RegistryOutcome.Refused -> {
                    logError("$logTag shadow evidence of $modelId refused: ${o.reason} ${o.detail}")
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
                        log("$logTag model $modelId stays in shadow: ${p.reason} ${p.detail}")
                        if (entry.state == ModelState.READY) ShadowEvidenceWrite.BACK_TO_SHADOW else ShadowEvidenceWrite.STILL_SHADOW
                    }
                }
                else                -> return ShadowEvidenceWrite.REFUSED
            }
            val old = kind.stored(entry)
            val keepsState = result == ShadowEvidenceWrite.STILL_SHADOW || result == ShadowEvidenceWrite.STILL_READY
            if (keepsState && old != null && kind.sameMeasures(old, evidence)) {
                log("$logTag shadow evidence of $modelId not written: no new answer, the model stays ${entry.state}")
                return ShadowEvidenceWrite.UNCHANGED
            }
            if (result == ShadowEvidenceWrite.REJECTED_HYPO_VETO) {
                logError("$logTag model $modelId rejected by the live hypo veto of its shadow phase: ${kind.hypo(evidence)}")
                stopInMemory(modelId, entry.artifactSha256)
            }
            when (commitCompareAndSwap(toWrite, read)) {
                Commit.WRITTEN     -> {
                    registryChanged()
                    log("$logTag shadow evidence of $modelId written: $result, ${kind.predictions(evidence)} predictions")
                    return result
                }
                Commit.CHANGED     -> return@repeat
                Commit.NOT_WRITTEN -> return ShadowEvidenceWrite.NOT_SAVED
            }
        }
        return ShadowEvidenceWrite.NOT_SAVED
    }

    /**
     * For the training ([app.aaps.plugins.ml.training.MlTrainingWorker]): writes the registry that
     * adds a new challenger, with a compare and swap on the bytes the worker read ([readSha256]),
     * under [writeLock]. [RegistryFiles.commit] is a check followed by a write; without the lock the
     * shadow evaluation or a user gesture could write in between and one of the two writes would be
     * lost. True when written. Then call [registryChanged]. It touches the disk: never from the tick.
     */
    fun commitTrainedModel(outcome: RegistryOutcome.Applied, readSha256: String): Boolean = writeLock.withLock {
        RegistryFiles.commit(store, outcome, readSha256)
    }

    /**
     * The ACTIVE model [model] gave the dose of the tick at [tickMs]: keeps it for the live hypo veto
     * (D7-14, D7-15). [excessU] is the insulin the model added on this tick (see [ActiveTick]).
     * Memory work only; at most [VETO_KEEP_TICKS] ticks over [VETO_KEEP_MS] are kept.
     */
    protected fun recordActiveExcess(model: LoadedModel, tickMs: Long, excessU: Double) {
        lock.withLock {
            activeTicks.addLast(ActiveTick(model.modelId, model.fingerprint, tickMs, excessU))
            while (activeTicks.isNotEmpty() && (activeTicks.size > VETO_KEEP_TICKS || activeTicks.first().tickMs < tickMs - VETO_KEEP_MS)) {
                activeTicks.removeFirst()
            }
        }
    }

    /** How many ACTIVE ticks wait for the live hypo veto (for the status screen and the tests). */
    fun pendingVetoTicks(): Int = lock.withLock { activeTicks.size }

    /**
     * The ACTIVE model [model] gave a value that is not finite in production. Takes it out of memory
     * now, then quarantines it with `QUARANTINE_NONFINITE_PROD` and runs the automatic rollback of
     * D7-14, off the tick.
     */
    fun reportNonFinite(model: LoadedModel, detail: String) {
        stopInMemory(model.modelId, model.fingerprint)
        jobs.trySend(Job.NonFinite(model.modelId, model.fingerprint, detail))
    }

    private suspend fun work() {
        while (true) {
            val job = jobs.receive()
            try {
                when (job) {
                    Job.Refresh -> {
                        refresh(force = false)
                        checkLiveVeto()
                    }
                    Job.VetoOnly -> checkLiveVeto()
                    is Job.NonFinite -> quarantineNonFinite(job)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("$logTag model job failed: ${e.message}")
            }
        }
    }

    /** Loads the registry and the files again. A committed or refused change loads once more, at most [MAX_ROUNDS] times. */
    internal fun refresh(force: Boolean) {
        var forceThisRound = force
        repeat(MAX_ROUNDS) {
            if (!loadOnce(forceThisRound)) return
            forceThisRound = true
        }
    }

    /** One load. Returns true when the registry changed under it (then the caller loads again). */
    private fun loadOnce(force: Boolean): Boolean {
        val registryPath = ModelPaths.registryFile(hostId) ?: return false
        val hash = when (val raw = store.read(registryPath)) {
            is StoreRead.Found -> Sha256.fingerprint(raw.value)
            StoreRead.Missing -> RegistryFiles.ABSENT
            is StoreRead.Failed -> {
                publishEmpty()
                registryProblem("$logTag registry not readable: ${raw.reason}")
                return false
            }
        }
        val unchanged = lock.withLock { hash == registryHash && !retryFiles }
        if (!force && unchanged) {
            markChecked()
            return false
        }
        val read = RegistryFiles.loadWithHash(store, hostId)
        if (read == null) {
            publishEmpty()
            registryProblem("$logTag registry not known (cannot be read, decoded, or not consistent)")
            return false
        }
        registryProblem(null)
        lock.withLock { retryFiles = false }
        val registry = read.registry
        val previous = lock.withLock { current.models }
        val loaded = mutableMapOf<String, LoadedModel>()
        val alsoLoad = runCatching { keepLoadedIds() }.getOrDefault(emptySet()).mapNotNull { registry.byId(it) }
        for (entry in (listOfNotNull(registry.active, registry.challenger) + alsoLoad).distinctBy { it.modelId }) {
            if (entry.artifactDeletedAtMs != null || isStopped(entry)) continue
            val bytes = RegistryFiles.readVerified(store, entry)
            if (bytes == null) {
                if (fileNotVerified(read, entry) != Commit.NOT_WRITTEN) return true
                continue
            }
            val fingerprint = Sha256.fingerprint(bytes)
            val kept = previous[entry.modelId]?.takeIf { it.fingerprint == fingerprint }
            val model = kept ?: readInfo(entry, bytes, fingerprint) ?: continue
            loaded[entry.modelId] = model
            lock.withLock { loggedFileProblems.remove(entry.modelId) }
        }
        publish(registry, loaded, read.contentSha256)
        return false
    }

    /**
     * Asks the kernel to read the model file [bytes] of [entry] and checks its facts ([factsProblem]).
     * Null when the kernel refuses it or the facts differ; the reason is logged.
     */
    protected fun readInfo(entry: ModelEntry, bytes: ByteArray, fingerprint: String): LoadedModel? {
        val info = when (val r = kernel.readModelInfo(bytes, hostId)) {
            is KernelResult.Ok -> r.value
            is KernelResult.Failed -> {
                logError("$logTag model ${entry.modelId} not loaded: kernel ${r.failure} ${r.message}")
                return null
            }
        }
        val problem = factsProblem(entry, info)
        if (problem != null) {
            logError("$logTag model ${entry.modelId} not loaded: the file and the registry differ ($problem)")
            return null
        }
        log("$logTag model ${entry.modelId} loaded (${entry.state})")
        return LoadedModel(entry.modelId, bytes, info, fingerprint)
    }

    /** Null when what the kernel read from the file matches [entry] and this host, else what differs. */
    protected abstract fun factsProblem(entry: ModelEntry, info: ModelInfo): String?

    /**
     * The file of [entry] did not pass [RegistryFiles.readVerified]. It is read once more:
     * - missing, not readable, or now matching (the first read failed): a passing failure. The model
     *   is not served on this load and the files are read again at the next check, even when the
     *   registry did not change. Nothing is written.
     * - there with bytes that really do not match ([RegistryMachine.integrityProblem]): the model is
     *   stopped, then [RegistryMachine.verifyArtifact] quarantines it (with the automatic rollback
     *   when it was ACTIVE) and the registry is written.
     */
    private fun fileNotVerified(read: ReadRegistry, entry: ModelEntry): Commit {
        val path = ModelPaths.modelFile(hostId, entry.modelId) ?: return Commit.NOT_WRITTEN
        val bytes = (store.read(path) as? StoreRead.Found)?.value
        val fingerprint = bytes?.let { Sha256.fingerprint(it) }
        val problem = if (bytes != null && fingerprint != null) RegistryMachine.integrityProblem(entry, fingerprint, bytes.size.toLong()) else null
        if (bytes == null || fingerprint == null || problem == null) {
            val first = lock.withLock {
                retryFiles = true
                loggedFileProblems.add(entry.modelId)
            }
            if (first) log("$logTag model ${entry.modelId} not served: its file is missing or could not be read; tried again at each check")
            return Commit.NOT_WRITTEN
        }
        stopInMemory(entry.modelId, entry.artifactSha256)
        val rollback = if (entry.state == ModelState.ACTIVE) observeRollbackTarget(read.registry) else null
        val outcome = RegistryMachine.verifyArtifact(read.registry, entry.modelId, fingerprint, bytes.size.toLong(), now(), rollback)
        return commit(outcome, read, "fingerprint of ${entry.modelId} ($problem)")
    }

    private fun quarantineNonFinite(job: Job.NonFinite) {
        stopActive(job.modelId, job.fingerprint, "non-finite output of ${job.modelId}") { registry, rollback ->
            RegistryMachine.quarantine(registry, job.modelId, DecisionCode.QUARANTINE_NONFINITE_PROD, now(), detail = job.detail, rollback = rollback)
        }
        reloadAfterSafetyAction()
    }

    /**
     * The live hypo veto (spec 4 section 1 step 3, D7-14, D7-15) on the ACTIVE ticks kept by
     * [recordActiveExcess]. For a tick whose 60 minutes are over, the glucose of `(t ; t + 60 min]` is
     * read from the history; a reading below 70 mg/dL with an excess above 0.02 U (or not finite) is
     * a veto event ([HypoVetoRule.isVetoEvent]). Then the model leaves
     * memory at once, and the registry stops it (`BASELINE_ONLY_AUDIT`, by VETO) with the automatic
     * rollback to the previous model.
     *
     * A tick with no event is checked again until [VETO_LATE_READINGS_MS] after its horizon, so a CGM
     * reading that arrives late (backfill) is still seen. A history read that fails keeps the ticks.
     */
    private suspend fun checkLiveVeto() {
        val nowMs = now()
        val due = lock.withLock { activeTicks.filter { it.tickMs + HORIZON_MS <= nowMs } }
        if (due.isEmpty()) return
        val from = due.minOf { it.tickMs }
        val to = due.maxOf { it.tickMs } + HORIZON_MS
        val glucose = try {
            history.loadGlucose(fromMs = from, toMs = to)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logError("$logTag live hypo veto: glucose read failed, tried again later: ${e.message}")
            return
        }
        var event: Pair<ActiveTick, VetoTick>? = null
        for (tick in due) {
            val lowest = glucose
                .filter { it.timestamp > tick.tickMs && it.timestamp <= tick.tickMs + HORIZON_MS && it.valueMgdl.isFinite() }
                .minOfOrNull { it.valueMgdl }
            val veto = VetoTick(
                tickMs = tick.tickMs,
                excessU = tick.excessU,
                lowestBgNext60MinMgdl = lowest,
                horizonComplete = true,
            )
            if (HypoVetoRule.isVetoEvent(veto)) {
                event = tick to veto
                break
            }
        }
        lock.withLock {
            // Ticks with no event leave once late readings can no longer change them.
            activeTicks.removeAll { it in due && it.tickMs + HORIZON_MS + VETO_LATE_READINGS_MS <= nowMs }
        }
        val (tick, veto) = event ?: return
        val detail = "live hypo veto: tick ${veto.tickMs}, excess ${veto.excessU} U, lowest BG ${veto.lowestBgNext60MinMgdl} mg/dL in 60 min"
        logError("$logTag model ${tick.modelId} stopped: $detail")
        stopInMemory(tick.modelId, tick.fingerprint)
        stopActive(tick.modelId, tick.fingerprint, "live hypo veto of ${tick.modelId}") { registry, rollback ->
            RegistryMachine.deactivate(registry, DecisionBy.VETO, now(), detail = detail, rollback = rollback)
        }
        reloadAfterSafetyAction()
    }

    /**
     * Writes a safety action on the ACTIVE model [modelId] with the file [fingerprint]: reads the
     * registry, reads the file of the D7-14 rollback target, applies [action], commits. When another
     * writer changed the registry in between, it starts again (at most [MAX_ROUNDS] times). When the
     * registry already moved on (the model is no longer that ACTIVE model), nothing is written.
     * Holds [writeLock] from the read to the write, so no user gesture writes in between.
     */
    private fun stopActive(modelId: String, fingerprint: String, what: String, action: (ModelRegistry, ObservedArtifact?) -> RegistryOutcome) {
        writeLock.withLock {
            repeat(MAX_ROUNDS) {
                val read = RegistryFiles.loadWithHash(store, hostId)
                if (read == null) {
                    logError("$logTag $what: registry not known, the model stays stopped in memory only")
                    return
                }
                val entry = read.registry.byId(modelId)
                if (entry == null || entry.state != ModelState.ACTIVE || entry.artifactSha256 != fingerprint) {
                    log("$logTag $what: the registry already moved on, nothing to write")
                    return
                }
                val outcome = action(read.registry, observeRollbackTarget(read.registry))
                if (commit(outcome, read, what) != Commit.CHANGED) return
            }
            logError("$logTag $what: the registry kept changing, the model stays stopped in memory only")
        }
    }

    /** After a safety action: loads at once while serving, else at the first tick after "on". */
    private fun reloadAfterSafetyAction() {
        val now = lock.withLock {
            forceReload = true
            serving
        }
        if (now) refresh(force = true)
    }

    /** Reads the file of the D7-14 rollback target, before the safety action (see [RegistryMachine]). */
    private fun observeRollbackTarget(registry: ModelRegistry): ObservedArtifact? {
        val target = RegistryMachine.autoRollbackTarget(registry) ?: return null
        val path = ModelPaths.modelFile(hostId, target.modelId) ?: return null
        val bytes = (store.read(path) as? StoreRead.Found)?.value ?: return null
        return ObservedArtifact(target.modelId, Sha256.fingerprint(bytes), bytes.size.toLong())
    }

    /**
     * Writes [outcome], computed from [read], with a compare and swap on the bytes of [read].
     * - [Commit.WRITTEN]: written. When it was a safety stop of the ACTIVE model and that model was
     *   the one turned on here, the [binding] follows: the restored model, or none.
     * - [Commit.CHANGED]: not written, the file changed since [read]: read again.
     * - [Commit.NOT_WRITTEN]: refused, no change, or the write failed.
     *
     * Runs under [writeLock], so the compare and swap and the [binding] update are not mixed with a
     * user gesture.
     */
    private fun commit(outcome: RegistryOutcome, read: ReadRegistry, what: String): Commit = writeLock.withLock {
        when (outcome) {
            is RegistryOutcome.Refused -> {
                logError("$logTag safety action on $what refused: ${outcome.reason} ${outcome.detail}")
                Commit.NOT_WRITTEN
            }
            is RegistryOutcome.Applied -> when {
                outcome.registry == read.registry && outcome.filesToDelete.isEmpty() -> {
                    log("$logTag safety action on $what changes nothing, not written")
                    Commit.NOT_WRITTEN
                }
                RegistryFiles.commit(store, outcome, read.contentSha256) -> {
                    followBinding(read.registry, outcome)
                    log("$logTag safety action on $what written; automatic rollback: ${outcome.autoRollback}")
                    Commit.WRITTEN
                }
                RegistryFiles.contentHash(store, hostId) != read.contentSha256 -> {
                    log("$logTag safety action on $what not written: the registry changed meanwhile, read again")
                    Commit.CHANGED
                }
                else -> {
                    logError("$logTag safety action on $what NOT written; the model stays stopped in memory only")
                    Commit.NOT_WRITTEN
                }
            }
        }
    }

    /**
     * After a written safety stop of the ACTIVE model ([RegistryOutcome.Applied.autoRollback] set):
     * when the stopped model was the one turned on on this phone, the record names the restored
     * model, or nothing. A stopped model that was not turned on here leaves the record as it is, so
     * a foreign registry never gets a model turned on through a rollback.
     */
    private fun followBinding(before: ModelRegistry, outcome: RegistryOutcome.Applied) {
        if (outcome.autoRollback == null) return
        val stoppedActive = before.active ?: return
        val record = binding.read() ?: return
        if (record.modelId != stoppedActive.modelId || record.sha256 != stoppedActive.artifactSha256) return
        val restored = outcome.registry.active?.let { BoundModel(it.modelId, it.artifactSha256) }
        binding.write(restored)
        log("$logTag model turned on on this phone is now ${restored?.modelId ?: "none"}")
    }

    protected fun stopInMemory(modelId: String, fingerprint: String) {
        lock.withLock {
            stopped[modelId] = fingerprint
            current = current.without(modelId)
            activeTicks.removeAll { it.modelId == modelId }
        }
    }

    private fun isStopped(entry: ModelEntry): Boolean = lock.withLock { stopped[entry.modelId] == entry.artifactSha256 }

    private fun isBound(registry: ModelRegistry?, record: BoundModel?): Boolean {
        val active = registry?.active ?: return false
        return record != null && record.modelId == active.modelId && record.sha256 == active.artifactSha256
    }

    private fun publish(registry: ModelRegistry, models: Map<String, LoadedModel>, hash: String) {
        val generation = lock.withLock { bindingGeneration }
        val record = binding.read()
        val checkedAt = now()
        lock.withLock {
            // Switched off while the load ran: what was read is not published.
            if (!serving) return
            // A model stopped while the load ran is not put back.
            val kept = models.filterValues { stopped[it.modelId] != it.fingerprint }
            // A gesture changed the record while it was read: it may be old, so not bound now.
            val bound = generation == bindingGeneration && isBound(registry, record)
            current = ModelSnapshot(registry, kept, bound, checkedAt)
            registryHash = hash
        }
    }

    /** The registry did not change: the snapshot stays, with a new check time and the binding read again. */
    private fun markChecked() {
        val generation = lock.withLock { bindingGeneration }
        val record = binding.read()
        val checkedAt = now()
        lock.withLock {
            if (!serving || current.registry == null) return
            val s = current
            val bound = generation == bindingGeneration && isBound(s.registry, record)
            current = ModelSnapshot(s.registry, s.models, bound, checkedAt)
        }
    }

    private fun publishEmpty() {
        lock.withLock {
            current = ModelSnapshot.EMPTY
            registryHash = null
        }
    }

    /** Logs [problem] once, when it differs from the last one; null means "no problem now". */
    private fun registryProblem(problem: String?) {
        val changed = lock.withLock {
            val changed = loggedRegistryProblem != problem
            loggedRegistryProblem = problem
            changed
        }
        if (!changed) return
        if (problem != null) logError(problem) else log("$logTag registry readable again")
    }

    companion object {

        /** How often the tick asks for a registry check (one small file read and hash, off the tick). */
        const val CHECK_EVERY_MS = 5 * 60_000L

        /** The ACTIVE model answers only when the last good registry read is younger than this. */
        const val ACTIVE_MAX_AGE_MS = 2 * CHECK_EVERY_MS

        /** Spec 4: the hypo veto horizon, 60 minutes. */
        const val HORIZON_MS = HypoVetoRule.HORIZON_MIN * 60_000L

        /** A tick with no event is checked again for this long after its horizon (late CGM readings). */
        const val VETO_LATE_READINGS_MS = 15 * 60_000L

        /** ACTIVE ticks older than this (from the newest) are dropped. */
        const val VETO_KEEP_MS = 2 * 60 * 60_000L

        /** At most this many ACTIVE ticks are kept (two hours of 1-minute ticks, with a margin). */
        const val VETO_KEEP_TICKS = 256

        /** How many times a registry write is tried again when another writer changed the file in between. */
        const val MAX_ROUNDS = 3
    }
}
