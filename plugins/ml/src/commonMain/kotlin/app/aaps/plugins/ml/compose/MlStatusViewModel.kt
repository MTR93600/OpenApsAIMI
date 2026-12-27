// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plugins.aimilearning.progress.SlowPathProgress
import app.aaps.plugins.ml.MlBootstrap
import app.aaps.plugins.ml.MlCapture
import app.aaps.plugins.ml.MlPlugin
import app.aaps.plugins.ml.MlSmbAdjusterImpl
import app.aaps.plugins.ml.aimi.MlAimiTrial
import app.aaps.plugins.ml.serving.ModelGestureResult
import app.aaps.plugins.ml.training.MlTrainingLogEntry
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Reads the counters of each host and the state of the AIMI and OpenAPS SMB models when the screen
 * opens, and again on [refresh]. Every read runs on the IO dispatcher, so nothing runs on the main thread, and never
 * on the loop tick. The only change this screen can make is a model gesture of the user (turn a
 * READY model on, turn the ACTIVE model off), always after a confirmation dialog
 * ([askModelAction], [confirmModelDialog]). The history import of OpenAPS SMB ([historyImport])
 * writes learning rows only, also after a confirmation dialog; it changes no dose.
 */
// Registers itself, same pattern as CalibrationViewModel: @ViewModelKey infers the key from the class.
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class MlStatusViewModel(
    private val store: MlSampleStore,
    private val plugin: MlPlugin,
    private val adjuster: MlSmbAdjusterImpl,
    val dateUtil: DateUtil,
    private val aapsLogger: AAPSLogger,
    bootstrap: MlBootstrap,
) : ViewModel() {

    private val _uiState = MutableStateFlow(MlStatusUiState())
    val uiState: StateFlow<MlStatusUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null

    /** The history import of OpenAPS SMB. Leaving the screen clears this view model and so stops a running import. */
    internal val historyImport = MlImportController(
        scope = viewModelScope,
        detect = { bootstrap.runner.detectStart() },
        runImport = { onProgress -> bootstrap.runner.run(onProgress) },
        cancelImport = bootstrap.runner::cancel,
        pluginEnabled = plugin::isEnabled,
        logError = { aapsLogger.error(LTag.APS, it) },
        onFinished = ::onImportFinished,
    )

    init {
        refresh()
        historyImport.detectStart()
    }

    /** An import ended: the host cards, the capture card and the found history change, so read them again. */
    private fun onImportFinished() {
        refresh()
        historyImport.detectStart()
    }

    /** Reads everything again. A refresh that still runs is replaced. The screen keeps its content meanwhile. */
    fun refresh() {
        loadJob?.cancel()
        _uiState.update { it.copy(refreshing = true) }
        loadJob = viewModelScope.launch {
            val hosts = readHosts()
            val health = hosts?.let { adjuster.readCaptureHealth().toCard(it) }
            val aimi = readAimi()
            val smbModel = readSmbModel()
            val smbTraining = readSmbTraining()
            val trainingLog = readTrainingLog()
            // copy, not a new state: an open dialog, a running gesture and its message stay.
            _uiState.update {
                it.copy(
                    loading = false,
                    loadFailed = hosts == null,
                    pluginEnabled = plugin.isEnabled(),
                    hosts = hosts.orEmpty(),
                    aimiModel = aimi?.model,
                    modelLoadFailed = aimi == null,
                    aimiTraining = aimi?.training,
                    smbModel = smbModel,
                    smbModelLoadFailed = smbModel == null,
                    smbTraining = smbTraining,
                    captureHealth = health,
                    trainingLog = trainingLog,
                    refreshing = false,
                )
            }
        }
    }

    /**
     * The user pressed the button [action] on [row] of the model card of [host]: opens its
     * confirmation dialog. Nothing changes before the user confirms. Ignored while a gesture runs, or
     * when the button is not allowed.
     */
    fun askModelAction(host: MlModelHost, action: MlModelAction, row: MlModelRow) {
        val state = _uiState.value
        val model = when (host) {
            MlModelHost.AIMI        -> state.aimiModel
            MlModelHost.OPENAPS_SMB -> state.smbModel
        } ?: return
        if (!actionEnabled(action, model.kernelAvailable, state.gestureRunning)) return
        val dialog = dialogFor(action, row, model) ?: return
        _uiState.update { it.copy(modelDialog = dialog) }
    }

    /** The user closed the dialog without confirming. Nothing changes. */
    fun dismissModelDialog() {
        _uiState.update { it.copy(modelDialog = null) }
    }

    /**
     * The user confirmed the open dialog: runs the gesture on the IO dispatcher (it reads the model
     * file and writes the list of models), never on the main thread and never on the loop tick. The
     * buttons are disabled until it ends. Then the result is shown and the screen reads everything again.
     */
    fun confirmModelDialog() {
        val state = _uiState.value
        val dialog = state.modelDialog ?: return
        if (state.gestureRunning) return
        _uiState.update { it.copy(modelDialog = null, gestureRunning = true, gestureNotice = null) }
        viewModelScope.launch {
            val notice = when (dialog) {
                is MlModelDialog.TurnOn    -> MlGestureNotice(MlModelAction.TURN_ON, runGesture { turnOn(dialog.host, dialog.modelId) }, dialog.host)
                is MlModelDialog.TurnOff   -> MlGestureNotice(MlModelAction.TURN_OFF, runGesture { turnOff(dialog.host) }, dialog.host)
                is MlModelDialog.UseNow    -> MlGestureNotice(MlModelAction.USE_NOW, startTrial(dialog.modelId), dialog.host)
                is MlModelDialog.StopTrial -> MlGestureNotice(MlModelAction.STOP_TRIAL, runGesture { adjuster.stopTrial(); ModelGestureResult.DONE }, dialog.host)
            }
            _uiState.update { it.copy(gestureRunning = false, gestureNotice = notice) }
            refresh()
        }
    }

    /**
     * The "Train now" button of [host]: one training run now, without the wait of 24 hours. It only
     * adds a SHADOW model, which changes no dose, so it needs no confirmation dialog. Runs on the IO
     * dispatcher and waits for the end of the run; leaving the screen does not stop the run (it runs
     * in the scope of the plugin). Ignored while another "Train now" runs.
     */
    fun trainNow(host: MlModelHost) {
        if (_uiState.value.trainNowRunning != null) return
        _uiState.update { it.copy(trainNowRunning = host, trainNowNotice = null) }
        viewModelScope.launch {
            val result = try {
                withContext(aapsIoDispatcher) { adjuster.trainNow(host) }.toTrainNowResult()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "AIMI_ML train now failed: ${e.message}")
                null
            }
            _uiState.update { it.copy(trainNowRunning = null, trainNowNotice = result?.let { r -> MlTrainNowNotice(host, r) }) }
            refresh()
        }
    }

    /** The training log, newest first, or an empty list when it cannot be read. */
    private suspend fun readTrainingLog(): List<MlTrainingLogEntry> =
        try {
            withContext(aapsIoDispatcher) { adjuster.readTrainingLog() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "AIMI_ML training log read failed: ${e.message}")
            emptyList()
        }

    /** Spec 7 D7-19: "Use now". Reads 14 days of glucose in the plugin scope; never throws. */
    private suspend fun startTrial(modelId: String): ModelGestureResult =
        try {
            when (adjuster.startTrial(modelId)) {
                MlAimiTrial.StartResult.STARTED          -> ModelGestureResult.DONE
                MlAimiTrial.StartResult.NOT_ALLOWED      -> ModelGestureResult.CHECKS_NOT_PASSED
                MlAimiTrial.StartResult.BASELINE_MISSING -> ModelGestureResult.BASELINE_MISSING
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "AIMI_ML trial start failed: ${e.message}")
            ModelGestureResult.NOT_SAVED
        }

    /** The turn on gesture, sent to the holder of [host]. */
    private fun turnOn(host: MlModelHost, modelId: String): ModelGestureResult = when (host) {
        MlModelHost.AIMI        -> adjuster.turnOnModel(modelId)
        MlModelHost.OPENAPS_SMB -> adjuster.turnOnSmbModel(modelId)
    }

    /** The turn off gesture, sent to the holder of [host]. */
    private fun turnOff(host: MlModelHost): ModelGestureResult = when (host) {
        MlModelHost.AIMI        -> adjuster.turnOffModel()
        MlModelHost.OPENAPS_SMB -> adjuster.turnOffSmbModel()
    }

    /** Runs [gesture] on the IO dispatcher. The holder never throws; anything else is shown as "not saved". */
    private suspend fun runGesture(gesture: () -> ModelGestureResult): ModelGestureResult =
        try {
            withContext(aapsIoDispatcher) { gesture() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "AIMI_ML model gesture failed: ${e.message}")
            ModelGestureResult.NOT_SAVED
        }

    /** The host cards, or null when the store could not be read. The store does its reads on the IO dispatcher. */
    private suspend fun readHosts(): List<MlHostCard>? {
        val now = dateUtil.now()
        return try {
            HOSTS.map { host -> store.hostStats(host, now - SlowPathProgress.RATE_WINDOW_MS).toHostCard(now) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "AIMI_ML status read failed: ${e.message}")
            null
        }
    }

    /** The "Model" section of the AIMI host and its training part. Read together, so both show the same moment. */
    private class AimiRead(val model: MlModelSection, val training: MlTrainingSection)

    /** The "Model" section of the AIMI host with its training part, or null when it could not be read. */
    private suspend fun readAimi(): AimiRead? =
        try {
            val now = dateUtil.now()
            val (status, record) = withContext(aapsIoDispatcher) { adjuster.readServingStatus(MlModelHost.AIMI) to adjuster.readTrainingRecord() }
            val trial = adjuster.readTrialStatus().toTrialView(status.registry)
            AimiRead(
                model = status.toModelSection().copy(trial = trial),
                // The trial holds every automatic run, so the training part must say so.
                training = status.toTrainingSection(record, now, trialRunning = trial?.startMs != null),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "AIMI_ML model status read failed: ${e.message}")
            null
        }

    /** The "Model" section of the OpenAPS SMB host, or null when it could not be read. */
    private suspend fun readSmbModel(): MlModelSection? =
        try {
            withContext(aapsIoDispatcher) { adjuster.readServingStatus(MlModelHost.OPENAPS_SMB) }.toModelSection()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "AIMI_ML SMB model status read failed: ${e.message}")
            null
        }

    /** The training part of the OpenAPS SMB model card, or null when it could not be read. */
    private suspend fun readSmbTraining(): MlTrainingSection? =
        try {
            val now = dateUtil.now()
            withContext(aapsIoDispatcher) { adjuster.readSmbTrainingStatus() }.toTrainingSection(now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "AIMI_ML SMB training status read failed: ${e.message}")
            null
        }

    internal companion object {

        /** Order of the cards. Same hosts as [MlCapture.ACCEPTED_HOSTS] (checked by a test). */
        val HOSTS = listOf("OPENAPS_SMB", "AIMI")
    }
}
