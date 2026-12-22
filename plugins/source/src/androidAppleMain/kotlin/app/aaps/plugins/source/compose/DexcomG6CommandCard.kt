package app.aaps.plugins.source.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.dexcomg6.G6CommandOutcome
import app.aaps.plugins.dexcomg6.G6SensorCode
import app.aaps.plugins.source.DexcomG6CommandAction
import app.aaps.plugins.source.DexcomG6CommandText
import app.aaps.plugins.source.DexcomG6ScreenState
import app.aaps.plugins.source.SourceStrings
import app.aaps.plugins.source.dexcomG6CommandRefusal
import app.aaps.plugins.source.dexcomG6DurationText
import kotlinx.coroutines.delay
import kotlin.time.Clock

/**
 * The sensor session card: start, stop, and what the transmitter answered.
 *
 * Calibration is NOT here. The app already has one calibration dialogue, in `:ui`, and it reaches
 * this source now that `calibratesInSensor` is true. That one shows the glucose unit of the phone,
 * converts the value, warns that the transmitter keeps the calibration for the life of the sensor,
 * and writes the user entry log. A second button here would skip all four.
 *
 * Every button asks [dexcomG6CommandRefusal] first, and a button that is off always carries the
 * sentence that says why. A greyed out button with no words is a question with no answer.
 *
 * The card never says "started" by itself. A queued command has not reached the transmitter, and
 * an accepted answer is not a running session: only `DexcomG6ScreenState.startConfirmed`, which
 * comes from the transmitter's own snapshot, may claim that.
 */
@Composable
internal fun DexcomG6CommandCard(
    state: DexcomG6ScreenState,
    onStart: (G6SensorCode) -> Unit,
    onStop: () -> Unit,
) {
    var dialog by remember { mutableStateOf<DexcomG6Dialog?>(null) }
    // A ticking clock, because one of the stops is about AGE. The state only changes when the
    // radio calls back, and a transmitter that has gone silent produces no callback at all: that
    // is exactly the case where the buttons must go dead on their own.
    var nowMs by remember { mutableLongStateOf(Clock.System.now().toEpochMilliseconds()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(CONTACT_TICK_MILLIS)
            nowMs = Clock.System.now().toEpochMilliseconds()
        }
    }
    val startRefusal = dexcomG6CommandRefusal(state, DexcomG6CommandAction.START, nowMs)
    val stopRefusal = dexcomG6CommandRefusal(state, DexcomG6CommandAction.STOP, nowMs)

    CgmCard {
        CgmCardHeader(title = stringResource(SourceStrings.dexcom_g6_session_card))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AapsSpacing.small),
        ) {
            Button(
                enabled = startRefusal == null,
                onClick = { dialog = DexcomG6Dialog.START },
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(SourceStrings.dexcom_g6_start_sensor)) }
            OutlinedButton(
                enabled = stopRefusal == null,
                onClick = { dialog = DexcomG6Dialog.STOP },
                modifier = Modifier.weight(1f),
            ) { Text(stringResource(SourceStrings.dexcom_g6_stop_sensor)) }
        }
        // The start refusal comes first: it also stops the other two. Only NO_SESSION_TO_STOP is
        // a reason the start does not have.
        (startRefusal ?: stopRefusal)?.let { reason ->
            Text(
                text = stringResource(DexcomG6CommandText.refusal(reason)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.lastHeardAtMs?.let { heard ->
            // The age of the last contact, because two very different situations used to look the
            // same on this card: a transmitter about to show itself, and one silent for hours.
            CgmKeyValueRow(
                label = stringResource(SourceStrings.dexcom_g6_row_last_heard),
                value = dexcomG6DurationText((nowMs - heard).coerceAtLeast(0L)),
            )
        }
        OutcomeText(state)
    }

    when (dialog) {
        DexcomG6Dialog.START     -> StartDialog(
            onDismiss = { dialog = null },
            onConfirm = { code ->
                dialog = null
                onStart(code)
            },
        )

        DexcomG6Dialog.STOP      -> ConfirmDialog(
            title = stringResource(SourceStrings.dexcom_g6_stop_sensor),
            body = stringResource(SourceStrings.dexcom_g6_stop_confirm),
            onDismiss = { dialog = null },
            onConfirm = {
                dialog = null
                onStop()
            },
        )

        null                     -> Unit
    }
}

private enum class DexcomG6Dialog { START, STOP }

/** How often the card re-reads the clock, for the stop that is about the age of the last contact. */
private const val CONTACT_TICK_MILLIS = 30_000L

/** One line about the last command, in the words of the queue or of the transmitter. */
@Composable
private fun OutcomeText(state: DexcomG6ScreenState) {
    val outcome = state.commandOutcome
    val text = when (outcome) {
        is G6CommandOutcome.None    -> null
        is G6CommandOutcome.Queued  -> outcome.waitingReason
            ?.let {
                stringResource(
                    SourceStrings.dexcom_g6_command_queued_reason,
                    stringResource(DexcomG6CommandText.waitReason(it)),
                )
            }
            ?: stringResource(SourceStrings.dexcom_g6_command_queued)

        is G6CommandOutcome.Sent    -> stringResource(SourceStrings.dexcom_g6_command_sent)
        is G6CommandOutcome.NotSent -> stringResource(
            SourceStrings.dexcom_g6_command_not_sent,
            stringResource(DexcomG6CommandText.waitReason(outcome.reason)),
        )
        else                        -> DexcomG6CommandText.answer(outcome)?.let { sentence ->
            val raw = DexcomG6CommandText.rawByte(outcome)
            if (DexcomG6CommandText.answerNeedsRawByte(outcome) && raw != null) {
                stringResource(sentence, raw)
            } else {
                stringResource(sentence)
            }
        }
    }
    text?.let {
        Text(text = it, style = MaterialTheme.typography.bodySmall)
    }
    if (state.startConfirmed) {
        Text(
            text = stringResource(SourceStrings.dexcom_g6_session_started_confirmed),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun StartDialog(onDismiss: () -> Unit, onConfirm: (G6SensorCode) -> Unit) {
    var typed by remember { mutableStateOf("") }
    val parsed = G6SensorCode.parse(typed.ifBlank { null })
    val invalid = typed.isNotBlank() && parsed == null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(SourceStrings.dexcom_g6_start_title)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(AapsSpacing.small),
            ) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it.filter { c -> c.isDigit() }.take(4) },
                    label = { Text(stringResource(SourceStrings.dexcom_g6_start_code_label)) },
                    singleLine = true,
                    isError = invalid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Text(stringResource(SourceStrings.dexcom_g6_start_code_hint), style = MaterialTheme.typography.bodySmall)
                if (invalid) {
                    Text(
                        text = stringResource(SourceStrings.dexcom_g6_start_code_invalid),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (typed.isBlank()) {
                    Text(
                        text = stringResource(SourceStrings.dexcom_g6_start_no_code_warning),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = parsed != null, onClick = { parsed?.let(onConfirm) }) {
                Text(stringResource(SourceStrings.dexcom_g6_start_sensor))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(SourceStrings.dexcom_g6_command_cancel)) }
        },
    )
}

@Composable
private fun ConfirmDialog(title: String, body: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(title) } },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(SourceStrings.dexcom_g6_command_cancel)) }
        },
    )
}
