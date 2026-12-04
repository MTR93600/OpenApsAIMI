package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Builds the report of a period. `ReportRepository.report` in the app; a fake in tests.
 * The progress callback may be called on any thread with (days built, days to build).
 */
typealias ReportLoader = suspend (period: ReportPeriod, onProgress: (Int, Int) -> Unit) -> AimiReport

/** What the report screen shows. */
data class ReportUiState(val period: ReportPeriod, val content: ReportContent)

sealed interface ReportContent {

    /**
     * A build is running. [total] is 0 while it is not known yet, and also when every day was already in the cache.
     *
     * @param request the build this state belongs to, so a late progress call of a cancelled build changes nothing
     */
    data class Loading(val request: Int, val done: Int = 0, val total: Int = 0) : ReportContent

    /** @param generatedAtMs when the report was built, for the footer */
    data class Ready(val report: AimiReport, val generatedAtMs: Long) : ReportContent

    data object Failed : ReportContent
}

/**
 * Holds the state of the report screen. One build at a time: a new period cancels the running build. The repository
 * keeps the days it built before the cancel, so the work is not lost.
 *
 * Plain class with no Compose in it, so it can be tested with a fake [ReportLoader]. It lives as long as [scope]: the
 * screen gives its own scope, so leaving the screen cancels the build.
 *
 * @param now the clock, for the generation time of the footer
 */
class AimiReportStateHolder(
    private val load: ReportLoader,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    initialPeriod: ReportPeriod = ReportPeriod.DEFAULT
) {

    private var request = 0
    private var job: Job? = null

    private val _state = MutableStateFlow(ReportUiState(initialPeriod, ReportContent.Loading(request)))
    val state: StateFlow<ReportUiState> = _state.asStateFlow()

    /** Builds the report of the current period. Called once when the screen opens. */
    fun start() {
        if (job == null) build(_state.value.period)
    }

    /** Shows [period]. Nothing happens when it is already shown or being built. */
    fun select(period: ReportPeriod) {
        val current = _state.value
        if (period == current.period && current.content != ReportContent.Failed && job != null) return
        build(period)
    }

    /** Builds the current period again, after an error. */
    fun retry() = build(_state.value.period)

    private fun build(period: ReportPeriod) {
        job?.cancel()
        val id = ++request
        _state.value = ReportUiState(period, ReportContent.Loading(id))
        job = scope.launch {
            val content = try {
                val report = load(period) { done, total ->
                    _state.update { state ->
                        val loading = state.content as? ReportContent.Loading
                        if (loading?.request == id) state.copy(content = loading.copy(done = done, total = total)) else state
                    }
                }
                ReportContent.Ready(report, now())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The screen shows a message and a retry button; the repository has saved the days it built.
                ReportContent.Failed
            }
            _state.update { state -> if ((state.content as? ReportContent.Loading)?.request == id) state.copy(content = content) else state }
        }
    }
}
