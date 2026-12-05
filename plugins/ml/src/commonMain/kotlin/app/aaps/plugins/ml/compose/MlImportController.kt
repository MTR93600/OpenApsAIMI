// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import androidx.compose.runtime.Immutable
import app.aaps.plugins.aimilearning.bootstrap.BootstrapHosts
import app.aaps.plugins.aimilearning.bootstrap.HostHistory
import app.aaps.plugins.aimilearning.bootstrap.RejectReason
import app.aaps.plugins.aimilearning.bootstrap.StartSituation
import app.aaps.plugins.ml.BootstrapProgress
import app.aaps.plugins.ml.BootstrapReport
import app.aaps.plugins.ml.BootstrapStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the phone holds for OpenAPS SMB before an import (spec 6 section 5 bis.1). */
sealed interface MlImportHistory {

    /** [MlImportController.detectStart] still runs. */
    data object Reading : MlImportHistory

    /** The stored loop results could not be read. */
    data object NotReadable : MlImportHistory

    /** [days] is the depth of the stored history in whole days (rounded down), [storedRuns] the number of stored loop results. */
    data class Found(val days: Int, val storedRuns: Int, val start: StartSituation) : MlImportHistory
}

/** Loop results of one reason that gave no row. Only reasons with at least one result are listed. */
@Immutable
data class MlRejectedRuns(val reason: RejectReason, val count: Int)

/** The report of one import of OpenAPS SMB, as the screen shows it (spec 5 section 2.3 screen 3). */
@Immutable
data class MlImportReport(
    val status: BootstrapStatus,
    /** New rows written by this import. */
    val rowsImported: Int,
    /** Rows that an earlier import had already written: not written again. */
    val rowsAlreadyThere: Int,
    val rejected: List<MlRejectedRuns>,
)

/** The import part of the OpenAPS SMB card. */
@Immutable
data class MlImportState(
    val history: MlImportHistory = MlImportHistory.Reading,
    /** The confirmation dialog is open. */
    val dialogOpen: Boolean = false,
    val running: Boolean = false,
    /** Progress of the running import; null before the first day is done. */
    val progress: BootstrapProgress? = null,
    /** The user pressed Stop: the import stops after the day it is writing now. */
    val stopRequested: Boolean = false,
    /** The report of the last import of this screen, or null. */
    val report: MlImportReport? = null,
)

/** The report of [hostId] in this import. A host missing from the report gives zero counts. */
internal fun BootstrapReport.toImportReport(hostId: String): MlImportReport {
    val host = hosts.firstOrNull { it.hostId == hostId }
    return MlImportReport(
        status = status,
        rowsImported = host?.rowsInserted ?: 0,
        rowsAlreadyThere = host?.rowsAlreadyPresent ?: 0,
        rejected = if (host == null) emptyList() else RejectReason.entries.mapNotNull { reason ->
            val count = when (reason) {
                RejectReason.NO_RESULT_JSON         -> host.rowsRejectedNoResultJson
                RejectReason.NO_BG                  -> host.rowsRejectedNoBg
                RejectReason.NO_EXACT_HOST_BASELINE -> host.rowsRejectedNoHostBaseline
            }
            if (count > 0) MlRejectedRuns(reason, count) else null
        },
    )
}

/** The history of OpenAPS SMB among the hosts found by `MlBootstrapRunner.detectStart`. */
internal fun List<HostHistory>.toImportHistory(): MlImportHistory {
    val smb = firstOrNull { it.hostId == BootstrapHosts.OPENAPS_SMB }
        ?: return MlImportHistory.Found(days = 0, storedRuns = 0, start = StartSituation.START_FROM_ZERO)
    return MlImportHistory.Found(days = smb.depthDays.toInt(), storedRuns = smb.storedRuns, start = smb.start)
}

