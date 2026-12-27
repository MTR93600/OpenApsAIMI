// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.data.time.systemUtcOffsetAt
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.aps.ml.MlSmbAdjuster
import app.aaps.core.interfaces.aps.ml.MlSmbAdjustment
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.aps.ml.MlSmbValue
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.ml.aimi.AimiTrialStatus
import app.aaps.plugins.ml.aimi.AimiTrialTexts
import app.aaps.plugins.ml.aimi.MlAimiPath
import app.aaps.plugins.ml.aimi.MlAimiTrial
import app.aaps.plugins.ml.aimi.PreferenceAimiTrialStore
import app.aaps.plugins.ml.compose.MlModelHost
import app.aaps.plugins.ml.kernel.installPlatformDoseMath
import app.aaps.plugins.ml.kernel.platformAimiMlKernel
import app.aaps.plugins.ml.keys.MlBooleanKey
import app.aaps.plugins.ml.keys.MlStringKey
import app.aaps.plugins.ml.residual.MlResidualModelHolder
import app.aaps.plugins.ml.residual.MlResidualPath
import app.aaps.plugins.ml.residual.MlResidualShadowEvaluator
import app.aaps.plugins.ml.residual.ResidualHost
import app.aaps.plugins.ml.residual.MlContextCoverage
import app.aaps.plugins.ml.residual.MlSmbTrainingStatus
import app.aaps.plugins.ml.serving.MlModelFolder
import app.aaps.plugins.ml.serving.MlServingStatus
import app.aaps.plugins.ml.serving.MlTickContext
import app.aaps.plugins.ml.serving.ModelGestureResult
import app.aaps.plugins.ml.serving.PreferenceActiveModelBinding
import app.aaps.plugins.ml.serving.platformModelFileStore
import app.aaps.plugins.ml.training.MlTrainingCheck
import app.aaps.plugins.ml.training.MlTrainingHost
import app.aaps.plugins.ml.training.MlTrainingLog
import app.aaps.plugins.ml.training.MlTrainingLogEntry
import app.aaps.plugins.ml.training.MlTrainingRecord
import app.aaps.plugins.ml.training.MlTrainingWorker
import app.aaps.plugins.ml.training.PreferenceMlTrainingState
import app.aaps.plugins.ml.training.platformSecureSeed
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.datetime.TimeZone

/**
 * What the hosts call (spec 6 and 7). It records the tick when [MlPlugin] is on.
 * - [adjust] (RESIDUAL, OpenAPS SMB) answers with the small adjustment of the OpenAPS SMB model the
 *   user turned on, when the switch `aimi_ml_smb_adjustment` is on ([MlResidualPath]); else null,
 *   and OpenAPS SMB keeps its own SMB. The tick also drives the training and the silent evaluation
 *   of the OpenAPS SMB model.
 * - [predictValue] (AIMI) answers with the UAM model value of AIMI corrected by the small adjustment of
 *   the AIMI RESIDUAL model (spec 7 D7-18), when the switch `aimi_ml_aimi_inference` is on
 *   ([MlAimiPath]); else null, and AIMI keeps its UAM model value. Only an ACTIVE answer is used by AIMI.
 */
