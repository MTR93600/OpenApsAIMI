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
        /** The largest reason of [leftOut], for the one sentence the screen shows; null when there is none. */
        val mainReason: MlLeftOutReason? = null,
        /**
         * Rows the model engine could really use, and the fewest it needs, or null when the run did
         * not reach the engine.
         *
         * NOT the same rows as [split]. [split] is counted in Kotlin from every labelled row, before
         * the engine applies its own filters; this is what the engine kept after them. The two differ
         * by a lot, and the screen used to show only [split], whose two numbers can both pass their
         * minimum on a run the engine then refuses. This is the number that decided.
         */
        val keptRows: Int? = null,
        val keptNeeded: Int? = null,
        /**
         * How the rows were cut (learn, check, last 7 days kept aside), only for
         * [MlTrainingResult.NOT_ENOUGH_DATA] when the run stored it; null otherwise.
         */
        val split: StoredSplit? = null,
        /** The numbers of the kernel journal (`Kernel: ...`), for support, when the run stored them; null otherwise. */
        val kernelLine: String? = null,
    ) : MlLastTraining
}

/**
 * Why most of the rows were left out, as one reason the screen can put in plain words.
 *
 * The run stores the reasons as `NO_BASELINE=1905 NO_PREDICTION_BG30=267 ...`, largest first. The
 * screen used to print that line whole, six uppercase codes to a person managing diabetes, who can
 * neither tell which one matters nor rank 1905 against 1. This is the largest one, typed, so the
 * screen has a sentence for it.
 *
 * [Other] carries the raw name of a reason this version does not know. `MlLeftOutReasonTest` fails
 * when a builder gains a reason that has no entry here, so a new one is a compile-and-test problem
 * and never a code shown to a person.
 */
sealed interface MlLeftOutReason {

    /** The dose the training learns from was not recorded on that loop run. */
    data object NoBaseline : MlLeftOutReason

    /** No glucose 30 minutes later, or none 30 minutes before: the run cannot be scored. */
    data object NoOutcome : MlLeftOutReason
    data object NoPrediction : MlLeftOutReason

    /** Carbs, a bolus or a temporary target happened inside the 30 minutes being measured. */
    data object WindowDisturbed : MlLeftOutReason

    /** The run is too recent: its result is not known yet. */
    data object Pending : MlLeftOutReason

    /** Sensitivity unknown, or a label that cannot be computed from the row. */
    data object NoIsf : MlLeftOutReason
    data object LabelNotComputable : MlLeftOutReason

    /** The loop was open, suspended, warming up, or the glucose track had a hole. */
    data object LoopNotClosed : MlLeftOutReason
    data object SensorWarmup : MlLeftOutReason
    data object CgmGap : MlLeftOutReason

    /** The daily dose was not reliable enough on that day. */
    data object TddNotReliable : MlLeftOutReason

    /** Glucose or the stored dose outside the range the training accepts. */
    data object OutOfRange : MlLeftOutReason

    /** The row belongs to another engine, another schema, or is a duplicate of an imported one. */
    data object OtherEngine : MlLeftOutReason
    data object OtherSchema : MlLeftOutReason
    data object ImportedTwin : MlLeftOutReason

    /** No settings period could be attached to the row. */
    data object NoRegime : MlLeftOutReason

    /** A reason this version does not know. [name] is shown as a code, for support. */
    data class Other(val name: String) : MlLeftOutReason
}

/** The reason name a run writes, as the screen's [MlLeftOutReason]. */
internal fun leftOutReason(name: String): MlLeftOutReason = when (name) {
    "NO_BASELINE"                                  -> MlLeftOutReason.NoBaseline
    "NO_OUTCOME_BG30"                              -> MlLeftOutReason.NoOutcome
    "NO_PREDICTION_BG30"                           -> MlLeftOutReason.NoPrediction
    "LABEL_WINDOW_DISTURBED"                       -> MlLeftOutReason.WindowDisturbed
    "PENDING"                                      -> MlLeftOutReason.Pending
    "NO_ISF"                                       -> MlLeftOutReason.NoIsf
    "LABEL_NOT_COMPUTABLE"                         -> MlLeftOutReason.LabelNotComputable
    "OPEN_LOOP_OR_SUSPENDED"                       -> MlLeftOutReason.LoopNotClosed
    "SENSOR_WARMUP"                                -> MlLeftOutReason.SensorWarmup
    "CGM_GAP"                                      -> MlLeftOutReason.CgmGap
    "TDD_NOT_RELIABLE"                             -> MlLeftOutReason.TddNotReliable
    "BG_OUT_OF_RANGE", "LABEL_ABERRANT"            -> MlLeftOutReason.OutOfRange
    "NOT_AIMI_HOST", "NOT_OPENAPS_SMB_HOST"        -> MlLeftOutReason.OtherEngine
    "NOT_FEATURE_SCHEMA_V1", "NOT_RESIDUAL_HEAD"   -> MlLeftOutReason.OtherSchema
    "IMPORTED_TWIN"                                -> MlLeftOutReason.ImportedTwin
    "NO_REGIME"                                    -> MlLeftOutReason.NoRegime
    else                                           -> MlLeftOutReason.Other(name)
}

