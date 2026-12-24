package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.core.data.json.OrgJsonCompat.optLongCompat
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.plugins.aps.openAPSAIMI.TrainingConfig
import app.aaps.plugins.aps.openAPSAIMI.aimiWallClockMs
import app.aaps.plugins.aps.openAPSAIMI.ml.AimiSmbTrainingSchedule
import app.aaps.plugins.aps.openAPSAIMI.ml.NeuralModelTrainer
import app.aaps.plugins.aps.openAPSAIMI.ml.SmbRefinementFeatureSchema
import app.aaps.plugins.aps.openAPSAIMI.ml.TrainingCircuitBreaker
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.concurrent.Volatile

/**
 * Coordinated basal / T3C neural training with SMB-style safety:
 * rate limit, min new rows, circuit breaker, validation gate, atomic weights.
 */
@OptIn(ExperimentalAtomicApi::class)
@SingleIn(AppScope::class)
class BasalMlTrainingCoordinator @Inject constructor(
    private val storage: AimiStorage,
    private val basalNeuralLearner: BasalNeuralLearner,
    private val log: AAPSLogger,
    private val profileFunction: ProfileFunction,
) {

    companion object {
        private const val TAG = "BasalMlTraining"

        // 6 glucose-dynamics base features + 10 physiological-context features (mirror of the SMB schema:
        // 4 latent + 3 patient-mode + 3 causal). Keep in sync with BasalNeuralLearner.modelInput / the parser.
        const val BASE_FEATURE_COUNT = 6

        /** Alias of [BasalMlSchema.INPUT_SIZE]. Same number, kept so the ~15 uses below are untouched. */
        const val INPUT_SIZE = BasalMlSchema.INPUT_SIZE

        /**
         * The candidate's held-out mean absolute error must be at most this fraction of the best
         * constant predictor's (the median training label). 0.95 asks for at least 5% better.
         *
         * This is the gate that tells a model that learned from a model that only fitted noise, and it
         * is the only one measured to do so. Over 10 seeds of patient-shaped data the models that
         * learned scored 0.476 .. 0.705 of the baseline, and the pure-noise models 0.999 .. 1.052 —
         * they are slightly WORSE than answering the median. 0.95 sits between the two with margin on
         * both sides (0.245 on the signal side, 0.049 on the noise side).
         *
         * A model that only just beats the median is refused on purpose: it would join the dosing path
         * for almost no gain, and the heuristic fallback is the safe alternative.
         */
        internal const val MAX_BASELINE_MAE_RATIO = 0.95
        private const val TRAIN_INTERVAL_MS = 1L * 60 * 60 * 1000 // 1h — matches the 1h worker cadence; the MIN_NEW_ROWS gate still prevents retraining without new data
        private const val MIN_NEW_ROWS = 80L

        /**
         * If no training attempt has completed in this long, force one on the next tick even if
         * [MIN_NEW_ROWS] has not been reached — same idea as the bootstrap bypass below, for a
         * coordinator that already has a model but has gone quiet for some other reason (slow data
         * accumulation, a gate that keeps returning before [markAttemptCompleted]). 4x [TRAIN_INTERVAL_MS]:
         * long enough that this never fires during normal hourly operation, short enough that a stuck
         * coordinator is never silently stale for more than about half a day.
         */
        private const val STALE_TRAINING_MS = 4L * 60 * 60 * 1000 // 4h
        private const val BASAL_MIN_ROWS = 100
        private const val T3C_MIN_ROWS = 50
        private const val STATE_FILE = "basal_ml_training_state.json"
        private const val CSV_FILE = "basal_adaptive_records.csv"
        private const val BASAL_WEIGHTS = "basal_adaptive_weights.json"
        private const val T3C_WEIGHTS = "t3c_brain_weights.json"

        @Volatile
        var instance: BasalMlTrainingCoordinator? = null
            internal set
    }

    /**
     * Why the last training attempt ended the way it did, for the "What AIMI learned" page. A user
     * whose model has not changed for weeks can see which step stops it instead of guessing.
     */
    enum class AttemptReason {

        /** No attempt has run since the app started. */
        NONE,

        /** A new model was published. */
        PUBLISHED,

        /** The model trained, but it did not beat a constant by enough, so the old one stays. */
        NOT_BETTER,

        /** Fewer kept rows than the minimum, so no model was trained. */
        TOO_FEW_ROWS,

        /** The CSV gave no usable row at all. */
        NO_LABEL_ROW,

        /**
         * No profile was running, so the outcome label could not be built and the basal head was not
         * trained. It must not fall back to the response label: that is the label the basal head was
         * deliberately moved away from, and a model trained on it would be published and then dose.
         * The T3C head still trains, because the response label is its own label.
         */
        NO_PROFILE,

        /** Training threw an error. Repeated errors pause training for a while. */
        FAILED,
    }

    enum class TrainingOutcome {
        SUCCESS,
        SKIPPED,
        FAILED_RETRY,
    }

    private val trainMutex = Mutex()
    private val trainScope = CoroutineScope(aapsIoDispatcher + SupervisorJob())
    private val lastTrainMs = AtomicLong(0L)
    private val rowsAtLastTrain = AtomicLong(0L)
    private val circuitBreaker = TrainingCircuitBreaker()
    private val dashboardRevisionState = MutableStateFlow(0L)

    @Volatile
    private var lastAttemptReason = AttemptReason.NONE

    @Volatile
    private var lastAttemptRows = 0
    val dashboardUpdates: StateFlow<Long> = dashboardRevisionState.asStateFlow()

    init {
        instance = this
        loadPersistedState()
    }

    /**
     * Fire-and-forget training trigger (SMB-style): called from the loop hot path after each basal record.
     * Never blocks the caller; [runScheduledTraining] enforces rate limit, min new rows, and mutex.
     */
    fun maybeTrainAsync() {
        trainScope.launch {
            if (trainMutex.isLocked) return@launch
            try {
                runScheduledTraining()
            } catch (e: Exception) {
                log.error(LTag.AIMI, "$TAG: maybeTrainAsync failed", e)
            }
        }
    }

    suspend fun runScheduledTraining(): TrainingOutcome = trainMutex.withLock {
        val now = aimiWallClockMs()
        // First-ever model creation bypasses the rate limit: if no basal weights exist yet, train now (bootstrap) so
        // the model is created ASAP from the already-accumulated CSV, instead of waiting for the next 1h window.
        val bootstrapNeeded = !storage.exists(storage.file(BASAL_WEIGHTS))
        if (isCircuitOpen(now)) {
            log.debug(LTag.AIMI, "$TAG: circuit breaker open — skip")
            return TrainingOutcome.SKIPPED
        }
        // A last training time in the future (the phone clock went back) would hold both gates below
        // until the clock caught up, so no basal training for that long. The SMB trainer already reads
        // its times this way; the same rule is used here.
        val lastTrain = AimiSmbTrainingSchedule.sanitizeTimestamp(lastTrainMs.load(), now)
        if (lastTrain != lastTrainMs.load()) {
            log.warn(LTag.AIMI, "$TAG: last training time ${lastTrainMs.load()} is in the future (now $now), it is ignored")
            lastTrainMs.store(lastTrain)
        }
        if (!bootstrapNeeded && now - lastTrain < TRAIN_INTERVAL_MS) {
            log.debug(LTag.AIMI, "$TAG: rate limit — skip")
            return TrainingOutcome.SKIPPED
        }

        val csvPath = storage.file(CSV_FILE)
        if (!storage.exists(csvPath)) {
            log.debug(LTag.AIMI, "$TAG: CSV missing — skip")
            return TrainingOutcome.SKIPPED
        }

        // Two label sets. The basal head learns from the OUTCOME label (BG 45..120 min after each
        // decision, SMB included). The T3C head keeps the response label. Either one may be empty: a
        // user with SMB in almost every window used to have NO response row at all, and the attempt
        // stopped here as "parse failed" for good, so the basal model never trained.
        val parsed = BasalMlDatasetParser.parse(storage, csvPath)
        // The profile is read once and kept, because whether it was there decides what the basal head
        // is allowed to learn from. getProfile() answers null while `config.appInitialized` is false
        // and while a settings import rebuilds the plugins — and that is exactly the state of a
        // process WorkManager has just started to run BasalMlTrainerWorker, which has no profile gate
        // of its own. The loop never gets here without a profile; this worker can.
        val runningProfile = profileFunction.getProfile()
        val outcome = runningProfile?.let { profile ->
            BasalMlDatasetParser.parseOutcome(storage, csvPath, outcomeProfileOf(profile))
        }
        if (parsed == null && outcome == null) {
            log.info(LTag.AIMI, "$TAG: no label row in the CSV — skip")
            recordAttempt(AttemptReason.NO_LABEL_ROW, 0)
            return TrainingOutcome.SKIPPED
        }
        log.debug(
            LTag.AIMI,
            "$TAG: label set — outcome (basal) ${outcome?.stats ?: "none (no profile)"}; response (T3C) " +
                (parsed?.let { "${it.rowCount} rows (${it.stats})" } ?: "none"),
        )

        val totalRows = (outcome?.inputs?.size ?: parsed?.rowCount ?: 0).toLong()
        val newRows = totalRows - rowsAtLastTrain.load()
        // Bootstrap must not be blocked by this gate: rowsAtLastTrain is only meaningful relative to a
        // previous attempt on the same row-counting rule. If the row-filtering rule changes (for example a
        // stricter causal-contamination check), the same CSV can suddenly parse into fewer kept rows, making
        // newRows negative against a stale rowsAtLastTrain — and this gate returns before markAttemptCompleted,
        // so nothing here ever resets the counter. Without the bootstrap bypass a coordinator that has no
        // published model yet could wait indefinitely for that gap to close on its own.
        //
        // A coordinator that DOES have a model can get stuck the same way if new rows simply accumulate
        // slower than MIN_NEW_ROWS per TRAIN_INTERVAL_MS — nothing else here would ever force a retry. Past
        // STALE_TRAINING_MS since the last completed attempt, force one anyway: BASAL_MIN_ROWS/T3C_MIN_ROWS
        // below still require a minimum corpus, so this cannot train on too little data, only on data that
        // grew slower than expected.
        val trainingIsStale = now - lastTrain > STALE_TRAINING_MS
        if (!bootstrapNeeded && !trainingIsStale && newRows < MIN_NEW_ROWS) {
            log.debug(LTag.AIMI, "$TAG: only $newRows new rows (need $MIN_NEW_ROWS) — skip")
            return TrainingOutcome.SKIPPED
        }

        // Training is DECOUPLED from usage: both heads are trained whenever enough recorded data exists, so the
        // weights files (basal_adaptive_weights.json / t3c_brain_weights.json) are always produced and kept fresh.
        // The feature prefs (OApsAIMIT3cAdaptiveBasalEnabled / OApsAIMIT3cBrittleMode) gate only whether
        // BasalNeuralLearner APPLIES the models at runtime — never whether they are trained. This guarantees a model
        // is ready the instant the feature is enabled, instead of starting from an empty model. Recording is likewise
        // pref-independent (BasalNeuralLearner.logRecord), so the dataset keeps growing for everyone.
        return try {
            var published = false
            var hardFailure = false

            val basalSet = when {
                outcome != null && outcome.inputs.size >= BASAL_MIN_ROWS -> outcome.inputs to outcome.targets
                // No profile means no outcome label, and the basal head must stop here rather than
                // quietly take the response label below. A candidate trained on the response label is
                // published like any other, `reloadModels()` makes it live, and
                // BooleanKey.OApsAIMIT3cAdaptiveBasalEnabled is on by default - so the next tick would
                // dose through a model trained on the label this head was moved away from, with
                // nothing in the result saying so. Train the T3C head only and try again next run.
                runningProfile == null                                   -> null
                parsed != null && parsed.rowCount >= BASAL_MIN_ROWS      -> parsed.inputs to parsed.basalTargets
                else                                                     -> null
            }
            val keptRows = outcome?.inputs?.size ?: parsed?.rowCount ?: 0
            if (basalSet == null) {
                if (runningProfile == null) {
                    log.info(LTag.AIMI, "$TAG: no running profile - the basal head is not trained this run; the T3C head still is")
                    recordAttempt(AttemptReason.NO_PROFILE, keptRows)
                } else {
                    recordAttempt(AttemptReason.TOO_FEW_ROWS, keptRows)
                }
            }
            // The attempt reason describes the BASAL head only, because that is the head the learned
            // model screen reports it against. A T3C publish or a T3C error must not overwrite it: a
            // user whose basal model never trains would otherwise read "a new model was saved" and
            // have no way to see that it was the other head. The outcome of the whole run below still
            // counts both heads, because the circuit breaker and the rate limit are shared.
            val basalResult = basalSet?.let { set -> trainBasalHead(set.first, set.second) }
            when (basalResult) {
                HeadTrainResult.PUBLISHED -> {
                    published = true
                    recordAttempt(AttemptReason.PUBLISHED, keptRows)
                }

                HeadTrainResult.FAILED    -> {
                    hardFailure = true
                    recordAttempt(AttemptReason.FAILED, keptRows)
                }

                HeadTrainResult.SKIPPED   -> recordAttempt(AttemptReason.NOT_BETTER, keptRows)
                // No basal set at all. The reason was already recorded above, as NO_PROFILE or
                // TOO_FEW_ROWS, and must stay.
                null                      -> Unit
            }

            if (parsed != null && parsed.rowCount >= T3C_MIN_ROWS) {
                when (trainT3cHead(parsed)) {
                    HeadTrainResult.PUBLISHED -> published = true
                    HeadTrainResult.FAILED -> hardFailure = true
                    HeadTrainResult.SKIPPED -> Unit
                }
            }

            when {
                hardFailure -> {
                    recordFailure()
                    TrainingOutcome.FAILED_RETRY
                }
                published -> {
                    markAttemptCompleted(now, totalRows)
                    circuitBreaker.reset()
                    basalNeuralLearner.reloadModels()
                    log.info(LTag.AIMI, "$TAG: training complete — models reloaded ($totalRows CSV rows)")
                    TrainingOutcome.SUCCESS
                }
                else -> {
                    // An attempt that ran to completion without beating the incumbent still counts.
                    //
                    // The rate limit and the min-new-rows gate both keyed on the last *publish*. Once a
                    // model stopped being beaten, `newRows` kept growing past the threshold and nothing
                    // ever reset the clock — so a full 200+300-epoch training over the whole CSV ran on
                    // every tick, forever, on a phone.
                    markAttemptCompleted(now, totalRows)
                    log.debug(LTag.AIMI, "$TAG: candidate did not beat the incumbent — attempt recorded")
                    TrainingOutcome.SKIPPED
                }
            }
        } catch (e: Exception) {
            recordAttempt(AttemptReason.FAILED, 0)
            recordFailure()
            log.error(LTag.AIMI, "$TAG: training exception", e)
            TrainingOutcome.FAILED_RETRY
        }
    }

    private enum class HeadTrainResult { PUBLISHED, SKIPPED, FAILED }

    /** Basal head on [inputs] / [targets] (time order), split 80/20 in time. */
    private fun trainBasalHead(inputs: List<FloatArray>, targets: List<DoubleArray>): HeadTrainResult {
        val cut = (inputs.size * 0.8).toInt().coerceIn(1, inputs.size - 1)
        val weightsPath = storage.file(BASAL_WEIGHTS)
        val config = TrainingConfig(learningRate = 0.0005, epochs = 200, patience = 20)
        val published = trainAndMaybePublish(
            weightsPath = weightsPath,
            trainInputs = inputs.subList(0, cut),
            trainTargets = targets.subList(0, cut),
            valInputs = inputs.subList(cut, inputs.size),
            valTargets = targets.subList(cut, targets.size),
            config = config,
            outputRange = BasalHeadHealthGate.BASAL_OUTPUT_RANGE,
        )
        return when {
            published -> HeadTrainResult.PUBLISHED
            else -> HeadTrainResult.SKIPPED
        }
    }

    private fun trainT3cHead(parsed: BasalMlDataset): HeadTrainResult {
        val split = parsed.split80_20()
        val weightsPath = storage.file(T3C_WEIGHTS)
        val config = TrainingConfig(learningRate = 0.001, epochs = 300, patience = 20)
        val published = trainAndMaybePublish(
            weightsPath = weightsPath,
            trainInputs = split.trainInputs,
            trainTargets = split.trainT3cTargets,
            valInputs = split.valInputs,
            valTargets = split.valT3cTargets,
            config = config,
            outputRange = BasalHeadHealthGate.T3C_OUTPUT_RANGE,
        )
        return when {
            published -> HeadTrainResult.PUBLISHED
            else -> HeadTrainResult.SKIPPED
        }
    }

    /** Profile basal and ISF at a past time, read from the current profile (its time-of-day blocks). */
    private fun outcomeProfileOf(profile: EffectiveProfile) = object : BasalMlDatasetParser.OutcomeProfile {
        override fun basalUph(timestampMs: Long): Double = profile.getBasal(timestampMs)
        override fun isfMgdl(timestampMs: Long): Double {
            val local = Instant.fromEpochMilliseconds(timestampMs).toLocalDateTime(TimeZone.currentSystemDefault())
            return profile.getIsfMgdlTimeFromMidnight(local.hour * 3_600 + local.minute * 60 + local.second)
        }
    }

    /**
     * Trains a candidate and publishes it only if it passes every gate.
     *
     * The range probe runs on the bootstrap run too. It used to be switched off when there was no model on disk
     * yet, which let the very first candidate publish on nothing more than "the numbers are finite". A dead model
     * published that way then blocked every later candidate. Publishing no model is a safe outcome: the caller
     * falls back to the heuristic.
     *
     * The candidate has to beat the best constant predictor on the held-out rows ([MAX_BASELINE_MAE_RATIO]).
     * That is the quality gate: measured, a model trained on pure label noise moves MORE across the bg anchors
     * than a model that found the real function, so no spread threshold can do this job.
     *
     * The last gate is [BasalHeadHealthGate], the very check `BasalNeuralLearner` runs when it loads the file, at
     * the same probe point (the candidate's own input mean) and the same threshold. So a model this method
     * publishes is never refused by its own loader. The spread probe of `NeuralModelTrainer` is not armed for
     * these heads (no sweep values, spread 0): it probed at the training median, a different point. The check
     * that passed is written into the file as a stamp ([BasalHeadHealthGate.stampFields]); a file without it is
     * an older one and is judged by the older rule.
     *
     * `requireIncumbentBeat` is left off (the default) on purpose, same as `AimiSmbTrainer`. Comparing
     * against the model on disk is what froze this exact basal head for 40+ days: the model shipped on
     * 12 July 2026 answered a near-constant value, a constant hugs the label mean and so scores a
     * deceptively low validation loss, and every later candidate - however well trained - was rejected
     * for not beating it. The liveness gates above are the safe way to keep a bad model out; a val-loss
     * ratchet against a possibly-already-broken incumbent is not.
     */
    private fun trainAndMaybePublish(
        weightsPath: AimiPath,
        trainInputs: List<FloatArray>,
        trainTargets: List<DoubleArray>,
        valInputs: List<FloatArray>,
        valTargets: List<DoubleArray>,
        config: TrainingConfig,
        outputRange: ClosedFloatingPointRange<Double>,
    ): Boolean {
        return NeuralModelTrainer.trainAndPublish(
            storage = storage,
            weightsPath = weightsPath,
            split = NeuralModelTrainer.Split(trainInputs, trainTargets, valInputs, valTargets),
            config = config,
            inputSize = INPUT_SIZE,
            probeInput = BasalMlDatasetParser.representativeProbeInput(trainInputs),
            outputRange = outputRange,
            minOutputSpread = 0.0,
            maxBaselineErrorRatio = MAX_BASELINE_MAE_RATIO,
            finalGate = { candidate, baselineErrorRatio ->
                val verdict = BasalHeadHealthGate.check(candidate, outputRange, BasalHeadHealthGate.CONSTANT_SPREAD)
                if (verdict.ok) {
                    BasalHeadHealthGate.stampFields(baselineErrorRatio)
                } else {
                    log.info(
                        LTag.AIMI,
                        "$TAG: candidate ${storage.displayPath(weightsPath)} refused by the health gate: " +
                            "reason=${verdict.reason.name.lowercase()} out=${verdict.outputs} spread=${verdict.spread}",
                    )
                    null
                }
            },
            log = { log.info(LTag.AIMI, "$TAG: $it") },
        ) != null
    }

    /** Epoch ms of the last completed training run, or 0 if none yet. Read-only, dashboard-facing. */
    fun lastTrainedAtMs(): Long = lastTrainMs.load()

    /** True while the training circuit breaker is currently open (recent failures cooling down). */
    fun isCircuitOpenNow(): Boolean = circuitBreaker.isOpen()

    /** Read-only basal learner counters and weights-file metadata; no model load or training is triggered. */
    fun dashboardSnapshot(): BasalMlDashboardSnapshot {
        val weights = basalWeightsFile()
        val exists = storage.exists(weights)
        return BasalMlDashboardSnapshot(
            lastTrainedAtMs = lastTrainedAtMs(),
            sampleCount = basalNeuralLearner.getGovernanceSnapshot().sampleCount,
            circuitOpen = isCircuitOpenNow(),
            modelFileExists = exists,
            modelFileModifiedAtMs = if (exists) storage.lastModifiedMs(weights) else null,
            modelFileSizeBytes = if (exists) storage.sizeBytes(weights) else null,
            lastAttemptReason = lastAttemptReason,
            lastAttemptRows = lastAttemptRows,
            minRowsNeeded = BASAL_MIN_ROWS,
        )
    }

    /**
     * Where the basal adaptive weights live, for read-only metadata (dashboard use only).
     *
     * The reference returned a `java.io.File`. This branch keeps AIMI file access behind [AimiStorage],
     * so it returns an [AimiPath] instead: a caller asks the same storage for
     * [AimiStorage.exists] and [AimiStorage.lastModifiedMs], which is all the dashboard ever did with
     * the `File`. Nothing has to take the path apart, which [AimiPath]'s own contract forbids.
     *
     * The name keeps the reference's word "file" on purpose: `AimiSmbModelStore.modelFile` made the
     * same move on this branch and kept its name, so the two weight accessors read alike.
     */
    fun basalWeightsFile(): AimiPath = storage.file(BASAL_WEIGHTS)

    /** Keeps why the last attempt ended, for the dashboard. Never changes what the loop doses. */
    private fun recordAttempt(reason: AttemptReason, keptRows: Int) {
        lastAttemptReason = reason
        lastAttemptRows = keptRows
        log.info(LTag.AIMI, "$TAG: attempt ended as ${reason.name.lowercase()} ($keptRows kept rows)")
        publishDashboardUpdate()
    }

    private fun isCircuitOpen(now: Long): Boolean = circuitBreaker.isOpen(now)

    private fun recordFailure() {
        if (circuitBreaker.recordFailure()) {
            log.warn(LTag.AIMI, "$TAG: circuit breaker OPEN for 6h after ${TrainingCircuitBreaker.DEFAULT_MAX_FAILURES} failures")
        }
        publishDashboardUpdate()
    }

    private fun loadPersistedState() {
        val statePath = storage.file(STATE_FILE)
        if (!storage.exists(statePath)) return
        try {
            val text = storage.readText(statePath) ?: return
            val json = Json.parseToJsonElement(text).jsonObject
            lastTrainMs.store(json.optLongCompat("lastTrainMs", 0L))
            rowsAtLastTrain.store(json.optLongCompat("rowsAtLastTrain", 0L))
        } catch (e: Exception) {
            log.warn(LTag.AIMI, "$TAG: could not load training state", e)
        }
    }

    /**
     * Records that a training attempt ran to completion, whether or not it published a model.
     *
     * Both gates — the interval in [TRAIN_INTERVAL_MS] and [MIN_NEW_ROWS] — key on this. Recording it
     * only on publish meant a model that stopped being beaten left the clock frozen while the row
     * count kept growing, so the coordinator retrained on every tick indefinitely.
     */
    private fun markAttemptCompleted(nowMs: Long, totalRows: Long) {
        lastTrainMs.store(nowMs)
        rowsAtLastTrain.store(totalRows)
        persistState()
        publishDashboardUpdate()
    }

    private fun publishDashboardUpdate() {
        dashboardRevisionState.update { it + 1L }
    }

    private fun persistState() {
        try {
            val statePath = storage.file(STATE_FILE)
            storage.createParentDirectories(statePath)
            val json = buildJsonObject {
                put("lastTrainMs", lastTrainMs.load())
                put("rowsAtLastTrain", rowsAtLastTrain.load())
            }
            storage.writeText(statePath, json.toString())
        } catch (e: Exception) {
            log.warn(LTag.AIMI, "$TAG: could not persist training state", e)
        }
    }
}