/**
 * The history import of the status screen, for OpenAPS SMB only (spec 5 section 2.3 screens 1 to 3,
 * spec 6 section 5 bis.1). AIMI history is never imported: its model learns from the live loop only.
 *
 * - [detectStart] is cheap (it reads only the spans) and runs when the screen opens.
 * - Nothing is written before the user confirms the dialog ([askImport], then [confirmImport]).
 * - The import runs in [scope], the scope of the view model. [runImport] moves the work to the IO
 *   dispatcher (`MlBootstrapRunner` does it), so nothing runs on the main thread or on the loop tick.
 * - [stop] asks the import to stop after the day it is writing.
 * - Leaving the screen clears the view model and cancels [scope]: the import stops the same way.
 *   The rows written up to then stay, and a new import adds only what is missing (the table is
 *   unique on timestamp and provenance). This is on purpose: the simplest safe choice, with no work
 *   left running that no screen shows.
 *
 * @param runImport runs the import (OpenAPS SMB only, `MlBootstrapRunner.run`) and reports progress
 * @param pluginEnabled when false, no import can start: a plugin that is off records nothing
 * @param onFinished called once after an import that may have written rows ended (completed,
 *   stopped or failed), after the report is in [state]. The screen reads its counts again there.
 */
internal class MlImportController(
    private val scope: CoroutineScope,
    private val detect: suspend () -> List<HostHistory>,
    private val runImport: suspend (onProgress: (BootstrapProgress) -> Unit) -> BootstrapReport,
    private val cancelImport: () -> Unit,
    private val pluginEnabled: () -> Boolean,
    private val logError: (String) -> Unit,
    private val onFinished: () -> Unit,
) {

    private val _state = MutableStateFlow(MlImportState())
    val state: StateFlow<MlImportState> = _state.asStateFlow()

    /** Reads what the phone holds for OpenAPS SMB. */
    fun detectStart() {
        _state.update { it.copy(history = MlImportHistory.Reading) }
        scope.launch {
            val history = try {
                detect().toImportHistory()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("AIMI_ML import detect failed: ${e.message}")
                MlImportHistory.NotReadable
            }
            _state.update { it.copy(history = history) }
        }
    }

    /** The user pressed the import button: opens the dialog. Ignored when no import can start. */
    fun askImport() {
        if (!canStart(_state.value, pluginEnabled())) return
        _state.update { it.copy(dialogOpen = true) }
    }

    /** The user closed the dialog without confirming. Nothing is written. */
    fun dismissDialog() {
        _state.update { it.copy(dialogOpen = false) }
    }

    /** The user confirmed: runs the import of OpenAPS SMB, with progress, then shows the report. */
    fun confirmImport() {
        val current = _state.value
        if (!current.dialogOpen) return
        if (!canStart(current, pluginEnabled())) {
            _state.update { it.copy(dialogOpen = false) }
            return
        }
        _state.update { it.copy(dialogOpen = false, running = true, progress = null, stopRequested = false, report = null) }
        scope.launch {
            val report = try {
                runImport { progress ->
                    _state.update { it.copy(progress = progress) }
                    // A Stop pressed before the runner started is cleared by the runner: ask again.
                    if (_state.value.stopRequested) cancelImport()
                }.toImportReport(BootstrapHosts.OPENAPS_SMB)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("AIMI_ML import failed: ${e.message}")
                MlImportReport(BootstrapStatus.FAILED, rowsImported = 0, rowsAlreadyThere = 0, rejected = emptyList())
            }
            _state.update { it.copy(running = false, progress = null, stopRequested = false, report = report) }
            if (report.status in WROTE_ROWS) onFinished()
        }
    }

    /** The user pressed Stop: the import stops after the day it is writing now. */
    fun stop() {
        if (!_state.value.running) return
        _state.update { it.copy(stopRequested = true) }
        cancelImport()
    }

    internal companion object {

        /** The end states after which rows may have been written, so the screen must read again. */
        val WROTE_ROWS = setOf(BootstrapStatus.COMPLETED, BootstrapStatus.CANCELLED, BootstrapStatus.FAILED)

        /** An import can start when none runs, the plugin is on and some OpenAPS SMB history was found. */
        fun canStart(state: MlImportState, pluginEnabled: Boolean): Boolean {
            val history = state.history
            return pluginEnabled && !state.running && history is MlImportHistory.Found && history.storedRuns > 0
        }
    }
}