/**
 * The largest reason of a stored left-out line (`NO_BASELINE=1905 PENDING=9`), or null when there is
 * none. The run writes them largest first, so the first pair is the one that matters.
 */
internal fun dominantLeftOut(leftOut: String?): MlLeftOutReason? {
    val first = leftOut?.trim()?.split(' ')?.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return null
    val name = first.substringBefore('=').takeIf { it.isNotEmpty() } ?: return null
    return leftOutReason(name)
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
 * [PluginOff], [NoEngine], [TrialRunning], then the later of the two waits ([HeldUntil] or
 * [NotBefore]), then [ListNotReadable], then [CanStartNow].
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

    /**
     * A model is being tried on the loop, so no automatic run starts: a new model would replace the
     * one being tried (spec 7 D7-19). `MlTrainingWorker.check` refuses every automatic run in this
     * state, while "Train now" passes it, so the screen said a run could start and none ever did.
     */
    data object TrialRunning : MlTrainingNext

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
    // The engine is not broken when it refuses for too few rows: it read them, counted them and said
    // so. `ml_training_result_kernel_failed` ("the model engine could not finish the training") is
    // the most frightening sentence on the screen and it was the one a normal user saw most often.
    // Same treatment as NON_CONVERGENCE above, for the same reason.
    val tooFewRows = outcome.kind == TrainingOutcomeKind.KERNEL_FAILED && outcome.failureCode == KERNEL_INSUFFICIENT_DATA
    val result = when {
        noBetterModel -> MlTrainingResult.NO_BETTER_MODEL
        tooFewRows    -> MlTrainingResult.NOT_ENOUGH_DATA
        else          -> outcome.kind.toResult()
    }
    // Every run that read the corpus stores how it was cut, whatever its result: the screen shows
    // what the training learned from, and how many profiles the window holds.
    val split = MlTrainingWorker.parseSplit(outcome.detail)
    val keptRows = keptRowsOf(kernelLine)
    val leftOut = leftOutOf(outcome.detail)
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
        // Only when nothing better is known. `keptRows` is the number the engine decided on, and the
        // split lines say what a run that never reached the engine was missing.
        samplesNeeded = if (result == MlTrainingResult.NOT_ENOUGH_DATA && split == null && keptRows == null) TrainRunConstants.MIN_LABELLED_ROWS else null,
        // Every run that read the corpus, not only the ones refused in Kotlin: the reasons are the
        // answer to "why can I not train", and the run the engine refused is exactly the one that
        // used to hide them.
        leftOut = leftOut,
        mainReason = dominantLeftOut(leftOut),
        keptRows = keptRows,
        keptNeeded = keptRows?.let { TrainRunConstants.MIN_LABELLED_ROWS },
        split = split,
        kernelLine = kernelLine,
    )
}

/** The kernel failure name of a run the engine refused because too few rows survived its filters. */
private const val KERNEL_INSUFFICIENT_DATA = "INSUFFICIENT_DATA"

/**
 * The rows the engine kept, from `kept=` of the kernel line, or null when the run never reached it.
 *
 * `KernelJournalSummary` writes `kept=` from the engine's own `rows_provenance_kept`, after filters
 * that Kotlin does not apply. Deliberately not folded into [StoredSplit]: they count different rows,
 * and showing one in place of the other is what made a refused run look like a passing one.
 */
internal fun keptRowsOf(kernelLine: String?): Int? =
    kernelLine?.split(' ')?.firstOrNull { it.startsWith("kept=") }?.removePrefix("kept=")?.toIntOrNull()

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
    trialRunning: Boolean = false,
): MlTrainingNext {
    if (!pluginOn) return MlTrainingNext.PluginOff
    if (!kernelAvailable) return MlTrainingNext.NoEngine
    // Same order as `MlTrainingWorker.check`, which refuses here before it looks at the 24 hours.
    if (trialRunning) return MlTrainingNext.TrialRunning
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
internal fun trainingSection(
    pluginOn: Boolean,
    kernelAvailable: Boolean,
    registry: RegistryStatus,
    record: MlTrainingRecord,
    nowMs: Long,
    trialRunning: Boolean = false,
): MlTrainingSection =
    MlTrainingSection(
        lastRun = lastTraining(record),
        next = nextTraining(pluginOn, kernelAvailable, registry, record.lastStartMs, nowMs, trialRunning),
    )

/**
 * The training part of the AIMI model card.
 *
 * [trialRunning] is the direct trial of this host: only AIMI has one, and only an automatic run is
 * held by it.
 */
internal fun MlServingStatus.toTrainingSection(record: MlTrainingRecord, nowMs: Long, trialRunning: Boolean = false): MlTrainingSection =
    trainingSection(pluginOn, kernelAvailable, registry, record, nowMs, trialRunning)

/** The training part of the OpenAPS SMB host card. */
internal fun MlSmbTrainingStatus.toTrainingSection(nowMs: Long): MlTrainingSection =
    trainingSection(pluginOn, kernelAvailable, registry, record, nowMs)