/** Why rows were dropped while building the label set. Diagnostic only; never used for dosing. */
internal data class BasalMlParseStats(
    /** Rows dropped because insulin or carbs landed inside the label window. */
    val rejectedContaminated: Int = 0,
    /** Rows dropped because BG barely moved, so the response is not measurable. */
    val rejectedFlat: Int = 0,
    /** Rows dropped because the move and the needed correction point opposite ways. */
    val rejectedMixed: Int = 0,
    /** Rows kept without a censor check because the legacy CSV has no insulin / carb column. */
    val legacyUncensored: Int = 0,
    /** Rows dropped because the label window would have turned the label the other way. */
    val rejectedClampFlip: Int = 0,
) {
    override fun toString(): String =
        "contaminated=$rejectedContaminated flat=$rejectedFlat mixed=$rejectedMixed clampFlip=$rejectedClampFlip legacy=$legacyUncensored"
}

/** What happened to the rows of the outcome label set. Diagnostic only; never used for dosing. */
internal data class BasalOutcomeStats(
    val kept: Int,
    /** Kept rows whose label asks for more basal than the tick ran at. */
    val more: Int,
    /** Kept rows whose label asks for less. */
    val less: Int,
    /** Rows with a reading under 70 mg/dL in the outcome window. */
    val low: Int,
    /** Rows that asked for more during a fast rise or a declared meal, held at the scale the tick ran at. */
    val heldFastRise: Int,
    /** Rows dropped because the label window would have turned the label the other way. */
    val clampFlip: Int,
    /** Rows with too few readings 45..120 min later. */
    val noOutcome: Int,
    /** Rows with no profile basal or ISF. */
    val noProfile: Int,
) {
    private fun pct(n: Int) = if (kept == 0) 0 else (100L * n / kept).toInt()

    override fun toString(): String =
        "kept=$kept more=${pct(more)}% less=${pct(less)}% low=$low heldFastRise=$heldFastRise " +
            "clampFlip=$clampFlip noOutcome=$noOutcome noProfile=$noProfile"
}

