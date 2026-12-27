// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.ModelPaths
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.NewChallenger
import app.aaps.plugins.aimilearning.registry.RegistryFiles
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.ResidualTrainingReference
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.registry.StoreRead
import app.aaps.plugins.aimilearning.training.TrainRunConfig
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import app.aaps.plugins.aimilearning.training.TrainingOutcome
import app.aaps.plugins.aimilearning.training.TrainingOutcomeKind
import app.aaps.plugins.aimilearning.training.TrainingOutcomeText
import app.aaps.plugins.aimilearning.training.TrainingRules
import app.aaps.plugins.aimilearning.training.TrainingSplit
import app.aaps.plugins.ml.MlRegimeEventSource
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.KernelFailure
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.kernel.ModelInfo
import app.aaps.plugins.ml.kernel.TrainRunId
import app.aaps.plugins.ml.kernel.TrainRunOutput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlin.concurrent.Volatile

/** Why a check did not start a run. Nothing is stored for these, and the next check tries again. */
enum class MlTrainingSkip {

    /** The plugin is off. */
    PLUGIN_OFF,

    /** The last run started less than 24 hours ago. */
    NOT_DUE,

    /** No native kernel in this build or on this platform: nothing can be trained. */
    KERNEL_MISSING,

    /**
     * A model in silent evaluation keeps its place ([TrainingRules.challengerKeepsItsPlace]): it is
     * younger than 14 days, it still waits for enough evidence, or it is READY since less than 7 days. This skip is kept in memory, so the registry is read
     * again at most every [MlTrainingWorker.HOLD_RECHECK_MS], not at every check.
     */
    CHALLENGER_IN_EVALUATION,

    /** A run is already going on. */
    ALREADY_RUNNING,

    /**
     * Spec 7 D7-19: an AIMI direct trial runs. A new model would replace the trial model (an older
     * challenger is rejected and its file deleted), so the training waits until the trial ends.
     */
    TRIAL_RUNNING,
}

/** The result of [MlTrainingWorker.runIfDue]. */
sealed interface MlTrainingCheck {

    data class Skipped(val reason: MlTrainingSkip) : MlTrainingCheck

    /** A run started. Its outcome was stored. */
    data class Ran(val outcome: TrainingOutcome) : MlTrainingCheck
}

/**
 * Trains a model of one [host] on the phone and adds it to the registry of that host as a SHADOW
 * challenger (spec 2 section 3, spec 7 section 7, lot C). A SHADOW model never changes a dose: its
 * answer is only recorded. Only a gesture of the user can turn a model on.
 *
 * Two hosts, one worker each, with their own stored state ([MlTrainingHost]). Both train RESIDUAL
 * models (spec 7 D7-18), each on the features of its own schema:
 * - [MlTrainingHost.AIMI]: from the AIMI RESIDUAL corpus (`aimi-uam-v1`), driven by the AIMI tick;
 * - [MlTrainingHost.OPENAPS_SMB]: from the RESIDUAL corpus (`aimi-smb-core-v1`), driven by the
 *   OpenAPS SMB tick.
 * The run also stores the training reference (median and mean of the labels) with the model, for
 * the shadow evaluation and the promotion rule.
 *
 * When it runs: [onTick] is called on each loop tick of the host (the periodic path both platforms
 * already have, the same that drives the model holders). On the tick it only compares two times and, at
 * most every [CHECK_EVERY_MS], posts [runIfDue] on [scope] (the IO dispatcher in the app). Nothing
 * heavy ever runs on the tick thread. The kernel trains on its own native thread; this class only
 * asks for its status every [pollEveryMs], with `delay`, so no thread is blocked while it waits.
 *
 * Rules:
 * - one run at a time (a [Mutex] here, and `BUSY` in the kernel);
 * - at most one run per 24 hours ([TrainingRules.isDue]), counted from the start of the last run,
 *   whatever its outcome: a refusal or a failure is never tried again in a tight loop;
 * - only when the plugin is on and the native kernel is there; else nothing is done and nothing is
 *   stored. The switch is read again during the run: when the plugin is turned off, the kernel run
 *   is cancelled and nothing is written or added ([TrainingOutcomeKind.PLUGIN_TURNED_OFF]);
 * - not while a challenger keeps its place ([TrainingRules.challengerKeepsItsPlace]: younger than
 *   14 days, still waiting for enough evidence, or READY since less than 7 days). While it waits,
 *   the registry is read at most every [HOLD_RECHECK_MS];
 * - the kernel run is stopped after [WALL_BUDGET_MS] (spec 2 section 3: 10 minutes of wall time,
 *   counted from the start of the kernel run; reading the data comes before and is not counted).
 *
 * A run: reads the samples of the last 90 days and the regime events, builds the corpus of the host
 * page by page ([MlTrainingHost.readCorpus], [readCorpusPages]), writes the run configuration
 * ([TrainRunConfig]), starts the kernel, waits, collects, reads the model back with the kernel
 * reader ([AimiMlKernel.readModelInfo], spec 7 section 7), writes the `.aimi` file, adds it with
 * [RegistryMachine.addChallenger] (a compare and swap write through [commitRegistry]), then calls
 * [onRegistryChanged]. Every end is stored as a
 * [TrainingOutcome] ([MlTrainingState.saveOutcome]) and written to the log with its kernel code.
 *
 * [commitRegistry] is the compare and swap write of the registry. In the app it is
 * [app.aaps.plugins.ml.residual.MlResidualModelHolder.commitTrainedModel] of the holder of the
 * host: it runs under the same lock as every other registry write of that host in this process, so no other
 * writer can write between the check of the bytes and the write.
 */
