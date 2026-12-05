package app.aaps.pump.omnipod.o5ctl.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.clearFocusOnTap
import app.aaps.core.ui.compose.stringResource
import app.aaps.pump.omnipod.o5ctl.O5Strings

/**
 * The Omnipod 5 certificate store: import a certificate by paste (or from a file, or from the
 * certificate web page, where the platform gives one), and see and remove the installed ones.
 *
 * Ported from milos/o5 `O5CredentialManualImportScreen`, `O5CredentialListScreen` and
 * `O5CertificateStoreScreen`, as one screen. Only certificate management: nothing here pairs, connects
 * or doses.
 *
 * [onPickFile] and [onOpenWebPage] are null where the platform has no such way; their buttons are then
 * not shown.
 */
@Composable
fun O5CertificateStoreScreen(
    model: O5CredentialImportModel,
    onPickFile: (() -> Unit)?,
    onOpenWebPage: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val inputText by model.inputText.collectAsState()
    val importResult by model.importResult.collectAsState()
    val installed by model.installedCredentials.collectAsState()
    val canRemove by model.canRemoveCertificate.collectAsState()
    val focusManager: FocusManager = LocalFocusManager.current

    LaunchedEffect(model) { model.refreshPodState() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clearFocusOnTap(focusManager)
            .verticalScroll(rememberScrollState())
            .padding(AapsSpacing.extraLarge),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.large)
    ) {
        Text(
            text = stringResource(O5Strings.omnipod_5_certificate_manual_import_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = stringResource(O5Strings.omnipod_5_certificate_manual_import_description),
            style = MaterialTheme.typography.bodySmall
        )
        OutlinedTextField(
            value = inputText,
            onValueChange = model::onInputChanged,
            label = { Text(stringResource(O5Strings.omnipod_5_certificate_manual_import_label)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = false,
            maxLines = INPUT_MAX_LINES
        )
        Button(
            onClick = {
                focusManager.clearFocus()
                model.importCurrentInput()
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(O5Strings.omnipod_5_certificate_import_button))
        }
        onPickFile?.let { pick ->
            OutlinedButton(onClick = pick, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(O5Strings.omnipod_5_certificate_import_from_file))
            }
        }
        onOpenWebPage?.let { open ->
            OutlinedButton(onClick = open, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(O5Strings.omnipod_5_certificate_open_web_page))
            }
        }

        O5ImportResultText(importResult)

        Text(
            text = stringResource(O5Strings.omnipod_5_certificate_store_installed_certificates),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
        for (row in installed) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AapsSpacing.medium)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(O5Strings.omnipod_5_certificate_store_controller_id, formatControllerId(row.controllerId)),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(text = row.source.name, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { model.removeCredential(row.controllerId) }, enabled = canRemove) {
                    Text(stringResource(O5Strings.omnipod_5_certificate_remove))
                }
            }
        }
    }
}

/** The message of the last action. */
@Composable
fun O5ImportResultText(result: O5ImportResult) {
    when (result) {
        is O5ImportResult.Success -> Text(
            text = stringResource(O5Strings.omnipod_5_certificate_store_imported, formatControllerId(result.controllerId)),
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge
        )

        is O5ImportResult.Failure -> Text(
            text = result.text?.let { stringResource(it) } ?: result.message.orEmpty(),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelLarge
        )

        O5ImportResult.RemoveBlocked -> Text(
            text = stringResource(O5Strings.omnipod_5_certificate_store_remove_blocked),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelLarge
        )

        O5ImportResult.None -> Unit
    }
}

/** The pasted text field grows to this many lines, then scrolls. */
private const val INPUT_MAX_LINES = 8