/** The outcome label set of the basal head. Rows are in time order. */
internal class BasalOutcomeDataset(
    val inputs: List<FloatArray>,
    val targets: List<DoubleArray>,
    val stats: BasalOutcomeStats,
)

/** Parsed rows from `basal_adaptive_records.csv` with basal and T3C labels. */
internal data class BasalMlDataset(
    val inputs: List<FloatArray>,
    val basalTargets: List<DoubleArray>,
    val t3cTargets: List<DoubleArray>,
    val stats: BasalMlParseStats = BasalMlParseStats(),
) {
    val rowCount: Int get() = inputs.size

    data class Split(
        val trainInputs: List<FloatArray>,
        val valInputs: List<FloatArray>,
        val trainBasalTargets: List<DoubleArray>,
        val valBasalTargets: List<DoubleArray>,
        val trainT3cTargets: List<DoubleArray>,
        val valT3cTargets: List<DoubleArray>,
    )

    fun split80_20(): Split {
        val splitIdx = (inputs.size * 0.8).toInt().coerceAtLeast(1).coerceAtMost(inputs.size - 1)
        return Split(
            trainInputs = inputs.subList(0, splitIdx),
            valInputs = inputs.subList(splitIdx, inputs.size),
            trainBasalTargets = basalTargets.subList(0, splitIdx),
            valBasalTargets = basalTargets.subList(splitIdx, basalTargets.size),
            trainT3cTargets = t3cTargets.subList(0, splitIdx),
            valT3cTargets = t3cTargets.subList(splitIdx, t3cTargets.size),
        )
    }
}

