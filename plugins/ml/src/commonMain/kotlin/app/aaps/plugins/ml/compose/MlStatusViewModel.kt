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
 * on the loop tick. Read only: this screen changes nothing.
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
            val model = readModel()
            _uiState.update {
                MlStatusUiState(
                    loading = false,
                    loadFailed = hosts == null,
                    pluginEnabled = plugin.isEnabled(),
                    hosts = hosts.orEmpty(),
                    aimiModel = model,
                    modelLoadFailed = model == null,
                    refreshing = false,
                )
            }
        }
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

    /** The "Model" section of the AIMI host, or null when it could not be read. */
    private suspend fun readModel(): MlModelSection? =
        try {
            withContext(aapsIoDispatcher) { adjuster.readValueStatus() }.toModelSection()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            aapsLogger.error(LTag.APS, "AIMI_ML model status read failed: ${e.message}")
            null
        }

    internal companion object {

        /** Order of the cards. Same hosts as [MlCapture.ACCEPTED_HOSTS] (checked by a test). */
        val HOSTS = listOf("OPENAPS_SMB", "AIMI")
    }
}
