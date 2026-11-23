// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

/**
 * The state of the writer of [MlCapture], for the status screen. Kept in memory only: it starts again
 * from zero when the app restarts.
 *
 * @property lastWriteOkMs time of the last successful write to the table, null when none since start
 * @property consecutiveFailures failed reads and writes in a row (back to 0 after a success or a pause)
 * @property failuresSinceStart failed reads and writes since start
 * @property pausedUntilMs end of the pause after [MlCapture.MAX_CONSECUTIVE_FAILURES] failures in a
 *   row, null when the capture is not paused now
 * @property droppedFromMemory resolved ticks taken out of memory because too many were waiting
 */
data class MlCaptureHealth(
    val lastWriteOkMs: Long?,
    val consecutiveFailures: Int,
    val failuresSinceStart: Long,
    val pausedUntilMs: Long?,
    val droppedFromMemory: Long,
)