/**
 * The one place the basal / T3C label window is written down.
 *
 * The trainer clamps every label into this window, so a model can only have LEARNED a value inside it;
 * anything it asks for outside is extrapolation. `BasalNeuralLearner` therefore uses the same numbers as
 * its runtime clamp, and the two used to be two copies of the same literals with only a KDoc pointer
 * between them. They live here now so they cannot drift apart quietly, and
 * `BasalMlTrainingCoordinatorTest` fails if the runtime clamp stops matching.
 *
 * The basal FLOOR is the deliberate exception: the runtime floor is 0.80, strictly BELOW [BASAL_MIN].
 * That gap is load-bearing. When the label floor and the runtime floor are the same number, a saturated
 * label and a dead model produce the exact same multiplier, and that is what hid a constant model for 40
 * days in the field (raw output 0.19918, reported as 0.70 by the clamp). Do not close it.
 */
internal object BasalLabelWindow {

    /** Basal scale label floor. Must stay strictly ABOVE the runtime floor, see above. */
    const val BASAL_MIN = 0.85

    /** Basal scale label ceiling. */
    const val BASAL_MAX = 1.35

    /** T3C aggressiveness label floor. Same value as the runtime clamp floor. */
    const val T3C_MIN = 0.5

    /** T3C aggressiveness label ceiling. Same value as the runtime clamp ceiling. */
    const val T3C_MAX = 2.0
}

