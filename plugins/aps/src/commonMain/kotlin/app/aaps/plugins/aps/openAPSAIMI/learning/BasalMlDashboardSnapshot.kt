package app.aaps.plugins.aps.openAPSAIMI.learning

/**
 * Read-only basal learner and weights-file facts for dashboard presentation.
 *
 * These values are the coordinator's live counters and the existing model file metadata; taking
 * the snapshot does not load, train, or publish either model head.
 */
data class BasalMlDashboardSnapshot(
    val lastTrainedAtMs: Long,
    val sampleCount: Int,
    val circuitOpen: Boolean,
    val modelFileExists: Boolean,
    val modelFileModifiedAtMs: Long?,
    val modelFileSizeBytes: Long? = null,
    /** How the last training attempt ended. */
    val lastAttemptReason: BasalMlTrainingCoordinator.AttemptReason = BasalMlTrainingCoordinator.AttemptReason.NONE,
    /** Rows the last attempt kept from the CSV. */
    val lastAttemptRows: Int = 0,
    /** Kept rows a training run needs. */
    val minRowsNeeded: Int = 0,
)
