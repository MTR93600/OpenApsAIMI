package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiIssue
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiOutcome
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiResult
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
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
 * Writes and shares the PDF of a report. Given by the plugin only where the platform can make a PDF.
 *
 * @param write writes the PDF of the report made at `generatedAtMs` and answers its path. `ai` is the validated AI
 * interpretation when the user chose to include it, else null. Runs off the main thread itself; throws when the file
 * cannot be written.
 * @param share hands the written file to the share sheet
 * @param onError gets the error of a failed write or share, so it can be logged: the screen only shows a message
 */
class ReportPdfActions(
    val write: suspend (report: AimiReport, generatedAtMs: Long, ai: ReportAiResult?) -> AimiPath,
    val share: (path: AimiPath, report: AimiReport) -> Unit,
    val onError: (Throwable) -> Unit = {}
)

/**
 * The AI interpretation of the report screen.
 *
 * @param enabled reads the setting `OApsAIMIReportAiInterpretation`. Read again on each press: while it is off there
 * is no button and nothing is sent.
 * @param interpret asks the AI and checks the answer (`ReportAiInterpreter.interpret`). It reads the setting
 * `OApsAIMIReportAiConditions` itself, so the cycle and condition numbers are sent only when the box is ticked.
 * @param onError gets an unexpected error, so it can be logged
 * @param includeConditions reads the setting `OApsAIMIReportAiConditions` (off by default)
 * @param setIncludeConditions writes it, from the box of the AI card. It is a report setting only: no dose depends on it.
 */
class ReportAiActions(
    val enabled: () -> Boolean,
    val interpret: suspend (report: AimiReport) -> ReportAiOutcome,
    val onError: (Throwable) -> Unit = {},
    val includeConditions: () -> Boolean = { false },
    val setIncludeConditions: (Boolean) -> Unit = {}
)

/** What the AI card of the report screen shows. */
sealed interface ReportAiState {

    /** The setting is off, or this screen has no AI: no button, only a short line on how to turn it on. */
    data object Off : ReportAiState

    /** The button is shown. */
    data object Idle : ReportAiState

    data object Running : ReportAiState

    /** A validated interpretation, shown in its own card with the AI badge. */
    data class Ready(val result: ReportAiResult) : ReportAiState

    /** Two answers in a row failed the checks: the text is hidden and one line says why. */
    data class Hidden(val issues: List<ReportAiIssue>) : ReportAiState

    /** The service gave no answer: one line says why, and the button can be pressed again. */
    data class Failed(val kind: LlmTextResult.ErrorKind) : ReportAiState
}

/** What the PDF button of the report screen shows. */
sealed interface PdfExportState {

    data object Idle : PdfExportState

    /** The file is being written: the button is off and a progress is shown. */
    data object Writing : PdfExportState

    /** The last export failed (writing or share sheet): a message is shown, and the button can be pressed again. */
    data object Failed : PdfExportState
}

/**
 * Holds the state of the report screen. One build at a time: a new period cancels the running build. The repository
 * keeps the days it built before the cancel, so the work is not lost.
 *
 * Plain class with no Compose in it, so it can be tested with a fake [ReportLoader]. It lives as long as [scope]: the
 * screen gives its own scope, so leaving the screen cancels the build.
 *
 * @param now the clock, for the generation time of the footer
 * @param pdf the PDF export, or null where the platform cannot make one
 * @param ai the AI interpretation, or null where the screen offers none
 */