internal object BasalMlDatasetParser {

    /** Feature centroid for publish-time probe (replaces all-zero vector that never appears in training data). */
    fun representativeProbeInput(trainInputs: List<FloatArray>): FloatArray {
        if (trainInputs.isEmpty()) return neutralProbeInput()
        val size = trainInputs.first().size
        val acc = FloatArray(size)
        var used = 0
        for (row in trainInputs) {
            if (row.size != size) continue
            for (i in row.indices) acc[i] += row[i]
            used++
        }
        if (used == 0) return neutralProbeInput()
        val n = used.toFloat()
        for (i in acc.indices) acc[i] /= n
        return acc
    }

    /** Fallback probe when the train set is empty (should not happen in normal publish flow). */
    fun neutralProbeInput(): FloatArray {
        val base = floatArrayOf(100f, 1f, 0f, 30f, BasalMlSchema.MODEL_DURA_AVG.toFloat(), 0.5f)
        val physio = SmbRefinementFeatureSchema.latentFeatureValues(null) +
            SmbRefinementFeatureSchema.modeFeatureValues(null) +
            SmbRefinementFeatureSchema.causalFeatureValues(null)
        return base + physio
    }

    // 🩸 Alignement temporel du label. La cible d'apprentissage doit être le résultat RÉELLEMENT observé, donc
    // le BG mesuré ~30 min après le tick (colonne `bg` d'une ligne future), et NON la colonne `eventualBg` —
    // qui est une prédiction pkpd plancherée à 39 mg/dL (≈24 % des lignes) et produisait des labels fictifs
    // « crash à 39 » sur des BG réels normaux. On joint donc chaque ligne à son futur par timestamp.
    private const val LABEL_HORIZON_MS = 30L * 60_000        // cible : BG réalisé à +30 min
    private const val LABEL_HORIZON_MIN_MS = 20L * 60_000    // borne basse de la fenêtre d'acceptation
    private const val LABEL_HORIZON_MAX_MS = 45L * 60_000    // borne haute (au-delà = trop décorrélé)
    private const val MIN_VALID_BG = 40.0                    // en dessous = plancher/glitch capteur → ligne écartée
    private const val MAX_VALID_BG = 400.0
    private const val MAX_PLAUSIBLE_DELTA_MGDL = 150.0       // |bg − bgFutur| au-delà = glitch → écarté

    /**
     * Smallest measured BG move that still says something about the basal rate.
     *
     * The old rule used `actualDelta.coerceAtLeast(1.0)`, which turned every RISE into a fake 1 mg/dL
     * fall. The "ratio" then became a raw mg/dL error used as a multiplier, and the whole label set
     * collapsed onto three values (0.70 / 1.00 / 1.50). The guard is symmetric now: a move smaller
     * than this in either direction is noise, and the row is dropped instead of being repaired.
     */
    private const val MIN_ACTUAL_DELTA_MGDL = 3.0

    /** Below this distance to target the basal label is neutral (nothing to correct). */
    private const val BASAL_DEADBAND_MGDL = 3.0

    /** Same idea for the T3C head, which reacts later than the basal head. */
    private const val T3C_DEADBAND_MGDL = 5.0

    /** Response ratio bounds, applied BEFORE the damping so one odd row cannot dominate a batch. */
    private const val RAW_WEIGHT_MIN = 0.5
    private const val RAW_WEIGHT_MAX = 2.0

    /** Half of the measured correction is asked for, so the model moves in small steps. */
    private const val LABEL_DAMPING = 0.5

    /** Bolus (SMB or manual) inside the label window above this size makes the row unusable. */
    private const val BOLUS_CENSOR_U = 0.05

    /** Carbs on board above this size inside the label window make the row unusable. */
    private const val COB_CENSOR_G = 5.0

    /** IOB rise above the expected basal delivery that betrays an unrecorded bolus. */
    private const val IOB_JUMP_CENSOR_U = 0.25

    private const val MS_PER_HOUR = 3_600_000.0

    private class RawRow(
        val ts: Long,
        val bg: Double,
        val target: Double,
        val currentScale: Double,
        val currentAgg: Double,
        /** Basal rate set for this tick (U/h). Used to predict how much IOB basal alone can add. */
        val basalUph: Double,
        /** Total IOB at this tick (U). Used to spot a bolus landing inside a label window. */
        val iobU: Double,
        /** Insulin delivered outside basal at this tick (U); null when the CSV has no such column. */
        val bolusU: Double?,
        /** Carbs on board at this tick (g); null when the CSV has no such column. */
        val cobG: Double?,
        val features: FloatArray,
    )

    /** Result of the causal check on one label window. */
    private enum class WindowStatus {
        /** No insulin and no carbs entered the window: the BG move can be read as a basal response. */
        CLEAN,

        /** A bolus or carbs entered the window: the move is not a basal response. */
        CONTAMINATED,

        /** Legacy row: the CSV carries no bolus / carb column, so nothing can be proven either way. */
        LEGACY_UNKNOWN,
    }

