// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.stringResource
import app.aaps.plugins.ml.MlCaptureHealth
import app.aaps.plugins.ml.MlStrings

/**
 * The "Saving the data" card: is the recording of the ticks working?
 *
 * @property pendingRows rows saved and waiting for their result (the BG 30 minutes later), all hosts
 * @property lastWriteOkMs last successful save, null when none since the app started
 * @property consecutiveFailures failed saves in a row
 * @property failuresSinceStart failed saves and reads since the app started
 * @property pausedUntilMs end of the pause after failed saves, null when the recording runs
 * @property droppedFromMemory loop runs taken out of memory because too many were waiting, already saved
 * @property lostFromMemory loop runs taken out of memory because too many were waiting, never saved
 */
@Immutable
data class MlCaptureHealthCard(
    val pendingRows: Int,
    val lastWriteOkMs: Long?,
    val consecutiveFailures: Int,
    val failuresSinceStart: Long,
    val pausedUntilMs: Long?,
    val droppedFromMemory: Long,
    val lostFromMemory: Long,
)

/** The pure part of the card: the state of the writer, with the pending rows counted in the table for [hosts]. */
internal fun MlCaptureHealth.toCard(hosts: List<MlHostCard>) = MlCaptureHealthCard(
    pendingRows = hosts.sumOf { it.pendingSamples },
    lastWriteOkMs = lastWriteOkMs,
    consecutiveFailures = consecutiveFailures,
    failuresSinceStart = failuresSinceStart,
    pausedUntilMs = pausedUntilMs,
    droppedFromMemory = droppedFromMemory,
    lostFromMemory = lostFromMemory,
)

@Composable
internal fun CaptureHealthCard(card: MlCaptureHealthCard, formatDateTime: (Long) -> String) {
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(AapsSpacing.extraLarge),
            verticalArrangement = Arrangement.spacedBy(AapsSpacing.small)
        ) {
            Text(text = stringResource(MlStrings.ml_capture_title), style = MaterialTheme.typography.titleSmall)
            card.pausedUntilMs?.let { HealthText(stringResource(MlStrings.ml_capture_paused, formatDateTime(it)), isError = true) }
            if (card.consecutiveFailures > 0) HealthText(stringResource(MlStrings.ml_capture_failures, card.consecutiveFailures), isError = true)
            if (card.failuresSinceStart > 0) HealthText(stringResource(MlStrings.ml_capture_failures_since_start, card.failuresSinceStart))
            HealthText(stringResource(MlStrings.ml_capture_pending, card.pendingRows))
            val lastWrite = card.lastWriteOkMs
            HealthText(if (lastWrite != null) stringResource(MlStrings.ml_capture_last_write, formatDateTime(lastWrite)) else stringResource(MlStrings.ml_capture_no_write))
            if (card.droppedFromMemory > 0) HealthText(stringResource(MlStrings.ml_capture_dropped, card.droppedFromMemory))
            if (card.lostFromMemory > 0) HealthText(stringResource(MlStrings.ml_capture_lost, card.lostFromMemory), isError = true)
            Text(
                text = stringResource(MlStrings.ml_capture_memory_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HealthText(text: String, isError: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    )
}
