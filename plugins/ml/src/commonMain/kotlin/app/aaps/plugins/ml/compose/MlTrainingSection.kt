// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import androidx.compose.runtime.Immutable
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import app.aaps.plugins.aimilearning.training.TrainingOutcomeKind
import app.aaps.plugins.aimilearning.training.TrainingOutcomeText
import app.aaps.plugins.aimilearning.training.TrainingRules
import app.aaps.plugins.ml.residual.MlSmbTrainingStatus
import app.aaps.plugins.ml.serving.MlServingStatus
import app.aaps.plugins.ml.serving.RegistryStatus
import app.aaps.plugins.ml.training.KernelJournalSummary
import app.aaps.plugins.ml.training.LEFT_OUT_MARKER
import app.aaps.plugins.ml.training.MlTrainingRecord
import app.aaps.plugins.ml.training.MlTrainingWorker
import app.aaps.plugins.ml.training.StoredSplit

/**
 * The "Training on this phone" part of the AIMI model card and of the OpenAPS SMB host card. Made by
 * [trainingSection] from the stored training state of the host and the state of its registry. Only
 * real state, never an invented value.
 */
@Immutable
data class MlTrainingSection(val lastRun: MlLastTraining, val next: MlTrainingNext)

/** The last training run, as the screen shows it. */
sealed interface MlLastTraining {

    /** No run ever started on this phone. */
    data object Never : MlLastTraining

    /**
     * A run started at [startedAtMs], but no result was stored for it: it still runs, or the app was
     * closed during the run.
     */
    data class NoResult(val startedAtMs: Long) : MlLastTraining

    /**
     * A run ended.
     * - [startedAtMs]: when it started; null when the stored text cannot say it.
     * - [code]: a raw code for support, shown in small text, only for the kinds that have one
     *   ([MlTrainingResult.showsCode]); null otherwise.
     * - [modelShortId]: the short id of the model it made or that was refused, or null.
     * - [samples]: rows with a label given to the training, or null when the data was not read.
     * - [samplesNeeded]: the fewest rows a run needs, only for [MlTrainingResult.NOT_ENOUGH_DATA].
     */
    data class Done(
        val startedAtMs: Long?,
        val result: MlTrainingResult,
        val code: String?,
        val modelShortId: String?,
        val samples: Int?,
        val samplesNeeded: Int?,
        /** Why rows were not used, as stored by the run (`TDD_NOT_RELIABLE=2372 PENDING=9`), or null. */
        val leftOut: String? = null,
        /**
         * How the rows were cut (learn, check, last 7 days kept aside), only for
         * [MlTrainingResult.NOT_ENOUGH_DATA] when the run stored it; null otherwise.
         */
        val split: StoredSplit? = null,
        /** The numbers of the kernel journal (`Kernel: ...`), for support, when the run stored them; null otherwise. */
        val kernelLine: String? = null,
    ) : MlLastTraining
}

/** One string per [TrainingOutcomeKind], and [OTHER] for a kind this version does not know. */
enum class MlTrainingResult(val showsCode: Boolean = false) {

    MODEL_ADDED,
    NOT_ENOUGH_DATA,
    KERNEL_FAILED(showsCode = true),

    /**
     * The kernel ran to the end, but the model did no better than the plain average of the labels
     * (kernel outcome `NON_CONVERGENCE`). Not a fault of the engine. The kernel reports it with the
     * C code `NUMERIC_FAILURE`, which would read as a crash, so the screen shows this kind instead.
     */
    NO_BETTER_MODEL(showsCode = true),
    MODEL_NOT_ACCEPTED(showsCode = true),
    REGISTRY_NOT_READABLE,
    REGISTRY_REFUSED(showsCode = true),
    FILE_NOT_WRITTEN,
    DATA_NOT_READ,
    NO_SEED,
    CONFIG_NOT_VALID,
    INTERNAL_ERROR,
    PLUGIN_TURNED_OFF,

    /** A stored kind this screen does not know (for example written by a later version). The raw kind is the code. */
    OTHER(showsCode = true),
}

/**
 * When the next run can start, or why it cannot. The first case that applies, in this order:
 * [PluginOff], [NoEngine], then the later of the two waits ([HeldUntil] or [NotBefore]), then
 * [ListNotReadable], then [CanStartNow].
 */