    fun parse(storage: AimiStorage, csvPath: AimiPath): BasalMlDataset? {
        val raw = readRaw(storage, csvPath) ?: return null

        val inputs = mutableListOf<FloatArray>()
        val basalTargets = mutableListOf<DoubleArray>()
        val t3cTargets = mutableListOf<DoubleArray>()

        // 2) Cible = BG réalisé (vérité terrain) au lieu de la prédiction. Les lignes sans futur observable
        //    (fin de log / trou de données) sont écartées — on ne fabrique pas de label.
        var rejectedContaminated = 0
        var rejectedFlat = 0
        var rejectedMixed = 0
        var rejectedClampFlip = 0
        var legacyUncensored = 0

        for (i in raw.indices) {
            val r = raw[i]
            val realizedBg = realizedFutureBg(raw, i) ?: continue
            val actualDelta = r.bg - realizedBg          // > 0 when BG FELL
            if (abs(actualDelta) > MAX_PLAUSIBLE_DELTA_MGDL) continue
            val neededDelta = r.bg - r.target            // > 0 when ABOVE target

            // Causal check first: a window that also received a bolus or carbs says nothing about basal.
            when (windowStatus(raw, i)) {
                WindowStatus.CONTAMINATED -> {
                    rejectedContaminated++
                    continue
                }

                WindowStatus.LEGACY_UNKNOWN -> legacyUncensored++
                WindowStatus.CLEAN            -> Unit
            }

            val atTarget = abs(neededDelta) < BASAL_DEADBAND_MGDL
            if (!atTarget) {
                // Symmetric guard: the BG must really have moved, in either direction.
                if (abs(actualDelta) < MIN_ACTUAL_DELTA_MGDL) {
                    rejectedFlat++
                    continue
                }
                // A fall while above target, or a rise while below target, is a correction we can score.
                // The mixed cases (rise while above target, fall while below target) cannot be turned
                // into a multiplier, so the row is dropped instead of being given a made-up label.
                if ((actualDelta > 0) != (neededDelta > 0)) {
                    rejectedMixed++
                    continue
                }
            }

            val responseWeight = if (atTarget) 1.0 else correctionWeight(neededDelta, actualDelta)

            val dampedBasalWeight = 1.0 + (responseWeight - 1.0) * LABEL_DAMPING
            val idealScale = clampedBasalLabel(r.currentScale, r.currentScale * dampedBasalWeight)
            if (idealScale == null) {
                rejectedClampFlip++
                continue
            }

            val t3cWeight = if (abs(neededDelta) < T3C_DEADBAND_MGDL) 1.0 else responseWeight
            val idealAgg = (r.currentAgg * t3cWeight)
                .coerceIn(BasalLabelWindow.T3C_MIN, BasalLabelWindow.T3C_MAX)

            inputs.add(r.features)
            basalTargets.add(doubleArrayOf(idealScale))
            t3cTargets.add(doubleArrayOf(idealAgg))
        }

        if (inputs.isEmpty()) return null
        return BasalMlDataset(
            inputs = inputs,
            basalTargets = basalTargets,
            t3cTargets = t3cTargets,
            stats = BasalMlParseStats(
                rejectedContaminated = rejectedContaminated,
                rejectedFlat = rejectedFlat,
                rejectedMixed = rejectedMixed,
                rejectedClampFlip = rejectedClampFlip,
                legacyUncensored = legacyUncensored,
            ),
        )
    }

    /**
     * Clamps a basal label into [BasalLabelWindow], or returns null when the clamp would turn the label
     * the other way.
     *
     * The label floor (0.85) sits above the runtime floor (0.80) on purpose, see [BasalLabelWindow]. So a
     * row recorded at 0.80 that asks for LESS basal used to get the label 0.85, which is MORE than the
     * scale it ran at: the model learned the opposite of what the outcome said. The same can happen at
     * the ceiling. Such a row cannot be written inside the window, so it is dropped.
     */
    internal fun clampedBasalLabel(currentScale: Double, wanted: Double): Double? {
        val clamped = wanted.coerceIn(BasalLabelWindow.BASAL_MIN, BasalLabelWindow.BASAL_MAX)
        if (wanted < currentScale && clamped > currentScale) return null
        if (wanted > currentScale && clamped < currentScale) return null
        return clamped
    }

    /**
     * Profile values the outcome label needs at a past time: the basal rate of the profile (U/h) and
     * the ISF (mg/dL per U). Null when unknown; the row is then skipped.
     */
    interface OutcomeProfile {

        fun basalUph(timestampMs: Long): Double?
        fun isfMgdl(timestampMs: Long): Double?
    }

    // ---- Outcome label (basal head) ----

    /** The outcome is read from this long after the tick ... */
    private const val OUTCOME_FROM_MS = 45L * 60_000

    /** ... to this long after it. */
    private const val OUTCOME_TO_MS = 120L * 60_000

    /** Fewer readings than this inside the outcome window: the outcome is not known. */
    private const val OUTCOME_MIN_READINGS = 6

    /** A reading under this inside the outcome window means the decision gave too much insulin. */
    private const val OUTCOME_LOW_MGDL = 70.0

    /** The label asked after a low: this fraction of the scale the tick ran at. */
    private const val OUTCOME_LOW_FACTOR = 0.85

    /** The outcome is turned into insulin spread over this many hours of basal. */
    private const val OUTCOME_BASAL_HOURS = 1.25

    /**
     * Rise over [OUTCOME_RISE_STEP_MS] above this means a meal or a fast rise: basal does not learn MORE.
     *
     * This was 10 mg/dL and that was too low. 10 mg over 15 minutes is 0.67 mg/dL per minute, which is a
     * slow rise, not a meal. On one user's 44 days (18 040 rows) 22 % of ALL single 15-minute steps were
     * above 10 mg/dL, and the rule takes the largest of 8 steps, so it fired almost every time: it removed
     * 7 892 of the 10 909 requests for MORE, 72 %. The corpus then asked for LESS basal about twice as
     * often as for MORE, so the head could hardly learn the other direction at all.
     *
     * 20 mg/dL per 15 minutes is about the 90th percentile of a single step on that trace, which is the
     * size of a real meal rise rather than of ordinary noise.
     *
     * Be clear about what was NOT shown. It was NOT shown that the rows this move releases really needed
     * more basal. The obvious test - does the glucose come back down by itself, which is what a meal does -
     * cannot be read here, because the later window also holds whatever insulin the loop gave meanwhile,
     * and that differs by a factor of ten between the groups (1.5 U for the rows already allowed, 4.0 U
     * for the released rows, 14.8 U for the rows still held). After standardising for how far above target
     * the window sat, the released rows look like the HELD rows on that test, not like the allowed ones.
     * Answering it properly needs a counterfactual that this data cannot give.
     *
     * What holds is weaker, and is the reason for the change:
     *  - the structure. At 10 the corpus asks for LESS about twice as often as for MORE. A label that can
     *    hardly move one way cannot teach a policy that must move both ways.
     *  - the safety bound. The released rows are not followed by more lows than the rows already allowed
     *    (12.5 % against 15.1 % between 2 and 4 hours later). That is read from raw CGM, so no label enters it.
     *  - the cost. The mean label moves from 1.028 to 1.055, which is 2.6 % more basal asked for, about
     *    0.34 U per day at a profile basal of 0.54 U/h. The head itself stays clamped.
     *
     * One side effect to know about: raising the limit turns held rows into rows that ask for MORE, and a
     * row that asks for MORE while its anchor sits above [BasalLabelWindow.BASAL_MAX] is dropped by
     * `clampedBasalLabel`. The corpus at 20 is therefore a strict subset of the corpus at 10, 250 rows
     * smaller. That is a property of the anchor, not of this limit.
     */
    private const val OUTCOME_FAST_RISE_MGDL = 20.0
    private const val OUTCOME_RISE_STEP_MS = 15L * 60_000

    /** A reading this close to the asked time stands for it. */
    private const val OUTCOME_NEAR_MS = 6L * 60_000