class MlTrainingWorker(
    private val samples: MlSampleStore,
    private val regimeEvents: MlRegimeEventSource,
    store: () -> ModelFileStore,
    kernel: () -> AimiMlKernel,
    private val state: MlTrainingState,
    private val isPluginEnabled: () -> Boolean,
    private val onRegistryChanged: () -> Unit,
    private val commitRegistry: (outcome: RegistryOutcome.Applied, readSha256: String) -> Boolean,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val newMasterSeed: () -> Long?,
    private val log: (String) -> Unit,
    private val logError: (String) -> Unit,
    private val pollEveryMs: Long = POLL_EVERY_MS,
    private val host: MlTrainingHost = MlTrainingHost.AIMI,
    /** The training log of the status screen ([MlTrainingLog]). */
    private val events: MlTrainingEvents = MlTrainingEvents { _, _ -> },
    /**
     * Spec 7 D7-19: true while a direct trial runs on this host. An automatic run waits for the end of
     * the trial; a run asked by the user goes on, because [protectedModelIds] keeps the file of the
     * model that is being tried.
     */
    private val trialRunning: () -> Boolean = { false },
    /**
     * The models that are served right now: the active one and the one of a direct trial. A new
     * challenger supersedes them in the registry but never deletes their file
     * (`RegistryMachine.addChallenger`), so a model the user is judging survives a training run.
     */
    private val protectedModelIds: () -> Set<String> = { emptySet() },
) {

    /** Made on the worker at the first run: on Android the folder choice may touch the disk. */
    private val store: ModelFileStore by lazy(store)

    /** Made on the worker at the first check: on Android it loads the native library. */
    private val kernel: AimiMlKernel by lazy(kernel)

    private val running = Mutex()

    @Volatile
    private var lastCheckMs = Long.MIN_VALUE

    /**
     * The challenger hold, kept in memory: from [holdSetAtMs] until [holdCheckAfterMs] a check skips
     * without touching the disk. Read and written only in [check], under [running].
     */
    private var holdSetAtMs = Long.MIN_VALUE
    private var holdCheckAfterMs = Long.MIN_VALUE

    /**
     * How the corpus of the run in progress was cut ([splitText]), or null before it is known. Added
     * to the detail of every outcome of that run, so the screen can show it whatever the result was.
     * Written only under [running].
     */
    private var lastSplitText: String? = null

    /**
     * Why rows were left out of the corpus of the run in progress, or null before it is read.
     *
     * Kept beside [lastSplitText] and added by [outcome] for the same reason: it was written only on
     * the NOT_ENOUGH_DATA path and in the start log, so a run the kernel refused stored the numbers
     * of the refusal and not one word about the rows that never reached it. That is the one thing a
     * person needs to know when a run keeps failing.
     */
    private var lastLeftOut: String? = null

    /**
     * The reason of the last check that did not start a run, or null after a run. A skip is written to
     * the log and to [events] only when its reason changes, so a check every 5 minutes does not fill
     * them. Read and written only under [running].
     */
    private var lastSkip: MlTrainingSkip? = null

    /** On the loop tick of the host: posts a check at most every [CHECK_EVERY_MS]. Memory work only. */
    fun onTick(nowMs: Long) {
        if (running.isLocked || !isPluginEnabled()) return
        val last = lastCheckMs
        if (last != Long.MIN_VALUE && nowMs >= last && nowMs - last < CHECK_EVERY_MS) return
        lastCheckMs = nowMs
        scope.launch {
            try {
                runIfDue()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("${host.logName} check failed: ${e.message}")
            }
        }
    }

    /** Runs one training when it is due. Off the tick only. */
    suspend fun runIfDue(): MlTrainingCheck = runLocked(manual = false)

    /**
     * The "train now" button of the status screen: the same run as [runIfDue], without the wait of
     * 24 hours, without the wait of a model in silent evaluation, and during a direct trial. The
     * plugin must be on, the kernel must be there, and the data must be enough.
     *
     * The model in silent evaluation is replaced, which is what training means. A model that is being
     * served keeps its file ([protectedModelIds]), so a direct trial goes on with the model the user
     * is judging. The new model is a SHADOW challenger like any other: it changes no dose. The run
     * counts as the run of the day. Off the main thread only.
     */
    suspend fun runNow(): MlTrainingCheck {
        events.add(host.hostId, "Training asked by the user")
        return runLocked(manual = true)
    }

    private suspend fun runLocked(manual: Boolean): MlTrainingCheck {
        if (!running.tryLock()) {
            if (manual) events.add(host.hostId, "No run: ${MlTrainingSkip.ALREADY_RUNNING}")
            return MlTrainingCheck.Skipped(MlTrainingSkip.ALREADY_RUNNING)
        }
        try {
            val result = check(manual)
            note(result, manual)
            return result
        } finally {
            running.unlock()
        }
    }

    /** Writes a skip when its reason changed (or always for a manual run), and clears it after a run. Under [running]. */
    private fun note(result: MlTrainingCheck, manual: Boolean) {
        when (result) {
            is MlTrainingCheck.Ran     -> lastSkip = null
            is MlTrainingCheck.Skipped -> {
                if (!manual && result.reason == lastSkip) return
                lastSkip = result.reason
                val text = "No run: ${result.reason}${skipDetail(result.reason)}"
                log("${host.logName} $text")
                events.add(host.hostId, text)
            }
        }
    }

    /** A few words on when the skip ends, for the log. */
    private fun skipDetail(reason: MlTrainingSkip): String {
        val t = now()
        return when (reason) {
            MlTrainingSkip.NOT_DUE                  -> " (next run in ${duration(state.lastStartMs() + TrainingRules.MIN_INTERVAL_MS - t)})"
            MlTrainingSkip.CHALLENGER_IN_EVALUATION -> " (a model in silent evaluation keeps its place, checked again in ${duration(holdCheckAfterMs - t)})"
            MlTrainingSkip.KERNEL_MISSING           -> " (no model engine in this app build)"
            else                                    -> ""
        }
    }

    private suspend fun check(manual: Boolean): MlTrainingCheck {
        if (!isPluginEnabled()) return MlTrainingCheck.Skipped(MlTrainingSkip.PLUGIN_OFF)
        // A run asked by the user is not stopped by the trial or by the hold: the file of a model that
        // is served is kept ([protectedModelIds]), so nothing the user is judging is lost.
        if (trialRunning() && !manual) return MlTrainingCheck.Skipped(MlTrainingSkip.TRIAL_RUNNING)
        val startMs = now()
        if (!manual && !TrainingRules.isDue(startMs, state.lastStartMs())) return MlTrainingCheck.Skipped(MlTrainingSkip.NOT_DUE)
        // A clock that went back ends the hold early: the registry is then read again.
        if (!manual && startMs >= holdSetAtMs && startMs < holdCheckAfterMs) return MlTrainingCheck.Skipped(MlTrainingSkip.CHALLENGER_IN_EVALUATION)
        if (!kernel.isAvailable) return MlTrainingCheck.Skipped(MlTrainingSkip.KERNEL_MISSING)
        val registry = RegistryFiles.loadWithHash(store, host.hostId)?.registry
        if (!manual && registry != null && TrainingRules.challengerKeepsItsPlace(registry, startMs)) {
            // Read the registry again at the latest end of the hold, or sooner, so a challenger that
            // is removed, rejected or found not better in between does not stop the training longer.
            val holdEnd = TrainingRules.challengerHoldEndsAtMs(registry) ?: startMs
            holdSetAtMs = startMs
            holdCheckAfterMs = minOf(holdEnd, startMs + HOLD_RECHECK_MS)
            return MlTrainingCheck.Skipped(MlTrainingSkip.CHALLENGER_IN_EVALUATION)
        }
        // From here the run counts, whatever happens next: at most one run per 24 hours.
        state.saveLastStartMs(startMs)
        lastSplitText = null
        lastLeftOut = null
        val outcome = try {
            train(startMs, registry)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            outcome(startMs, TrainingOutcomeKind.INTERNAL_ERROR, detail = e.message ?: e::class.simpleName.orEmpty())
        }
        state.saveOutcome(outcome)
        // For the AIMI report: the status log keeps 60 events, this keeps every run of the last half year.
        runCatching { TrainingRunJournal.append(store, host.hostId, outcome) }
        val line = "${outcome.kind} code=${outcome.failureCode ?: "-"} model=${outcome.modelId ?: "-"} rows=${outcome.corpusRows ?: "-"} ${outcome.detail}"
        val text = "${host.logName} $line"
        if (outcome.isSuccess) log(text) else logError(text)
        events.add(host.hostId, "End: $line")
        return MlTrainingCheck.Ran(outcome)
    }

    private suspend fun train(startMs: Long, registry: ModelRegistry?): TrainingOutcome {
        if (registry == null) return outcome(startMs, TrainingOutcomeKind.REGISTRY_NOT_READABLE, detail = "the registry of ${host.hostId} cannot be read")
        val seed = state.masterSeed() ?: newMasterSeed()?.also { state.saveMasterSeed(it) }
            ?: return outcome(startMs, TrainingOutcomeKind.NO_SEED, detail = "no secure random number on this phone")
        val fromMs = startMs - TrainingRules.WINDOW_MS
        val corpus = try {
            host.readCorpus(samples, regimeEvents, fromMs, startMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return outcome(startMs, TrainingOutcomeKind.DATA_NOT_READ, detail = e.message.orEmpty())
        }
        val labelled = corpus.labelledRows
        // Why rows are not in the corpus, by reason: kept in the stored detail (shown on the status
        // screen) and in the log, so a run with too few rows says what took them.
        val leftOut = corpus.leftOut.toString().ifEmpty { "-" }
        // The kernel keeps the last 7 days aside and cuts the rest (TrainingSplit): 2000 rows are not
        // enough on their own. A run the kernel would refuse for its split is not started.
        val split = TrainingSplit.estimate(corpus.rowTimesMs, startMs, corpus.rowNative, corpus.rowRegimeIds, corpus.rowIncoherent)
        lastSplitText = splitText(split)
        lastLeftOut = leftOut
        if (!TrainingRules.enoughRows(labelled) || !split.enough) {
            // The split and the left-out reasons are added by `outcome`, which composes every detail.
            return outcome(startMs, TrainingOutcomeKind.NOT_ENOUGH_DATA, corpusRows = labelled)
        }
        val reference = corpus.residualReference
        if (host.headMode == HeadMode.RESIDUAL && reference == null) {
            // Without the reference the shadow evaluation could never judge the model.
            return outcome(startMs, TrainingOutcomeKind.NOT_ENOUGH_DATA, corpusRows = labelled, detail = "no row counts for the training reference")
        }
        val version = TrainingRules.nextModelVersion(registry)
        val config = TrainRunConfig(
            masterSeed = seed,
            tEndMs = startMs,
            teacherModelVersion = version,
            createdAtMs = startMs,
            parentModelId = TrainingRules.parentModelId(registry),
            baselineFormulaVersion = host.baselineFormulaVersion,
        )
        val configBytes = config.encode()
            ?: return outcome(startMs, TrainingOutcomeKind.CONFIG_NOT_VALID, corpusRows = labelled, detail = config.problem().orEmpty())
        // Reading the data can take a while: the user may have turned the plugin off meanwhile.
        if (!isPluginEnabled()) return pluginTurnedOff(startMs, labelled)
        val runId = when (val r = kernel.trainStart(corpus.bytes, configBytes)) {
            is KernelResult.Ok -> r.value
            is KernelResult.Failed -> return kernelFailed(startMs, r, labelled)
        }
        log("${host.logName} run ${runId.hex()} started on $labelled rows, model version $version. $LEFT_OUT_MARKER$leftOut")
        events.add(host.hostId, "Start: run ${runId.hex()} on $labelled rows, model version $version. ${splitText(split)} $LEFT_OUT_MARKER$leftOut")
        val output = when (val r = waitAndCollect(runId, now())) {
            null -> return pluginTurnedOff(startMs, labelled)
            is KernelResult.Ok -> r.value
            is KernelResult.Failed -> return kernelFailed(startMs, r, labelled)
        }
        // The numbers of the kernel journal say why the run ended: kept first in the stored detail.
        val kernelLine = KernelJournalSummary.of(output.journal)
        kernelLine?.let { events.add(host.hostId, it) }
        output.failure?.let { failure ->
            return outcome(
                startMs, TrainingOutcomeKind.KERNEL_FAILED, failureCode = failure.name, corpusRows = labelled,
                detail = listOfNotNull(kernelLine, output.message).joinToString(" "),
            )
        }
        val model = output.model
            ?: return outcome(startMs, TrainingOutcomeKind.KERNEL_FAILED, failureCode = KernelFailure.INTERNAL.name, corpusRows = labelled, detail = "no model")
        val info = when (val r = kernel.readModelInfo(model, host.hostId)) {
            is KernelResult.Ok -> r.value
            is KernelResult.Failed -> return outcome(
                startMs, TrainingOutcomeKind.MODEL_NOT_ACCEPTED, failureCode = r.failure.name, corpusRows = labelled, detail = r.message,
            )
        }
        infoProblem(info, model, version)?.let {
            return outcome(startMs, TrainingOutcomeKind.MODEL_NOT_ACCEPTED, corpusRows = labelled, detail = it)
        }
        val modelId = TrainingRules.modelIdOf(info.modelVersion, runId.hex())
            ?: return outcome(startMs, TrainingOutcomeKind.MODEL_NOT_ACCEPTED, corpusRows = labelled, detail = "no valid model id")
        if (!isPluginEnabled()) return pluginTurnedOff(startMs, labelled)
        return register(startMs, modelId, model, info, labelled, reference)
    }

    /**
     * Waits for the end of the run, then collects it. [runStartMs] is when the kernel run started.
     *
     * After [WALL_BUDGET_MS] the run is asked to stop (it then ends with `BUDGET_EXCEEDED`). When it
     * still runs [CANCEL_GRACE_MS] later, it is given up without a collect. The kernel then says
     * `BUSY` to a new start only while that run is still working; once it has stopped, the next
     * start drops it (`rust/aimi-ml/aimi-ml-train/src/runner.rs`, `Runner.start`).
     *
     * Null when the plugin was turned off during the run: the run was asked to stop and is not
     * collected.
     */
    private suspend fun waitAndCollect(runId: TrainRunId, runStartMs: Long): KernelResult<TrainRunOutput>? {
        var cancelAskedMs: Long? = null
        try {
            while (true) {
                delay(pollEveryMs)
                when (val status = kernel.trainStatus(runId)) {
                    is KernelResult.Failed -> return status
                    is KernelResult.Ok -> if (!status.value.running) return kernel.trainCollect(runId)
                }
                if (!isPluginEnabled()) {
                    log("${host.logName} run ${runId.hex()}: the plugin was turned off, the run is cancelled")
                    kernel.trainCancel(runId)
                    return null
                }
                val t = now()
                val asked = cancelAskedMs
                if (asked == null && t - runStartMs >= WALL_BUDGET_MS) {
                    logError("${host.logName} run ${runId.hex()} is over its time budget: asked to stop")
                    kernel.trainCancel(runId)
                    cancelAskedMs = t
                } else if (asked != null && t - asked >= CANCEL_GRACE_MS) {
                    return KernelResult.Failed(KernelFailure.BUDGET_EXCEEDED, "the run did not stop after it was asked to")
                }
            }
        } catch (e: CancellationException) {
            // The app stops this work: the native run is asked to stop too.
            kernel.trainCancel(runId)
            throw e
        }
    }

    /** Null when [info] is the model this run asked for, else why not. */
    private fun infoProblem(info: ModelInfo, model: ByteArray, version: Long): String? = when {
        info.hostId != host.hostId -> "host ${info.hostId}"
        info.headMode != host.headMode -> "head mode ${info.headMode}"
        info.artifactSha256 != Sha256.fingerprint(model) -> "fingerprint"
        info.artifactSizeBytes != model.size.toLong() -> "size"
        info.modelVersion != version -> "model version ${info.modelVersion}, expected $version"
        else -> null
    }

    /**
     * Writes the model file, then adds the model to the registry with a compare and swap. The
     * registry decision is made first, so a model the registry refuses is never written. When the
     * registry changed in between, it is read again and decided again (at most [MAX_ROUNDS] times).
     * A file written for a model the registry does not know in the end is deleted again.
     * [reference] is stored with a RESIDUAL model ([NewChallenger.trainingReference]).
     */
    private fun register(startMs: Long, modelId: String, model: ByteArray, info: ModelInfo, rows: Int, reference: ResidualTrainingReference?): TrainingOutcome {
        val path = ModelPaths.modelFile(host.hostId, modelId)
            ?: return outcome(startMs, TrainingOutcomeKind.MODEL_NOT_ACCEPTED, modelId = modelId, corpusRows = rows, detail = "no valid file path")
        val challenger = NewChallenger(
            modelId = modelId,
            schemaId = info.schemaId,
            headMode = info.headMode,
            modelVersion = info.modelVersion,
            formatVersion = info.formatVersion,
            trainingRunId = info.trainingRunId,
            datasetFingerprint = info.datasetFingerprint,
            artifactSha256 = info.artifactSha256,
            artifactSizeBytes = info.artifactSizeBytes,
            blockMask = info.blockMask,
            stepsMissingPermille = info.stepsMissingPermille,
            trainingReference = if (info.headMode == HeadMode.RESIDUAL) reference else null,
        )
        var fileWritten = false
        repeat(MAX_ROUNDS) {
            val read = RegistryFiles.loadWithHash(store, host.hostId)
            if (read == null) {
                if (fileWritten) removeIfUnknown(path, modelId)
                return outcome(startMs, TrainingOutcomeKind.REGISTRY_NOT_READABLE, modelId = modelId, corpusRows = rows, detail = "the registry of ${host.hostId} cannot be read")
            }
            val protected = runCatching { protectedModelIds() }.getOrDefault(emptySet())
            when (val decision = RegistryMachine.addChallenger(read.registry, challenger, now(), protected)) {
                is RegistryOutcome.Refused -> {
                    if (fileWritten) removeIfUnknown(path, modelId)
                    return outcome(
                        startMs, TrainingOutcomeKind.REGISTRY_REFUSED, failureCode = decision.reason.name, modelId = modelId,
                        corpusRows = rows, detail = decision.detail,
                    )
                }

                is RegistryOutcome.Applied -> {
                    if (!fileWritten) {
                        if (!isPluginEnabled()) return pluginTurnedOff(startMs, rows)
                        if (!writeVerified(path, model, info.artifactSha256)) {
                            store.delete(path)
                            return outcome(startMs, TrainingOutcomeKind.FILE_NOT_WRITTEN, modelId = modelId, corpusRows = rows, detail = "the model file could not be written")
                        }
                        fileWritten = true
                    }
                    if (!isPluginEnabled()) {
                        removeIfUnknown(path, modelId)
                        return pluginTurnedOff(startMs, rows)
                    }
                    if (commitRegistry(decision, read.contentSha256)) {
                        onRegistryChanged()
                        return outcome(startMs, TrainingOutcomeKind.MODEL_ADDED, modelId = modelId, corpusRows = rows, detail = "added as a SHADOW challenger")
                    }
                    if (RegistryFiles.contentHash(store, host.hostId) == read.contentSha256) {
                        removeIfUnknown(path, modelId)
                        return outcome(startMs, TrainingOutcomeKind.FILE_NOT_WRITTEN, modelId = modelId, corpusRows = rows, detail = "the registry could not be written")
                    }
                    // Another writer changed the registry in between: read it again and decide again.
                }
            }
        }
        if (fileWritten) removeIfUnknown(path, modelId)
        return outcome(startMs, TrainingOutcomeKind.FILE_NOT_WRITTEN, modelId = modelId, corpusRows = rows, detail = "the registry kept changing")
    }

    /** Writes [bytes] to [path] and reads them back: true only when the file holds [sha256]. */
    private fun writeVerified(path: String, bytes: ByteArray, sha256: String): Boolean {
        if (!store.writeAtomically(path, bytes)) return false
        val back = (store.read(path) as? StoreRead.Found)?.value ?: return false
        return Sha256.fingerprint(back) == sha256
    }

    /** Deletes the file of [modelId] unless a readable registry knows the model (then the file is its file). */
    private fun removeIfUnknown(path: String, modelId: String) {
        val registry = RegistryFiles.loadWithHash(store, host.hostId)?.registry ?: return
        if (registry.byId(modelId) == null) store.delete(path)
    }

    private fun pluginTurnedOff(atMs: Long, rows: Int): TrainingOutcome =
        outcome(atMs, TrainingOutcomeKind.PLUGIN_TURNED_OFF, corpusRows = rows, detail = "the plugin was turned off during the run")

    private fun kernelFailed(atMs: Long, failed: KernelResult.Failed, rows: Int): TrainingOutcome =
        outcome(atMs, TrainingOutcomeKind.KERNEL_FAILED, failureCode = failed.failure.name, corpusRows = rows, detail = failed.message)

    private fun outcome(
        atMs: Long,
        kind: TrainingOutcomeKind,
        failureCode: String? = null,
        modelId: String? = null,
        corpusRows: Int? = null,
        detail: String = "",
    ): TrainingOutcome {
        // Every outcome of a run that read the corpus carries how it was cut and why rows were left
        // out, so the screen can say what the training learned from, and not only when there was too
        // little data. The order is the order of usefulness, because `cleanDetail` keeps the head:
        // first what this outcome has to say, then the reasons rows were dropped, then the split.
        val leftOut = lastLeftOut
            ?.takeIf { !detail.contains(LEFT_OUT_MARKER) }
            ?.let { "$LEFT_OUT_MARKER$it" }
        val split = lastSplitText?.takeIf { !detail.contains(SPLIT_MARKER) }
        val full = listOfNotNull(detail.takeIf { it.isNotEmpty() }, leftOut, split).joinToString(" ")
        return TrainingOutcome(atMs, kind, failureCode, modelId, corpusRows, TrainingOutcomeText.cleanDetail(full))
    }

    companion object {

        /** Starts the split part of a stored detail ([splitText]); the status screen reads what follows it. */
        const val SPLIT_MARKER = "Split: "

        /**
         * [split] as `Split: train=680/1500 val=170/400 heldout=2020 missing=1320 readyAt=1796...`
         * (`readyAt` only when it is known). After a profile change (spec 7 D7-17) it ends with
         * `since=1796... old=520 oldOut=0 washout=72`. Read back by the status screen ([parseSplit]).
         */
        fun splitText(split: TrainingSplit): String = buildString {
            append(SPLIT_MARKER)
            append("train=${split.trainRows}/${TrainRunConstants.MIN_TRAIN_ROWS} ")
            append("val=${split.validationRows}/${TrainRunConstants.MIN_VALIDATION_ROWS} ")
            append("heldout=${split.heldoutRows} missing=${split.missingRows}")
            append(" regimes=${split.regimeCount} cur=${split.currentRegimeRows}")
            split.readyAtMs?.let { append(" readyAt=$it") }
            split.currentRegimeSinceMs?.let {
                append(" since=$it old=${split.oldRegimeTrainRows} oldOut=${split.oldRegimeLeftOutRows} washout=${split.washoutRows}")
            }
        }

        /** The numbers [splitText] wrote in [detail], or null when there are none. */
        fun parseSplit(detail: String): StoredSplit? {
            val part = detail.substringAfter(SPLIT_MARKER, missingDelimiterValue = "")
            if (part.isEmpty()) return null
            val fields = part.split(' ').mapNotNull { word ->
                val key = word.substringBefore('=', missingDelimiterValue = "")
                if (key.isEmpty()) null else key to word.substringAfter('=')
            }.toMap()
            val train = fields["train"]?.substringBefore('/')?.toIntOrNull() ?: return null
            val validation = fields["val"]?.substringBefore('/')?.toIntOrNull() ?: return null
            val heldout = fields["heldout"]?.toIntOrNull() ?: return null
            return StoredSplit(
                train, validation, heldout, fields["missing"]?.toIntOrNull() ?: 0, fields["readyAt"]?.toLongOrNull(),
                currentRegimeSinceMs = fields["since"]?.toLongOrNull(),
                oldRegimeTrainRows = fields["old"]?.toIntOrNull() ?: 0,
                oldRegimeLeftOutRows = (fields["oldOut"]?.toIntOrNull() ?: 0) + (fields["washout"]?.toIntOrNull() ?: 0),
                regimeCount = fields["regimes"]?.toIntOrNull() ?: 1,
                currentRegimeRows = fields["cur"]?.toIntOrNull() ?: 0,
            )
        }

        /** [ms] as `13 h 10 min`, or `0 min` when it is over. */
        private fun duration(ms: Long): String {
            val minutes = (ms.coerceAtLeast(0L) + 59_999L) / 60_000L
            return if (minutes >= 60L) "${minutes / 60L} h ${minutes % 60L} min" else "$minutes min"
        }

        /** How often the tick may post a check (a few setting reads, off the tick). */
        const val CHECK_EVERY_MS = 5L * 60_000L

        /** How often the status of a running run is read. */
        const val POLL_EVERY_MS = 5_000L

        /** Spec 2 section 3: a run gets 10 minutes of wall time, then it is asked to stop. */
        const val WALL_BUDGET_MS = 10L * 60_000L

        /** After the stop request, how long the run may take to end before it is given up. */
        const val CANCEL_GRACE_MS = 2L * 60_000L

        /**
         * While a challenger keeps its place, how often a check may read the registry again. The hold
         * itself lasts days; reading once an hour (instead of every [CHECK_EVERY_MS]) still sees a
         * challenger that was removed, rejected or found not better in between.
         */
        const val HOLD_RECHECK_MS = 60L * 60_000L

        private const val MAX_ROUNDS = 3
    }
}

/**
 * The split numbers of a run that stopped for its split, read back from the stored detail
 * ([MlTrainingWorker.parseSplit]). [readyAtMs] is when the missing rows are expected, or null.
 */
data class StoredSplit(
    val trainRows: Int,
    val validationRows: Int,
    val heldoutRows: Int,
    val missingRows: Int,
    val readyAtMs: Long?,
    /** First row of the current profile when an older profile is in the window (spec 7 D7-17), else null. */
    val currentRegimeSinceMs: Long? = null,
    /** Rows of the older profiles the training learns from. */
    val oldRegimeTrainRows: Int = 0,
    /** Rows of the older profiles not used, the 6 hours after each change included. */
    val oldRegimeLeftOutRows: Int = 0,
    /** How many profiles the 90-day window holds, 1 when it never changed by 10 % or more. */
    val regimeCount: Int = 1,
    /** Labelled rows of the current profile, before any cut. */
    val currentRegimeRows: Int = 0,
)