sealed interface MlTrainingNext {

    /** The plugin is off: no run starts. */
    data object PluginOff : MlTrainingNext

    /** The model engine is not available on this phone: nothing can be trained. */
    data object NoEngine : MlTrainingNext

    /** A model in silent evaluation keeps its place until [atMs] (14 days, [TrainingRules.challengerKeepsItsPlace]). */
    data class HeldUntil(val atMs: Long) : MlTrainingNext

    /** The last run started less than 24 hours ago: the next one can start at [atMs] ([TrainingRules.isDue]). */
    data class NotBefore(val atMs: Long) : MlTrainingNext

    /** The list of models cannot be read now: a run started now would stop at once. */
    data object ListNotReadable : MlTrainingNext

    /** A run can start at the next check of a loop run of the host. */
    data object CanStartNow : MlTrainingNext
}

/** The screen kind of a [TrainingOutcomeKind]. Exhaustive: a new kind does not compile until it has its string. */
internal fun TrainingOutcomeKind.toResult(): MlTrainingResult = when (this) {
    TrainingOutcomeKind.MODEL_ADDED           -> MlTrainingResult.MODEL_ADDED
    TrainingOutcomeKind.NOT_ENOUGH_DATA       -> MlTrainingResult.NOT_ENOUGH_DATA
    TrainingOutcomeKind.KERNEL_FAILED         -> MlTrainingResult.KERNEL_FAILED
    TrainingOutcomeKind.MODEL_NOT_ACCEPTED    -> MlTrainingResult.MODEL_NOT_ACCEPTED
    TrainingOutcomeKind.REGISTRY_NOT_READABLE -> MlTrainingResult.REGISTRY_NOT_READABLE
    TrainingOutcomeKind.REGISTRY_REFUSED      -> MlTrainingResult.REGISTRY_REFUSED
    TrainingOutcomeKind.FILE_NOT_WRITTEN      -> MlTrainingResult.FILE_NOT_WRITTEN
    TrainingOutcomeKind.DATA_NOT_READ         -> MlTrainingResult.DATA_NOT_READ
    TrainingOutcomeKind.NO_SEED               -> MlTrainingResult.NO_SEED
    TrainingOutcomeKind.CONFIG_NOT_VALID      -> MlTrainingResult.CONFIG_NOT_VALID
    TrainingOutcomeKind.INTERNAL_ERROR        -> MlTrainingResult.INTERNAL_ERROR
    TrainingOutcomeKind.PLUGIN_TURNED_OFF     -> MlTrainingResult.PLUGIN_TURNED_OFF
}

/** The last run from the stored state. A run that started after the stored result has no result yet. */
internal fun lastTraining(record: MlTrainingRecord): MlLastTraining {
    val started = record.lastStartMs.takeIf { it > 0L }
    val outcome = TrainingOutcomeText.decode(record.outcomeText)
    if (outcome == null) {
        val storedKind = TrainingOutcomeText.storedKind(record.outcomeText)
        val storedAtMs = TrainingOutcomeText.storedAtMs(record.outcomeText)
        return when {
            // Same rule as below: a run that started after the stored result has no result yet.
            storedKind != null && started != null && storedAtMs != null && started > storedAtMs -> MlLastTraining.NoResult(started)
            storedKind != null -> MlLastTraining.Done(
                startedAtMs = storedAtMs,
                result = MlTrainingResult.OTHER,
                code = storedKind,
                modelShortId = null,
                samples = null,
                samplesNeeded = null,
            )
            started != null    -> MlLastTraining.NoResult(started)
            else               -> MlLastTraining.Never
        }
    }
    if (started != null && started > outcome.atMs) return MlLastTraining.NoResult(started)
    val kernelLine = kernelLineOf(outcome.detail)
    val noBetterModel = outcome.kind == TrainingOutcomeKind.KERNEL_FAILED && kernelLine?.startsWith(KERNEL_NON_CONVERGENCE) == true
    val result = if (noBetterModel) MlTrainingResult.NO_BETTER_MODEL else outcome.kind.toResult()
    // Every run that read the corpus stores how it was cut, whatever its result: the screen shows
    // what the training learned from, and how many profiles the window holds.
    val split = MlTrainingWorker.parseSplit(outcome.detail)
    return MlLastTraining.Done(
        startedAtMs = outcome.atMs,
        result = result,
        code = when {
            noBetterModel    -> NON_CONVERGENCE
            result.showsCode -> outcome.failureCode
            else             -> null
        },
        modelShortId = outcome.modelId?.let { shortModelId(it) },
        samples = outcome.corpusRows,
        // With the split, "at least 2000" would be wrong: the split lines say what is missing.
        samplesNeeded = if (result == MlTrainingResult.NOT_ENOUGH_DATA && split == null) TrainRunConstants.MIN_LABELLED_ROWS else null,
        leftOut = if (result == MlTrainingResult.NOT_ENOUGH_DATA) leftOutOf(outcome.detail) else null,
        split = split,
        kernelLine = kernelLine,
    )
}