    /**
     * Builds the OUTCOME label set: the decision of each tick is judged by what the BG did 45 to 120
     * minutes later, whatever was given in between (basal and SMB). This is the label the basal head
     * trains on.
     *
     * - A low (< 70) in the window asks for less basal.
     * - Otherwise the gap between the mean BG of the window and the target is turned into insulin
     *   (`gap / ISF`), spread over [OUTCOME_BASAL_HOURS] of profile basal, and half of it is asked for.
     * - MORE basal is learned only from a slow drift. When the BG rose more than [OUTCOME_FAST_RISE_MGDL]
     *   in any 15 minutes of the 0..120 min window, or carbs were declared, the label stays at the scale
     *   the tick ran at. A fast rise is a meal or a rise that SMB handles; basal must not learn
     *   "rise → more basal" from it. Measured on a UAM user (35 days): without this rule the label asked
     *   for MORE on 76 % of rising ticks, with it 22 %. That reading came from ONE person. On another
     *   trace the same rule at the same limit cancelled 72 % of every request for MORE, which is why
     *   [OUTCOME_FAST_RISE_MGDL] is now 20 and not 10; read its note before changing it again, and
     *   re-measure on the trace in front of you rather than trusting either number.
     */
    fun parseOutcome(
        storage: AimiStorage,
        csvPath: AimiPath,
        profile: OutcomeProfile,
        fastRiseMgdl: Double = OUTCOME_FAST_RISE_MGDL,
    ): BasalOutcomeDataset? {
        val raw = readRaw(storage, csvPath) ?: return null
        val ts = LongArray(raw.size) { raw[it].ts }
        val inputs = mutableListOf<FloatArray>()
        val targets = mutableListOf<DoubleArray>()
        var noOutcome = 0
        var noProfile = 0
        var low = 0
        var more = 0
        var less = 0
        var heldFastRise = 0
        var clampFlip = 0

        for (i in raw.indices) {
            val r = raw[i]
            val from = lowerBound(ts, r.ts + OUTCOME_FROM_MS)
            val to = lowerBound(ts, r.ts + OUTCOME_TO_MS + 1)
            if (to - from < OUTCOME_MIN_READINGS) {
                noOutcome++
                continue
            }
            var sum = 0.0
            var min = Double.MAX_VALUE
            for (j in from until to) {
                sum += raw[j].bg
                if (raw[j].bg < min) min = raw[j].bg
            }
            val wanted: Double
            if (min < OUTCOME_LOW_MGDL) {
                low++
                wanted = r.currentScale * OUTCOME_LOW_FACTOR
            } else {
                val basal = profile.basalUph(r.ts)?.takeIf { it.isFinite() && it > 0.0 }
                val isf = profile.isfMgdl(r.ts)?.takeIf { it.isFinite() && it > 0.0 }
                if (basal == null || isf == null) {
                    noProfile++
                    continue
                }
                val missingU = (sum / (to - from) - r.target) / isf
                val asked = r.currentScale * (1.0 + LABEL_DAMPING * missingU / (basal * OUTCOME_BASAL_HOURS))
                wanted = if (asked > r.currentScale && (fastRise(raw, ts, i, fastRiseMgdl) || (r.cobG ?: 0.0) > COB_CENSOR_G)) {
                    heldFastRise++
                    r.currentScale
                } else asked
            }
            val label = clampedBasalLabel(r.currentScale, wanted)
            if (label == null) {
                clampFlip++
                continue
            }
            if (label > r.currentScale) more++ else if (label < r.currentScale) less++
            inputs.add(r.features)
            targets.add(doubleArrayOf(label))
        }
        if (inputs.isEmpty()) return null
        return BasalOutcomeDataset(
            inputs = inputs,
            targets = targets,
            stats = BasalOutcomeStats(
                kept = inputs.size,
                more = more,
                less = less,
                low = low,
                heldFastRise = heldFastRise,
                clampFlip = clampFlip,
                noOutcome = noOutcome,
                noProfile = noProfile,
            ),
        )
    }

    /**
     * True when the BG rose more than [limitMgdl] in some 15 minutes of the 0..120 min window of row [i].
     *
     * [limitMgdl] is a parameter only so a bench can sweep it; every caller in the app passes the
     * default [OUTCOME_FAST_RISE_MGDL].
     */
    private fun fastRise(raw: List<RawRow>, ts: LongArray, i: Int, limitMgdl: Double): Boolean {
        val start = raw[i].ts
        var step = 0L
        while (step < OUTCOME_TO_MS) {
            val a = bgNear(raw, ts, start + step)
            val b = bgNear(raw, ts, start + step + OUTCOME_RISE_STEP_MS)
            if (a != null && b != null && b - a > limitMgdl) return true
            step += OUTCOME_RISE_STEP_MS
        }
        return false
    }

    /** BG of the reading closest to [atMs], if one is within [OUTCOME_NEAR_MS]. */
    private fun bgNear(raw: List<RawRow>, ts: LongArray, atMs: Long): Double? {
        val k = lowerBound(ts, atMs)
        var best: Int? = null
        for (j in intArrayOf(k - 1, k)) {
            if (j < 0 || j >= ts.size || abs(ts[j] - atMs) > OUTCOME_NEAR_MS) continue
            val current = best
            if (current == null || abs(ts[j] - atMs) < abs(ts[current] - atMs)) best = j
        }
        return best?.let { raw[it].bg }
    }

