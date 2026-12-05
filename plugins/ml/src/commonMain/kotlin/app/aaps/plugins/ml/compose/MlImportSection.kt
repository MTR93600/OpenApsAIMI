// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.aimilearning.bootstrap.RejectReason
import app.aaps.plugins.aimilearning.bootstrap.StartSituation
import app.aaps.plugins.ml.BootstrapStatus
import app.aaps.plugins.ml.MlStrings

/**
 * The history import part of the OpenAPS SMB card (spec 5 section 2.3 screens 1 to 3, spec 6
 * section 5 bis.1): what the phone holds, the button, the confirmation dialog, the progress with a
 * Stop button, and the report of the last import. Shown only in the OpenAPS SMB card.
 */
@Composable
internal fun MlImportSection(controller: MlImportController, pluginEnabled: Boolean) {
    val state by controller.state.collectAsStateWithLifecycle()
    MlImportPart(
        state = state,
        pluginEnabled = pluginEnabled,
        onImport = controller::askImport,
        onStop = controller::stop
    )
    if (state.dialogOpen) {
        ImportDialog(onConfirm = controller::confirmImport, onDismiss = controller::dismissDialog)
    }
}

@Composable
internal fun MlImportPart(
    state: MlImportState,
    pluginEnabled: Boolean,
    onImport: () -> Unit,
    onStop: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)) {
        Text(
            text = stringResource(MlStrings.ml_import_title),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = AapsSpacing.medium)
        )
        ImportText(stringResource(MlStrings.ml_import_intro))
        when (val history = state.history) {
            MlImportHistory.Reading     -> ImportText(stringResource(MlStrings.ml_import_reading))
            MlImportHistory.NotReadable -> ImportText(stringResource(MlStrings.ml_import_not_readable), isError = true)
            is MlImportHistory.Found    -> ImportText(
                when (history.start) {
                    StartSituation.ENOUGH_HISTORY  -> stringResource(MlStrings.ml_import_found_enough, history.days, history.storedRuns)
                    StartSituation.SHORT_HISTORY   -> stringResource(MlStrings.ml_import_found_short, history.days, history.storedRuns)
                    StartSituation.START_FROM_ZERO -> stringResource(MlStrings.ml_import_found_none)
                }
            )
        }

        if (state.running) Running(state = state, onStop = onStop)
        else if ((state.history as? MlImportHistory.Found)?.storedRuns?.let { it > 0 } == true) {
            OutlinedButton(onClick = onImport, enabled = MlImportController.canStart(state, pluginEnabled)) {
                Text(stringResource(MlStrings.ml_import_button))
            }
            if (!pluginEnabled) ImportSmallText(stringResource(MlStrings.ml_import_needs_plugin))
        }

        state.report?.let { Report(it) }
    }
}

@Composable
private fun Running(state: MlImportState, onStop: () -> Unit) {
    val progress = state.progress
    if (progress == null || progress.batchesPlanned <= 0) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    else {
        LinearProgressIndicator(
            progress = { progress.batchesDone.toFloat() / progress.batchesPlanned },
            modifier = Modifier.fillMaxWidth()
        )
        ImportSmallText(stringResource(MlStrings.ml_import_progress, progress.batchesDone, progress.batchesPlanned))
    }
    ImportText(stringResource(if (state.stopRequested) MlStrings.ml_import_stopping else MlStrings.ml_import_running))
    OutlinedButton(onClick = onStop, enabled = !state.stopRequested) {
        Text(stringResource(MlStrings.ml_import_stop))
    }
}

@Composable
private fun Report(report: MlImportReport) {
    Text(
        text = stringResource(MlStrings.ml_import_report_title),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = AapsSpacing.medium)
    )
    ImportText(stringResource(report.status.label()), isError = report.status == BootstrapStatus.FAILED)
    // Counts only when the import really read something.
    if (report.status != BootstrapStatus.ALREADY_RUNNING && report.status != BootstrapStatus.NOTHING_TO_IMPORT) {
        ImportText(stringResource(MlStrings.ml_import_rows_written, report.rowsImported))
        if (report.rowsAlreadyThere > 0) ImportText(stringResource(MlStrings.ml_import_rows_present, report.rowsAlreadyThere))
        report.rejected.forEach { row ->
            ImportSmallText(stringResource(MlStrings.ml_import_rejected_row, row.count, stringResource(row.reason.label())))
        }
    }
}

/** The confirmation dialog: what the import does and does not do. One paragraph per string. */
@Composable
private fun ImportDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val paragraphs = listOf(
        MlStrings.ml_import_dialog_what,
        MlStrings.ml_import_dialog_no_dose,
        MlStrings.ml_import_dialog_train_only,
        MlStrings.ml_import_dialog_time,
        MlStrings.ml_import_dialog_twice
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MlStrings.ml_import_dialog_title), modifier = Modifier.semantics { heading() }) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AapsSpacing.medium)
            ) {
                paragraphs.forEach { Text(text = stringResource(it), style = MaterialTheme.typography.bodyMedium) }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(MlStrings.ml_import_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(CoreUiStrings.cancel)) }
        },
        // Only the buttons close it: a tap next to the dialog must not be read as a choice.
        properties = DialogProperties(dismissOnBackPress = true, dismissOnClickOutside = false)
    )
}

@Composable
private fun ImportText(text: String, isError: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    )
}

@Composable
private fun ImportSmallText(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal fun BootstrapStatus.label(): TextRef = when (this) {
    BootstrapStatus.COMPLETED         -> MlStrings.ml_import_status_completed
    BootstrapStatus.CANCELLED         -> MlStrings.ml_import_status_cancelled
    BootstrapStatus.FAILED            -> MlStrings.ml_import_status_failed
    BootstrapStatus.ALREADY_RUNNING   -> MlStrings.ml_import_status_already_running
    BootstrapStatus.NOTHING_TO_IMPORT -> MlStrings.ml_import_status_nothing
}

internal fun RejectReason.label(): TextRef = when (this) {
    RejectReason.NO_RESULT_JSON         -> MlStrings.ml_import_reject_no_result
    RejectReason.NO_BG                  -> MlStrings.ml_import_reject_no_bg
    RejectReason.NO_EXACT_HOST_BASELINE -> MlStrings.ml_import_reject_no_baseline
}
