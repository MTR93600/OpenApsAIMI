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
import app.aaps.plugins.ml.MlCapture
import app.aaps.plugins.ml.MlPlugin
import app.aaps.plugins.ml.MlSmbAdjusterImpl
import app.aaps.plugins.ml.value.ModelGestureResult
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
 * Reads the counters of each host and the state of the AIMI model when the screen opens, and again
 * on [refresh]. Every read runs on the IO dispatcher, so nothing runs on the main thread, and never
 * on the loop tick. The only change this screen can make is a model gesture of the user (turn a
 * READY model on, turn the ACTIVE model off), always after a confirmation dialog
 * ([askModelAction], [confirmModelDialog]).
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
) : ViewModel() {

    private val _uiState = MutableStateFlow(MlStatusUiState())
    val uiState: StateFlow<MlStatusUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null

    init {
        refresh()
    }

    /** Reads everything again. A refresh that still runs is replaced. The screen keeps its content meanwhile. */
    fun refresh() {
        loadJob?.cancel()
        _uiState.update { it.copy(refreshing = true) }
        loadJob = viewModelScope.launch {
            val hosts = readHosts()
            val aimi = readAimi()
            val smbTraining = readSmbTraining()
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
                    smbTraining = smbTraining,
                    refreshing = false,
                )
            }
        }
    }

    /**
     * The user pressed the button [action] on [row]: opens its confirmation dialog. Nothing changes
     * before the user confirms. Ignored while a gesture runs, or when the button is not allowed.
     */
    fun askModelAction(action: MlModelAction, row: MlModelRow) {
        val state = _uiState.value
        val model = state.aimiModel ?: return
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
                is MlModelDialog.TurnOn  -> MlGestureNotice(MlModelAction.TURN_ON, runGesture { adjuster.turnOnModel(dialog.modelId) })
                is MlModelDialog.TurnOff -> MlGestureNotice(MlModelAction.TURN_OFF, runGesture { adjuster.turnOffModel() })
            }
            _uiState.update { it.copy(gestureRunning = false, gestureNotice = notice) }
            refresh()
        }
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
            val (status, record) = withContext(aapsIoDispatcher) { adjuster.readValueStatus() to adjuster.readTrainingRecord() }
            AimiRead(model = status.toModelSection(), training = status.toTrainingSection(record, now))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "AIMI_ML model status read failed: ${e.message}")
            null
        }

    /** The training part of the OpenAPS SMB host card, or null when it could not be read. */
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