@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class MlSmbAdjusterImpl(
    private val plugin: MlPlugin,
    private val store: MlSampleStore,
    historySource: MlHistorySource,
    private val dateUtil: DateUtil,
    private val aapsLogger: AAPSLogger,
    private val preferences: Preferences,
    private val modelFolder: MlModelFolder,
    regimeEventSource: MlRegimeEventSource,
    private val notificationManager: NotificationManager,
    private val rh: TextResolver,
) : MlSmbAdjuster {

    init {
        // This class is made with the loop plugins, so before the first loop run. The dose maths must
        // be the reference one from the first run on.
        installPlatformDoseMath()
    }

    private val scope = CoroutineScope(SupervisorJob() + aapsIoDispatcher)

    /** Spec 7 D7-19: the user lets an AIMI model be used directly (expert switch, with the AIMI switch on). */
    private fun isTrialAllowed(): Boolean = plugin.isAimiInferenceOn() && preferences.get(MlBooleanKey.AimiDirectTrial)

    /**
     * Spec 7 D7-19: the AIMI direct trial and its automatic stops. A stop posts a notification with the
     * reason; the model is kept.
     */
    private val trial = MlAimiTrial(
        store = PreferenceAimiTrialStore(preferences),
        history = historySource,
        scope = scope,
        now = { dateUtil.now() },
        isAllowed = { isTrialAllowed() },
        outcomeStopsOn = { preferences.get(MlBooleanKey.AimiTrialOutcomeStops) },
        notify = { stop ->
            notificationManager.post(
                NotificationId.AIMI_ML_TRIAL_STOPPED,
                rh.gs(MlStrings.ml_trial_stopped_notification, rh.gs(AimiTrialTexts.reason(stop))),
            )
        },
        log = { aapsLogger.debug(LTag.APS, it) },
        logError = { aapsLogger.error(LTag.APS, it) },
    )

    private val capture = MlCapture(
        store = store,
        historySource = historySource,
        scope = scope,
        isEnabled = { plugin.isEnabled() },
        now = { dateUtil.now() },
        utcOffsetAt = { systemUtcOffsetAt(it) },
        timeZone = { TimeZone.currentSystemDefault() },
        logError = { aapsLogger.error(LTag.APS, it) },
    )

    /**
     * The registry and the model files of the AIMI host (RESIDUAL models, spec 7 D7-18). The model
     * file store and the kernel are made here, not injected: their types live in
     * `:plugins:aimi-learning` and in this module, which the app graph does not see. Both are made on
     * the worker, at the first load ([modelFolder] may touch the disk).
     */
    private val holder = MlResidualModelHolder(
        host = ResidualHost.AIMI,
        store = { platformModelFileStore(modelFolder.location()) },
        kernel = { platformAimiMlKernel() },
        binding = PreferenceActiveModelBinding(preferences),
        history = historySource,
        scope = scope,
        now = { dateUtil.now() },
        log = { aapsLogger.debug(LTag.APS, it) },
        logError = { aapsLogger.error(LTag.APS, it) },
        keepUnderVeto = { isTrialAllowed() },
        keepLoadedIds = { setOfNotNull(trial.modelId()) },
    )

    /** The training events of both hosts, for the status screen ([readTrainingLog]). */
    private val trainingLog = MlTrainingLog(preferences, now = { dateUtil.now() })

    /** The stored training state. The worker writes it; the status screen reads it ([readTrainingRecord]). */
    private val trainingState = PreferenceMlTrainingState.forAimi(preferences)

    /**
     * The training of the AIMI RESIDUAL model on the phone (lot C, spec 7 D7-18). Driven by the AIMI tick: the tick
     * only posts a check, the work runs on [scope]. A new model enters the registry as a SHADOW
     * challenger, so it never changes a dose by itself.
     */
    private val trainer = MlTrainingWorker(
        samples = store,
        regimeEvents = regimeEventSource,
        store = { platformModelFileStore(modelFolder.location()) },
        kernel = { platformAimiMlKernel() },
        state = trainingState,
        isPluginEnabled = { plugin.isEnabled() },
        onRegistryChanged = { holder.registryChanged() },
        commitRegistry = { outcome, readSha256 -> holder.commitTrainedModel(outcome, readSha256) },
        scope = scope,
        now = { dateUtil.now() },
        newMasterSeed = { platformSecureSeed() },
        log = { aapsLogger.debug(LTag.APS, it) },
        logError = { aapsLogger.error(LTag.APS, it) },
        events = trainingLog,
        trialRunning = { trial.modelId() != null },
        protectedModelIds = { setOfNotNull(trial.modelId(), holder.snapshot().registry?.active?.modelId) },
    )

    /**
     * The silent evaluation of the AIMI challenger (lot E). Driven by the AIMI tick like the training:
     * the tick only posts a check, at most every few hours, and the work runs on [scope]. It records
     * the shadow evidence and makes a model READY when the promotion rule passes, always through
     * [holder], the only registry writer of the AIMI host. It never makes a model ACTIVE.
     */
    private val shadowEvaluator = MlResidualShadowEvaluator(
        samples = store,
        history = historySource,
        holder = holder,
        isPluginEnabled = { plugin.isEnabled() },
        oldestUnwrittenTickMs = { capture.oldestUnwrittenTickMs(ResidualHost.AIMI.hostId) },
        scope = scope,
        now = { dateUtil.now() },
        log = { aapsLogger.debug(LTag.APS, it) },
        logError = { aapsLogger.error(LTag.APS, it) },
        directTrial = { isTrialAllowed() },
        timeZone = { TimeZone.currentSystemDefault() },
        onDailyErrors = { modelId, errors -> trial.setDailyErrors(modelId, errors) },
    )

    /**
     * The registry and the model files of the OpenAPS SMB host (RESIDUAL models): the serving path,
     * the training and the silent evaluation. Made like [holder], on the worker. Its private record
     * is [MlStringKey.SmbActiveModel], not the one of AIMI.
     */
    private val residualHolder = MlResidualModelHolder(
        host = ResidualHost.OPENAPS_SMB,
        store = { platformModelFileStore(modelFolder.location()) },
        kernel = { platformAimiMlKernel() },
        binding = PreferenceActiveModelBinding(preferences, MlStringKey.SmbActiveModel),
        history = historySource,
        scope = scope,
        now = { dateUtil.now() },
        log = { aapsLogger.debug(LTag.APS, it) },
        logError = { aapsLogger.error(LTag.APS, it) },
    )

    /** The stored training state of the OpenAPS SMB host ([readSmbTrainingStatus]). */
    private val smbTrainingState = PreferenceMlTrainingState.forOpenApsSmb(preferences)

    /**
     * The training of the OpenAPS SMB RESIDUAL model on the phone, driven by the OpenAPS SMB tick
     * like [trainer] is by the AIMI tick. A new model enters the registry as a SHADOW challenger, so
     * it never changes a dose by itself.
     */
    private val smbTrainer = MlTrainingWorker(
        samples = store,
        regimeEvents = regimeEventSource,
        store = { platformModelFileStore(modelFolder.location()) },
        kernel = { platformAimiMlKernel() },
        state = smbTrainingState,
        isPluginEnabled = { plugin.isEnabled() },
        onRegistryChanged = { residualHolder.registryChanged() },
        commitRegistry = { outcome, readSha256 -> residualHolder.commitTrainedModel(outcome, readSha256) },
        scope = scope,
        now = { dateUtil.now() },
        newMasterSeed = { platformSecureSeed() },
        log = { aapsLogger.debug(LTag.APS, it) },
        logError = { aapsLogger.error(LTag.APS, it) },
        host = MlTrainingHost.OPENAPS_SMB,
        events = trainingLog,
    )

    /**
     * The silent evaluation of the OpenAPS SMB challenger, driven by the OpenAPS SMB tick. It records
     * the shadow evidence and makes a model READY when the promotion rule passes, always through
     * [residualHolder]. It never makes a model ACTIVE.
     */
    private val smbShadowEvaluator = MlResidualShadowEvaluator(
        samples = store,
        history = historySource,
        holder = residualHolder,
        isPluginEnabled = { plugin.isEnabled() },
        oldestUnwrittenTickMs = { capture.oldestUnwrittenTickMs(ResidualHost.OPENAPS_SMB.hostId) },
        scope = scope,
        now = { dateUtil.now() },
        log = { aapsLogger.debug(LTag.APS, it) },
        logError = { aapsLogger.error(LTag.APS, it) },
    )

    /**
     * The tick values the hosts do not send (TDD, last carbs, context), read off the tick. One
     * instance for both paths: only one host runs the loop at a time.
     */
    private val tickContext = MlTickContext(
        historySource = historySource,
        scope = scope,
        timeZone = { TimeZone.currentSystemDefault() },
        logError = { aapsLogger.error(LTag.APS, it) },
    )

    private val valuePath = MlAimiPath(
        holder = holder,
        facts = tickContext,
        coverage = MlContextCoverage(hostId = ResidualHost.AIMI.hostId, store = store, scope = scope, logError = { aapsLogger.error(LTag.APS, it) }),
        isInferenceOn = { plugin.isAimiInferenceOn() },
        timeZone = { TimeZone.currentSystemDefault() },
        log = { aapsLogger.debug(LTag.APS, it) },
        trialModelId = { trial.modelId() },
        onDirect = { tickMs, valueU -> trial.recordDirect(tickMs, valueU) },
    )

    /** The OpenAPS SMB serving path (spec 6, RESIDUAL mode). */
    private val residualPath = MlResidualPath(
        holder = residualHolder,
        facts = tickContext,
        coverage = MlContextCoverage(hostId = ResidualHost.OPENAPS_SMB.hostId, store = store, scope = scope, logError = { aapsLogger.error(LTag.APS, it) }),
        isSwitchOn = { plugin.isSmbAdjustmentOn() },
        timeZone = { TimeZone.currentSystemDefault() },
        log = { aapsLogger.debug(LTag.APS, it) },
    )

    /**
     * RESIDUAL mode (spec 6). Asks [MlResidualPath] for the adjustment of the tick (memory only),
     * records the tick with what decided its dose, then lets the OpenAPS SMB training and silent
     * evaluation post their checks (memory work only, the work runs on [scope]). Null means: the host
     * keeps its own SMB. Never throws.
     */
    override fun adjust(request: MlSmbRequest): MlSmbAdjustment? {
        val answer = runCatching { residualPath.answer(request, dateUtil.now()) }.getOrNull()
        capture.record(request, answer?.decision ?: MlTickDecision.BASELINE)
        runCatching { smbTrainer.onTick(dateUtil.now()) }.onFailure { logTickFailure("SMB training", it) }
        runCatching { smbShadowEvaluator.onTick(dateUtil.now()) }.onFailure { logTickFailure("SMB silent evaluation", it) }
        return answer?.adjustment
    }

    /**
     * AIMI (spec 7 section 2.1 and D7-18). Asks [MlAimiPath] for the answer of the tick (memory only),
     * then records the tick with what decided its dose. [MlCapture.record] keeps one sample per tick
     * and host, so a host that calls both functions on one tick gives one sample. Never throws.
     */
    override fun predictValue(request: MlSmbRequest): MlSmbValue? {
        val answer = runCatching { valuePath.answer(request, dateUtil.now()) }.getOrNull()
        capture.record(request, answer?.decision ?: MlTickDecision.BASELINE)
        runCatching { trial.onTick(request.bgMgdl, dateUtil.now()) }.onFailure { logTickFailure("direct trial", it) }
        runCatching { trainer.onTick(dateUtil.now()) }.onFailure { logTickFailure("training", it) }
        runCatching { shadowEvaluator.onTick(dateUtil.now()) }.onFailure { logTickFailure("silent evaluation", it) }
        return answer?.value
    }

    /** A tick hook must never stop the tick, but its failure must not be silent either. */
    private fun logTickFailure(what: String, e: Throwable) {
        aapsLogger.error(LTag.APS, "AIMI_ML $what tick hook failed: ${e.message ?: e::class.simpleName}")
    }

    /**
     * The "train now" button of the status screen for [host] ([MlTrainingWorker.runNow]): one run
     * now, without the wait of 24 hours; every other rule stays. Waits for the end of the run (up to
     * the 10 minutes of the kernel): call it off the main thread, never from the tick. The run goes on
     * in [scope], so a caller that is cancelled (the screen is closed) stops waiting, not the run.
     */
    internal suspend fun trainNow(host: MlModelHost): MlTrainingCheck = scope.async {
        when (host) {
            MlModelHost.AIMI        -> trainer.runNow()
            MlModelHost.OPENAPS_SMB -> smbTrainer.runNow()
        }
    }.await()

    /** The training events of both hosts, newest first, for the status screen. Reads one setting. */
    internal fun readTrainingLog(): List<MlTrainingLogEntry> = trainingLog.entries()

    /** The state of the sample writer, for the status screen. Memory only. */
    internal fun readCaptureHealth(): MlCaptureHealth = capture.health()

    /** The last AIMI training start and outcome, for the status screen. Reads two settings only. */
    internal fun readTrainingRecord(): MlTrainingRecord = trainingState.record()

    /**
     * The training state of the OpenAPS SMB model for the status screen: the stored start and
     * outcome, the registry file and the kernel. Read only. It may touch the disk and load the native
     * library: call it off the main thread, never from the tick.
     */
    internal fun readSmbTrainingStatus(): MlSmbTrainingStatus = MlSmbTrainingStatus(
        kernelAvailable = residualHolder.kernelAvailable(),
        pluginOn = plugin.isEnabled(),
        registry = residualHolder.readForStatus(dateUtil.now()),
        record = smbTrainingState.record(),
    )

    /** The user turns on the READY OpenAPS SMB model [modelId]. Off the main thread, never from the tick. */
    internal fun turnOnSmbModel(modelId: String): ModelGestureResult = residualHolder.turnOnByUser(modelId)

    /** The user turns off the ACTIVE OpenAPS SMB model. Off the main thread, never from the tick. */
    internal fun turnOffSmbModel(): ModelGestureResult = residualHolder.turnOffByUser()

    /**
     * The state of the serving path of [host] for the status screen. Read only. It may touch the disk
     * (the model folder, the registry file) and load the native library: call it off the main
     * thread, never from the tick.
     */
    internal fun readServingStatus(host: MlModelHost): MlServingStatus {
        val now = dateUtil.now()
        return when (host) {
            MlModelHost.AIMI        -> MlServingStatus(
                host = host,
                kernelAvailable = holder.kernelAvailable(),
                pluginOn = plugin.isEnabled(),
                switchOn = preferences.get(MlBooleanKey.AimiInference),
                registry = holder.readForStatus(now),
                outcomeCounts = valuePath.outcomeCounts(),
                lastOutcome = valuePath.lastOutcome(),
                lastAnswer = valuePath.lastAnswer(),
                lastTickMs = valuePath.lastTickMs(),
                folder = modelFolder.location(),
            )

            MlModelHost.OPENAPS_SMB -> MlServingStatus(
                host = host,
                kernelAvailable = residualHolder.kernelAvailable(),
                pluginOn = plugin.isEnabled(),
                switchOn = preferences.get(MlBooleanKey.SmbAdjustment),
                registry = residualHolder.readForStatus(now),
                outcomeCounts = residualPath.outcomeCounts(),
                lastOutcome = residualPath.lastOutcome(),
                lastAnswer = residualPath.lastAnswer(),
                lastTickMs = residualPath.lastTickMs(),
                folder = modelFolder.location(),
            )
        }
    }

    /**
     * The user turns on the READY model [modelId] on the status screen. Reads files and writes the
     * registry: call it off the main thread, never from the tick.
     */
    internal fun turnOnModel(modelId: String): ModelGestureResult = holder.turnOnByUser(modelId)

    /**
     * The user turns off the ACTIVE model on the status screen. Writes the registry: call it off the
     * main thread, never from the tick.
     */
    internal fun turnOffModel(): ModelGestureResult = holder.turnOffByUser()

    override fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?) =
        capture.recordFinal(hostId, timestamp, finalSmbU)

    /** Spec 7 D7-19: the reference of the tick, stored with the sample and paired with a direct answer. Never throws. */
    override fun reportReference(hostId: String, timestamp: Long, referenceSmbU: Double?) {
        capture.recordReference(hostId, timestamp, referenceSmbU)
        if (hostId == ResidualHost.AIMI.hostId) runCatching { trial.recordReference(timestamp, referenceSmbU) }
    }

    /**
     * Spec 7 D7-19: the user turns [modelId] on for a direct trial ("Use now"). Reads 14 days of
     * glucose: call it off the main thread, never from the tick.
     */
    internal suspend fun startTrial(modelId: String): MlAimiTrial.StartResult = scope.async { trial.start(modelId) }.await()

    /** Spec 7 D7-19: the user ends the direct trial. The model is kept. */
    internal fun stopTrial() = trial.stopByUser()

    /** Spec 7 D7-19: the direct trial for the status screen. Memory and settings only. */
    internal fun readTrialStatus(): AimiTrialStatus = trial.status()
}