    /** First index whose value is >= [key]; [sorted] must be ascending. */
    private fun lowerBound(sorted: LongArray, key: Long): Int {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] < key) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** Reads, filters (plausible BG) and sorts the CSV rows. Null when the file cannot be used. */
    private fun readRaw(storage: AimiStorage, csvPath: AimiPath): List<RawRow>? {
        val headerLine = storage.readFirstLine(csvPath) ?: return null
        val header = headerLine.split(",")
        val iTs = header.indexOf("timestamp")
        val iBg = header.indexOf("bg")
        val iBasal = header.indexOf("basal")
        val iTarget = header.indexOf("target")
        val iAccel = header.indexOf("accel")
        val iDuraMin = header.indexOf("duraMin")
        val iDuraAvg = header.indexOf("duraAvg")
        val iIob = header.indexOf("iob")
        val iBasalScale = header.indexOf("basalScale")
        val iT3cAgg = header.indexOf("t3cAgg")
        // Causal columns (added later than the rest). Absent = legacy row, see [WindowStatus].
        val iBolus = header.indexOf(BasalCsvSchema.COL_BOLUS_U)
        val iCob = header.indexOf(BasalCsvSchema.COL_COB_G)

        val required = listOf(iTs, iBg, iBasal, iTarget, iAccel, iDuraMin, iDuraAvg, iIob, iBasalScale, iT3cAgg)
        if (required.any { it < 0 }) return null
        val requiredMaxIdx = required.max()

        // Physio-context columns (mirror of the SMB schema). Read by name; absent column OR short (legacy) row →
        // neutral value → schema versioning + neutral backfill so the pre-physio history keeps training.
        val physioNames = SmbRefinementFeatureSchema.latentFeatureNames +
            SmbRefinementFeatureSchema.modeFeatureNames +
            SmbRefinementFeatureSchema.causalFeatureNames
        val neutralPhysio = SmbRefinementFeatureSchema.latentFeatureValues(null) +
            SmbRefinementFeatureSchema.modeFeatureValues(null) +
            SmbRefinementFeatureSchema.causalFeatureValues(null)
        val physioIdx = physioNames.map { header.indexOf(it) }

        // 1) Parse + filtre de validité (BG plausible), puis tri chronologique pour la jointure du label.
        //
        // Walked with forEachLine, not readLines: this CSV gains a row every loop tick and is never
        // truncated, so loading the whole file as a List<String> is an unbounded-memory read on a
        // journal that keeps growing. See AimiStorage.forEachLine.
        val raw = ArrayList<RawRow>()
        var dataLineCount = 0
        var lineIndex = 0
        val walkedOk = storage.forEachLine(csvPath) { line ->
            lineIndex++
            if (lineIndex == 1) return@forEachLine // header, already parsed via readFirstLine
            dataLineCount++
            val cols = line.split(",")
            // Require only the base columns (physio columns are optional → neutral backfill for legacy rows).
            if (cols.size <= requiredMaxIdx) return@forEachLine
            val ts = cols[iTs].toLongOrNull() ?: return@forEachLine
            val bg = cols[iBg].toDoubleOrNull() ?: return@forEachLine
            if (!bg.isFinite() || bg < MIN_VALID_BG || bg > MAX_VALID_BG) return@forEachLine
            val basal = cols[iBasal].toFloatOrNull() ?: return@forEachLine
            val accel = cols[iAccel].toFloatOrNull() ?: return@forEachLine
            val duraMin = cols[iDuraMin].toFloatOrNull() ?: return@forEachLine
            // The duraAvg column stays required (old files have it), but its value never reaches the
            // model: slot 4 is held at BasalMlSchema.MODEL_DURA_AVG, as at run time.
            if (cols[iDuraAvg].toFloatOrNull() == null) return@forEachLine
            val iob = cols[iIob].toFloatOrNull() ?: return@forEachLine
            val target = cols[iTarget].toDoubleOrNull() ?: return@forEachLine
            val currentScale = cols[iBasalScale].toDoubleOrNull() ?: return@forEachLine
            val currentAgg = cols[iT3cAgg].toDoubleOrNull() ?: return@forEachLine
            val physio = FloatArray(physioNames.size) { j ->
                val idx = physioIdx[j]
                if (idx >= 0) cols.getOrNull(idx)?.toFloatOrNull() ?: neutralPhysio[j] else neutralPhysio[j]
            }
            val bolusU = if (iBolus >= 0) cols.getOrNull(iBolus)?.toDoubleOrNull()?.takeIf { it.isFinite() } else null
            val cobG = if (iCob >= 0) cols.getOrNull(iCob)?.toDoubleOrNull()?.takeIf { it.isFinite() } else null
            raw.add(
                RawRow(
                    ts = ts,
                    bg = bg,
                    target = target,
                    currentScale = currentScale,
                    currentAgg = currentAgg,
                    basalUph = basal.toDouble(),
                    iobU = iob.toDouble(),
                    bolusU = bolusU,
                    cobG = cobG,
                    features = floatArrayOf(bg.toFloat(), basal, accel, duraMin, BasalMlSchema.MODEL_DURA_AVG.toFloat(), iob) + physio,
                )
            )
        }
        if (!walkedOk) return null
        if (dataLineCount < 1) return null // same as the old "allLines.size < 2" (header + >=1 data line)
        if (raw.size < 2) return null
        raw.sortBy { it.ts }
        return raw
    }

    /**
     * How much of the needed correction the basal rate actually delivered, as a multiplier for the
     * current scale.
     *
     * Both deltas point the same way when this is called, so `achieved` is positive.
     * - Above target: `achieved` below 1 means the fall was too slow, so ask for MORE basal.
     * - Below target: `achieved` below 1 means the recovery was too slow, so ask for LESS basal.
     *
     * The ratio therefore has to be inverted above target. Using one single `needed / actual` ratio for
     * both sides would tell the model to raise basal while the user is low and still climbing back.
     */
    private fun correctionWeight(neededDelta: Double, actualDelta: Double): Double {
        val achieved = actualDelta / neededDelta
        val weight = if (neededDelta > 0) 1.0 / achieved else achieved
        if (!weight.isFinite()) return 1.0
        return weight.coerceIn(RAW_WEIGHT_MIN, RAW_WEIGHT_MAX)
    }

    /**
     * Tells whether the label window of row [i] was driven by basal alone.
     *
     * The 30-minute BG move used to be attributed entirely to basal, with nothing checking whether an
     * SMB, a manual bolus or a meal landed in the same window. Even a perfect regressor then learns
     * the wrong function. Two checks run here:
     * 1. the explicit `bolusU` / `cobG` columns when the CSV carries them;
     * 2. an IOB jump larger than what the recorded basal rates alone can deliver, which also catches
     *    old rows written before those columns existed.
     */
    private fun windowStatus(rows: List<RawRow>, i: Int): WindowStatus {
        val r = rows[i]
        val hasExplicitColumns = r.bolusU != null || r.cobG != null
        if (r.cobG != null && r.cobG > COB_CENSOR_G) return WindowStatus.CONTAMINATED
        // The anchor row's own bolus counts too. `bolusU` on row i is the insulin delivered at this tick plus
        // whatever landed since the tick before, so it acts DURING this row's label window. Only the future rows
        // used to be checked, and the IOB-jump fallback cannot see this case either: the IOB is already high at the
        // anchor, so there is no jump left to spot.
        if (r.bolusU != null && r.bolusU > BOLUS_CENSOR_U) return WindowStatus.CONTAMINATED

        val maxTs = r.ts + LABEL_HORIZON_MAX_MS
        var expectedBasalU = 0.0
        var prevTs = r.ts
        var prevRate = r.basalUph
        var maxIob = r.iobU
        for (j in i + 1 until rows.size) {
            val f = rows[j]
            if (f.ts > maxTs) break
            if (f.bolusU != null && f.bolusU > BOLUS_CENSOR_U) return WindowStatus.CONTAMINATED
            if (f.cobG != null && f.cobG > COB_CENSOR_G) return WindowStatus.CONTAMINATED
            val dtHours = (f.ts - prevTs) / MS_PER_HOUR
            if (dtHours > 0.0) expectedBasalU += prevRate.coerceAtLeast(0.0) * dtHours
            prevTs = f.ts
            prevRate = f.basalUph
            if (f.iobU > maxIob) maxIob = f.iobU
        }
        // IOB decay is ignored on purpose, so this only fires on a clear jump.
        if (maxIob - r.iobU > expectedBasalU + IOB_JUMP_CENSOR_U) return WindowStatus.CONTAMINATED

        return if (hasExplicitColumns) WindowStatus.CLEAN else WindowStatus.LEGACY_UNKNOWN
    }

    /**
     * BG réellement mesuré ~[LABEL_HORIZON_MS] après la ligne [i] : ligne future dont le timestamp est le plus
     * proche de la cible, dans la fenêtre [[LABEL_HORIZON_MIN_MS], [LABEL_HORIZON_MAX_MS]]. `null` si aucune
     * (fin du log ou trou de données) → la ligne ne peut pas être labellisée. [rows] doit être trié par ts.
     */
    private fun realizedFutureBg(rows: List<RawRow>, i: Int): Double? {
        val base = rows[i].ts
        val targetTs = base + LABEL_HORIZON_MS
        val minTs = base + LABEL_HORIZON_MIN_MS
        val maxTs = base + LABEL_HORIZON_MAX_MS
        var best: Double? = null
        var bestDiff = Long.MAX_VALUE
        for (j in i + 1 until rows.size) {
            val ts = rows[j].ts
            if (ts < minTs) continue
            if (ts > maxTs) break
            val diff = abs(ts - targetTs)
            if (diff < bestDiff) {
                bestDiff = diff
                best = rows[j].bg
            }
        }
        return best
    }
}