class AimiReportStateHolder(
    private val load: ReportLoader,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    initialPeriod: ReportPeriod = ReportPeriod.DEFAULT,
    private val pdf: ReportPdfActions? = null,
    private val ai: ReportAiActions? = null
) {

    private var request = 0
    private var job: Job? = null
    private var pdfJob: Job? = null
    private var aiJob: Job? = null

    private val _state = MutableStateFlow(ReportUiState(initialPeriod, ReportContent.Loading(request)))
    val state: StateFlow<ReportUiState> = _state.asStateFlow()

    private val _pdfState = MutableStateFlow<PdfExportState>(PdfExportState.Idle)
    val pdfState: StateFlow<PdfExportState> = _pdfState.asStateFlow()

    private val _aiState = MutableStateFlow(aiIdleState())
    val aiState: StateFlow<ReportAiState> = _aiState.asStateFlow()

    private val _includeAiInPdf = MutableStateFlow(false)

    /** True when the PDF gets the AI section. Only meaningful while [aiState] is [ReportAiState.Ready]. */
    val includeAiInPdf: StateFlow<Boolean> = _includeAiInPdf.asStateFlow()

    private val _includeConditionsInAi = MutableStateFlow(ai?.includeConditions?.invoke() == true)

    /**
     * True when the AI also gets the cycle and condition numbers. Off by default; remembered in a report setting, so
     * the choice stays from one visit to the next.
     */
    val includeConditionsInAi: StateFlow<Boolean> = _includeConditionsInAi.asStateFlow()

    /** The box "include cycle and inflammatory disease data in the AI analysis" of the AI card. */
    fun setIncludeConditionsInAi(include: Boolean) {
        val actions = ai ?: return
        actions.setIncludeConditions(include)
        _includeConditionsInAi.value = include
    }

    /** The check box next to the PDF button. Ignored while there is no validated interpretation. */
    fun setIncludeAiInPdf(include: Boolean) {
        if (_aiState.value is ReportAiState.Ready) _includeAiInPdf.value = include
    }

    /**
     * Asks the AI to interpret the report shown now. Only from the button: never called by itself. Does nothing while
     * the setting is off, while no report is shown or while a request runs.
     */
    fun requestAi() {
        val actions = ai ?: return
        if (!actions.enabled()) {
            _aiState.value = ReportAiState.Off
            return
        }
        val ready = _state.value.content as? ReportContent.Ready ?: return
        if (_aiState.value == ReportAiState.Running) return
        _aiState.value = ReportAiState.Running
        _includeAiInPdf.value = false
        aiJob = scope.launch {
            val outcome = try {
                actions.interpret(ready.report)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                actions.onError(e)
                ReportAiOutcome.Failed(LlmTextResult.ErrorKind.HTTP)
            }
            _aiState.value = when (outcome) {
                is ReportAiOutcome.Validated -> ReportAiState.Ready(outcome.result)
                is ReportAiOutcome.Rejected  -> ReportAiState.Hidden(outcome.issues)
                is ReportAiOutcome.Failed    -> ReportAiState.Failed(outcome.kind)
            }
            // Checked by default only when the text was validated, which is the only case with a text at all.
            _includeAiInPdf.value = outcome is ReportAiOutcome.Validated
        }
    }

    private fun aiIdleState(): ReportAiState = if (ai?.enabled() == true) ReportAiState.Idle else ReportAiState.Off

    /** False where the platform cannot make a PDF: the screen then shows no export button. */
    val pdfAvailable: Boolean get() = pdf != null

    /**
     * Writes the PDF of the report shown now, then shares it. Does nothing while no report is shown or while a PDF is
     * being written. A failure of the writing or of the share sheet is shown, never passed over in silence.
     */
    fun exportPdf() {
        val actions = pdf ?: return
        val ready = _state.value.content as? ReportContent.Ready ?: return
        if (_pdfState.value == PdfExportState.Writing) return
        _pdfState.value = PdfExportState.Writing
        pdfJob = scope.launch {
            try {
                val aiResult = (_aiState.value as? ReportAiState.Ready)?.result?.takeIf { _includeAiInPdf.value }
                val path = actions.write(ready.report, ready.generatedAtMs, aiResult)
                _pdfState.value = PdfExportState.Idle
                actions.share(path, ready.report)
            } catch (e: CancellationException) {
                _pdfState.value = PdfExportState.Idle
                throw e
            } catch (e: Exception) {
                actions.onError(e)
                _pdfState.value = PdfExportState.Failed
            }
        }
    }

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
        // A PDF belongs to the report it was started from: another period stops it and clears an old failure.
        pdfJob?.cancel()
        _pdfState.value = PdfExportState.Idle
        // The AI text belongs to the report it was asked for, too.
        aiJob?.cancel()
        _aiState.value = aiIdleState()
        _includeAiInPdf.value = false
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
