// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plugins.aimilearning.progress.SlowPathProgress
import app.aaps.plugins.ml.MlCapture
import app.aaps.plugins.ml.MlPlugin
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Reads the counters of each host once when the screen opens. The store does its reads on the IO
 * dispatcher, so nothing runs on the main thread. Read only: this screen changes nothing.
 */
// Registers itself, same pattern as CalibrationViewModel: @ViewModelKey infers the key from the class.
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class MlStatusViewModel(
    private val store: MlSampleStore,
    private val plugin: MlPlugin,
    val dateUtil: DateUtil,
    private val aapsLogger: AAPSLogger,
) : ViewModel() {

    private val _uiState = MutableStateFlow(MlStatusUiState())
    val uiState: StateFlow<MlStatusUiState> = _uiState.asStateFlow()

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            val now = dateUtil.now()
            try {
                val hosts = HOSTS.map { host -> store.hostStats(host, now - SlowPathProgress.RATE_WINDOW_MS).toHostCard(now) }
                _uiState.update { MlStatusUiState(loading = false, pluginEnabled = plugin.isEnabled(), hosts = hosts) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "AIMI_ML status read failed: ${e.message}")
                _uiState.update { MlStatusUiState(loading = false, loadFailed = true, pluginEnabled = plugin.isEnabled()) }
            }
        }
    }

    internal companion object {

        /** Order of the cards. Same hosts as [MlCapture.ACCEPTED_HOSTS] (checked by a test). */
        val HOSTS = listOf("OPENAPS_SMB", "AIMI")
    }
}