/** The kernel outcome name of a run that ended without a better model than the average. */
private const val NON_CONVERGENCE = "NON_CONVERGENCE"

/** How the kernel line of such a run starts ([KernelJournalSummary.of]). */
private const val KERNEL_NON_CONVERGENCE = KernelJournalSummary.MARKER + NON_CONVERGENCE

/** The kernel part of a stored detail, from [KernelJournalSummary.MARKER] on, or null when there is none. */
internal fun kernelLineOf(detail: String): String? {
    val start = detail.indexOf(KernelJournalSummary.MARKER)
    return if (start < 0) null else detail.substring(start).trim().ifEmpty { null }
}

/** The left-out reasons that the run wrote after [LEFT_OUT_MARKER] in its detail, or null when there are none. */
internal fun leftOutOf(detail: String): String? =
    detail.substringAfter(LEFT_OUT_MARKER, missingDelimiterValue = "").trim().takeIf { it.isNotEmpty() && it != "-" }

/**
 * When the next run can start (see [MlTrainingNext] for the order). Uses the same rules as
 * `MlTrainingWorker`: [TrainingRules.isDue] and [TrainingRules.challengerKeepsItsPlace].
 */
internal fun nextTraining(
    pluginOn: Boolean,
    kernelAvailable: Boolean,
    registry: RegistryStatus,
    lastStartMs: Long,
    nowMs: Long,
): MlTrainingNext {
    if (!pluginOn) return MlTrainingNext.PluginOff
    if (!kernelAvailable) return MlTrainingNext.NoEngine
    val dueAtMs = if (TrainingRules.isDue(nowMs, lastStartMs)) null else lastStartMs + TrainingRules.MIN_INTERVAL_MS
    val holdEndMs = (registry as? RegistryStatus.Known)?.registry
        ?.takeIf { TrainingRules.challengerKeepsItsPlace(it, nowMs) }
        ?.let { TrainingRules.challengerHoldEndsAtMs(it) }
    return when {
        holdEndMs != null && (dueAtMs == null || holdEndMs >= dueAtMs) -> MlTrainingNext.HeldUntil(holdEndMs)
        dueAtMs != null                                                -> MlTrainingNext.NotBefore(dueAtMs)
        registry is RegistryStatus.NotReadable                         -> MlTrainingNext.ListNotReadable
        else                                                           -> MlTrainingNext.CanStartNow
    }
}

/** The pure part of the training part: from the stored state and the registry state to what the screen shows. */
internal fun trainingSection(pluginOn: Boolean, kernelAvailable: Boolean, registry: RegistryStatus, record: MlTrainingRecord, nowMs: Long): MlTrainingSection =
    MlTrainingSection(
        lastRun = lastTraining(record),
        next = nextTraining(pluginOn, kernelAvailable, registry, record.lastStartMs, nowMs),
    )

/** The training part of the AIMI model card. */
internal fun MlServingStatus.toTrainingSection(record: MlTrainingRecord, nowMs: Long): MlTrainingSection =
    trainingSection(pluginOn, kernelAvailable, registry, record, nowMs)

/** The training part of the OpenAPS SMB host card. */
internal fun MlSmbTrainingStatus.toTrainingSection(nowMs: Long): MlTrainingSection =
    trainingSection(pluginOn, kernelAvailable, registry, record, nowMs)
