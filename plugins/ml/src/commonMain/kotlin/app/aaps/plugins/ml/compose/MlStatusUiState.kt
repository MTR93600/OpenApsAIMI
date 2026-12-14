// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import androidx.compose.runtime.Immutable
import app.aaps.core.interfaces.aps.ml.MlHostSampleStats
import app.aaps.core.interfaces.aps.ml.MlSampleCounts
import app.aaps.plugins.aimilearning.bootstrap.BootstrapHosts
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.progress.CollectionCounts
import app.aaps.plugins.aimilearning.progress.CoverageLevel
import app.aaps.plugins.aimilearning.progress.HostProgress
import app.aaps.plugins.aimilearning.progress.SlowPathProgress
import app.aaps.plugins.ml.residual.coverageLevels
import app.aaps.plugins.ml.training.MlTrainingCheck
import app.aaps.plugins.ml.training.MlTrainingLogEntry
import app.aaps.plugins.ml.training.MlTrainingSkip
import app.aaps.plugins.ml.toContextCode

/** What the status screen shows (spec 6 section 5 bis). Only real counts, no invented value. */
@Immutable
data class MlStatusUiState(
    val loading: Boolean = true,
    val loadFailed: Boolean = false,
    val pluginEnabled: Boolean = false,
    val hosts: List<MlHostCard> = emptyList(),
    /** The "Model" section of the AIMI host. Null while it is read, or when the read failed ([modelLoadFailed]). */
    val aimiModel: MlModelSection? = null,
    val modelLoadFailed: Boolean = false,
    /** The "Training on this phone" part of the AIMI model card. Read with [aimiModel], null when it is null. */
    val aimiTraining: MlTrainingSection? = null,
    /** The "Model" section of the OpenAPS SMB host. Null while it is read, or when the read failed ([smbModelLoadFailed]). */
    val smbModel: MlModelSection? = null,
    val smbModelLoadFailed: Boolean = false,
    /** The training part of the OpenAPS SMB model card. Null while it is read, or when the read failed. */
    val smbTraining: MlTrainingSection? = null,
    /** A refresh runs; the screen keeps what it shows until it ends. */
    val refreshing: Boolean = false,
    /** The confirmation dialog of a model gesture, or null when none is open. */
    val modelDialog: MlModelDialog? = null,
    /** A model gesture runs: its buttons are disabled until it ends. */
    val gestureRunning: Boolean = false,
    /** What the last model gesture gave, or null. Kept until the next gesture. */
    val gestureNotice: MlGestureNotice? = null,
    /** The "Saving the data" card. Null while it is read, or when the host counters could not be read. */
    val captureHealth: MlCaptureHealthCard? = null,
    /** The host whose "Train now" run is going on, or null. Both buttons are disabled meanwhile. */
    val trainNowRunning: MlModelHost? = null,
    /** What the last "Train now" gave, or null. Kept until the next one. */
    val trainNowNotice: MlTrainNowNotice? = null,
    /** The training log of both hosts, newest first ([app.aaps.plugins.ml.training.MlTrainingLog]). */
    val trainingLog: List<MlTrainingLogEntry> = emptyList(),
)

/** What the "Train now" button of [host] gave. */
@Immutable
data class MlTrainNowNotice(val host: MlModelHost, val result: MlTrainNowResult)

/** One text per case. A run that ended shows its result in the training part, so [RAN] says only that it ended. */
enum class MlTrainNowResult(val isError: Boolean) {

    RAN(isError = false),
    PLUGIN_OFF(isError = true),
    NO_ENGINE(isError = true),
    HELD(isError = true),
    ALREADY_RUNNING(isError = true),

    /** Spec 7 D7-19: a direct trial runs, so no new model is trained (it would replace the trial model). */
    TRIAL_RUNNING(isError = true),
}

/** The screen case of a check of the "Train now" button. */
internal fun MlTrainingCheck.toTrainNowResult(): MlTrainNowResult = when (this) {
    is MlTrainingCheck.Ran     -> MlTrainNowResult.RAN
    is MlTrainingCheck.Skipped -> when (reason) {
        MlTrainingSkip.PLUGIN_OFF               -> MlTrainNowResult.PLUGIN_OFF
        MlTrainingSkip.KERNEL_MISSING           -> MlTrainNowResult.NO_ENGINE
        MlTrainingSkip.CHALLENGER_IN_EVALUATION -> MlTrainNowResult.HELD
        MlTrainingSkip.ALREADY_RUNNING          -> MlTrainNowResult.ALREADY_RUNNING
        MlTrainingSkip.TRIAL_RUNNING            -> MlTrainNowResult.TRIAL_RUNNING
        // A manual run never waits for the 24 hours; kept for an exhaustive mapping.
        MlTrainingSkip.NOT_DUE                  -> MlTrainNowResult.ALREADY_RUNNING
    }
}

/** One card per host. */
@Immutable
data class MlHostCard(
    val hostId: String,
    val progress: HostProgress,
    val samples: Int,
    val firstSampleMs: Long?,
    val lastSampleMs: Long?,
    /** Rows saved and waiting for their result (the BG 30 minutes later). They are in no other count of this card. */
    val pendingSamples: Int,
    /** Always the six contexts, in the order C1 to C6. A context with no sample is [CoverageLevel.ABSENT]. */
    val coverage: List<MlCoverageRow>,
    /**
     * True for a host whose model learns from the live loop only (AIMI, spec 7 section 7).
     * Its rows never enter the residual corpus, so [progress] and [coverage], which count residual
     * rows, would stay at zero for ever: the card shows the plain counts instead.
     */
    val liveLoopOnly: Boolean,
)

@Immutable
data class MlCoverageRow(
    val context: SampleContext,
    val level: CoverageLevel,
    val usableSamples: Int,
)

/** The pure part of the screen: from the stored counters to the card. [nowMs] must be the time used for the recent window. */
internal fun MlHostSampleStats.toHostCard(nowMs: Long): MlHostCard {
    val byContext = contexts.associateBy { it.context }
    val levels = coverageLevels(this)
    return MlHostCard(
        hostId = hostId,
        progress = SlowPathProgress.of(all.toCollectionCounts(), recent.toCollectionCounts(), all.firstSampleMs, nowMs),
        samples = all.samples,
        firstSampleMs = all.firstSampleMs,
        lastSampleMs = all.lastSampleMs,
        pendingSamples = pendingSamples,
        liveLoopOnly = hostId == BootstrapHosts.AIMI,
        coverage = SampleContext.entries.map { context ->
            val counts = byContext[context.toContextCode()]
            val usable = counts?.usableSamples ?: 0
            MlCoverageRow(
                context = context,
                level = levels[context] ?: CoverageLevel.ABSENT,
                usableSamples = usable,
            )
        },
    )
}

internal fun MlSampleCounts.toCollectionCounts() = CollectionCounts(
    samples = samples,
    usableSamples = usableSamples,
    dosedSamples = usableDosedSamples,
    dosedOutsideMealSamples = usableDosedOutsideMealSamples,
    collectionDays = collectionDays,
)
