package app.aaps.plugins.source.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import app.aaps.core.interfaces.source.SensorSlot
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.libre3.Libre3CommLog
import app.aaps.plugins.libre3.Libre3WarmupState
import app.aaps.plugins.source.SourceStrings

/**
 * The Libre 3 status screen on iPhone: slot cards, the NFC scan, and a way into the driver log.
 *
 * [ui] is already masked. This function only draws it.
 */
@Composable
internal fun Libre3IosStatusScreen(
    ui: Libre3IosStatusUi,
    scanNotice: Libre3ScanNotice?,
    scanSlot: SensorSlot,
    onScanSlot: (SensorSlot) -> Unit,
    onScan: () -> Unit,
    onOpenLog: () -> Unit,
    onSessionButton: () -> Unit,
    onForget: () -> Unit,
    onPromote: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var askForget by rememberSaveable { mutableStateOf(false) }
    var askPromote by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(AapsSpacing.extraLarge),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.large),
    ) {
        if (!ui.pluginStarted) {
            Text(
                text = stringResource(SourceStrings.libre3_ios_plugin_stopped),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        ui.tablesBanner?.let { banner ->
            Text(
                text = stringResource(banner),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        ui.nfc.reason?.let { reason ->
            Text(
                text = stringResource(reason),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Libre3IosSlotCard(ui.production)
        ui.staging?.let { staging ->
            Libre3IosSlotCard(staging)
            // Only with a pre-soak sensor stored. It may still be warming: the dialog says what
            // that costs, because a sensor that has failed is a reason to switch to one anyway.
            if (staging.hasSensor) {
                OutlinedButton(
                    onClick = { askPromote = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(SourceStrings.libre3_presoak_promote))
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
        ) {
            SlotChoice(
                label = SourceStrings.libre3_slot_production_short,
                selected = scanSlot == SensorSlot.PRODUCTION,
                onClick = { onScanSlot(SensorSlot.PRODUCTION) },
                modifier = Modifier.weight(1f),
            )
            SlotChoice(
                label = SourceStrings.libre3_slot_staging_short,
                selected = scanSlot == SensorSlot.STAGING,
                onClick = { onScanSlot(SensorSlot.STAGING) },
                modifier = Modifier.weight(1f),
            )
        }
        Button(
            onClick = onScan,
            enabled = ui.nfc.available,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(SourceStrings.libre3_status_open_start))
        }
        when (val notice = scanNotice) {
            null -> Unit
            is Libre3ScanNotice.Failed -> Text(
                text = stringResource(notice.text),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
            is Libre3ScanNotice.Stored -> Text(
                text = stringResource(
                    SourceStrings.libre3_start_scanned,
                    notice.maskedSerial,
                    stringResource(notice.family),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        // Only once a sensor is stored: there is nothing to connect to or to forget before that.
        if (ui.production.hasSensor) {
            OutlinedButton(
                onClick = onSessionButton,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    stringResource(
                        if (ui.production.sessionUp) SourceStrings.libre3_status_disconnect
                        else SourceStrings.libre3_status_connect
                    )
                )
            }
            OutlinedButton(
                onClick = { askForget = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(SourceStrings.libre3_forget_sensor))
            }
        }
        OutlinedButton(
            onClick = onOpenLog,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(SourceStrings.cgm_driver_log_open))
        }
    }
    if (askPromote) {
        // The whole explain text is shown, warning included: this swaps the sensor the loop reads,
        // and a young Libre 3 can read low and jumpy for about half a day.
        AlertDialog(
            onDismissRequest = { askPromote = false },
            title = { Text(stringResource(SourceStrings.libre3_presoak_promote_title)) },
            text = { Text(stringResource(SourceStrings.libre3_presoak_promote_explain)) },
            confirmButton = {
                TextButton(onClick = {
                    askPromote = false
                    onPromote()
                }) {
                    Text(stringResource(SourceStrings.libre3_presoak_promote_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { askPromote = false }) {
                    Text(stringResource(SourceStrings.libre3_presoak_promote_cancel))
                }
            },
        )
    }
    if (askForget) {
        // The one irreversible button on this screen, so it asks first and says what goes.
        AlertDialog(
            onDismissRequest = { askForget = false },
            title = { Text(stringResource(SourceStrings.libre3_forget_sensor_title)) },
            text = { Text(stringResource(SourceStrings.libre3_forget_sensor_explain)) },
            confirmButton = {
                TextButton(onClick = {
                    askForget = false
                    onForget()
                }) {
                    Text(stringResource(SourceStrings.libre3_forget_sensor_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { askForget = false }) { Text(stringResource(CoreUiStrings.cancel)) }
            },
        )
    }
}

@Composable
private fun SlotChoice(
    label: TextRef,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (selected) {
        Button(onClick = onClick, modifier = modifier) {
            Text(stringResource(label))
        }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier) {
            Text(stringResource(label))
        }
    }
}

@Composable
private fun Libre3IosSlotCard(card: Libre3SlotCard) {
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(AapsSpacing.extraLarge),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
        ) {
            Text(text = stringResource(card.title), style = MaterialTheme.typography.titleMedium)
            Text(
                text = stringResource(SourceStrings.libre3_status_phase, stringResource(card.phaseLabel)),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(
                    SourceStrings.libre3_status_session,
                    stringResource(
                        if (card.sessionUp) SourceStrings.libre3_status_session_up
                        else SourceStrings.libre3_status_session_down,
                    ),
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (card.hasSensor) {
                Text(
                    text = stringResource(SourceStrings.libre3_status_serial, card.maskedSerial),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = stringResource(SourceStrings.libre3_status_address, card.maskedMac),
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(
                    text = stringResource(SourceStrings.libre3_status_no_sensor),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            card.countdown?.let { countdown ->
                Text(
                    text = stringResource(SourceStrings.libre3_warmup_countdown, countdown),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            card.lifeLeft?.let { lifeLeft ->
                Text(
                    text = stringResource(lifeLeft),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            card.lifeNote?.let { lifeNote ->
                Text(
                    text = stringResource(lifeNote),
                    color = if (card.lifeNoteWarning) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            card.message?.let { message ->
                Text(
                    text = Libre3CommLog.scrub(message),
                    color = if (card.phase == Libre3WarmupState.Phase.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/**
 * The Libre 3 driver log. [lines] are already scrubbed. They come from the rotating file when that
 * file has lines, and from the in-memory buffer when it does not.
 */
@Composable
internal fun Libre3IosLogScreen(
    lines: List<String>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = AapsSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
    ) {
        Text(
            text = stringResource(SourceStrings.libre3_ios_log_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (lines.isEmpty()) {
            Text(stringResource(SourceStrings.cgm_driver_log_empty))
        } else {
            Text(
                text = stringResource(SourceStrings.cgm_driver_log_count, lines.size),
                style = MaterialTheme.typography.labelMedium,
            )
            SelectionContainer {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(lines) { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}
