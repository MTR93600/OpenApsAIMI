package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.aimiWallClockMs
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorageHelper
import app.aaps.plugins.aps.openAPSAIMI.utils.AndroidAimiStorage
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.whenever
import java.io.File
import kotlin.math.exp
import kotlin.math.sin

/**
 * STALE_TRAINING_MS / force-after-inactivity gate on [BasalMlTrainingCoordinator].
 *
 * Matching tests from `origin/dev_OAPSAIMI` @ `b4f5704564` (unchanged on tip `a546722609`).
 * Study source set: the coordinator is androidMain (`AimiStorage`, `aimiWallClockMs`), so this
 * lives in `androidHostTest` + mockito. The tip file also holds parser / spread / pref-decoupling
 * locks (19 `@Test`); those are not this lot — study had no coordinator tests yet, and P3.7 is
 * the stale gate only.
 *
 * Names are camelCase (no backtick commas), same layout as
 * [app.aaps.plugins.aps.openAPSAIMI.tpo.TpoSessionManagerRevertTest].
 */
class BasalMlTrainingCoordinatorTest : TestBase() {

    @TempDir
    lateinit var tempDir: File

    private lateinit var csvFile: File
    private lateinit var storage: AimiStorage
    private lateinit var learner: BasalNeuralLearner
    private lateinit var preferences: Preferences

    @BeforeEach
    fun setupCoordinatorHarness() {
        csvFile = File(tempDir, "basal_adaptive_records.csv")
        writeSyntheticCsv(csvFile, rowCount = 120)

        val helper = mock<AimiStorageHelper>()
        whenever(helper.getAimiFile("basal_adaptive_records.csv")).thenReturn(csvFile)
        whenever(helper.getAimiFile("basal_adaptive_weights.json")).thenReturn(File(tempDir, "basal_adaptive_weights.json"))
        whenever(helper.getAimiFile("t3c_brain_weights.json")).thenReturn(File(tempDir, "t3c_brain_weights.json"))
        whenever(helper.getAimiFile("basal_ml_training_state.json")).thenReturn(File(tempDir, "basal_ml_training_state.json"))

        storage = AndroidAimiStorage(helper)
        preferences = mock<Preferences>()
        learner = BasalNeuralLearner(preferences, storage, aapsLogger)
    }

    @Test
    fun skipsWhenFewerThanMinNewRowsSinceLastTrain() = runBlocking {
        // A weights file already exists: this is the steady-state gate, not bootstrap, so MIN_NEW_ROWS
        // must still apply. lastTrainMs sits between TRAIN_INTERVAL_MS (1h) and STALE_TRAINING_MS (4h)
        // so neither the rate-limit skip nor the staleness bypass also apply — MIN_NEW_ROWS must be
        // the only thing this test exercises.
        //
        // Tip wrote `now - 5min`, which is inside TRAIN_INTERVAL_MS and would skip at the rate-limit
        // gate before this one. Study places lastTrainMs at 2h so the assertion matches the comment
        // (MIN_NEW_ROWS only). Clock is aimiWallClockMs(), not System.currentTimeMillis().
        File(tempDir, "basal_adaptive_weights.json").writeText("{}")
        val stateFile = File(tempDir, "basal_ml_training_state.json")
        val twoHoursAgo = aimiWallClockMs() - 2L * 60 * 60_000L
        stateFile.writeText("""{"lastTrainMs":$twoHoursAgo,"rowsAtLastTrain":110}""")

        val log = CapturingLogger()
        val freshCoordinator = BasalMlTrainingCoordinator(storage, learner, log, mock<ProfileFunction>())
        val outcome = freshCoordinator.runScheduledTraining()
        assertThat(outcome).isEqualTo(BasalMlTrainingCoordinator.TrainingOutcome.SKIPPED)
        assertThat(log.debugMessages.any { it.contains("new rows (need") }).isTrue()
    }

    @Test
    fun aStaleLastTrainedTimestampForcesTrainingEvenWithTooFewNewRows() = runBlocking {
        // Same setup as the min-new-rows skip above (too few new rows since last train), except
        // lastTrainMs is old enough to cross STALE_TRAINING_MS (4h) — training must be forced anyway,
        // proven the same deterministic way the tip uses: the "label set" debug log fires only once
        // the CSV has been parsed, and the min-new-rows skip line must not appear.
        File(tempDir, "basal_adaptive_weights.json").writeText("{}")
        val stateFile = File(tempDir, "basal_ml_training_state.json")
        val fiveHoursAgo = aimiWallClockMs() - 5L * 60 * 60_000L
        stateFile.writeText("""{"lastTrainMs":$fiveHoursAgo,"rowsAtLastTrain":110}""")

        val log = CapturingLogger()
        val freshCoordinator = BasalMlTrainingCoordinator(storage, learner, log, mock<ProfileFunction>())
        freshCoordinator.runScheduledTraining()

        assertThat(log.debugMessages.any { it.contains("label set") }).isTrue()
        assertThat(log.debugMessages.any { it.contains("new rows (need") }).isFalse()
    }

    @Test
    fun aLastTrainingTimeInTheFutureDoesNotHoldTraining() = runBlocking {
        // The phone clock went back three days after the last training. That time is now "in the
        // future", and the rate limit used to hold every training until the clock caught up.
        File(tempDir, "basal_adaptive_weights.json").writeText("{}")
        val stateFile = File(tempDir, "basal_ml_training_state.json")
        val threeDaysAhead = aimiWallClockMs() + 3L * 24 * 60 * 60_000L
        stateFile.writeText("""{"lastTrainMs":$threeDaysAhead,"rowsAtLastTrain":110}""")

        val log = CapturingLogger()
        val freshCoordinator = BasalMlTrainingCoordinator(storage, learner, log, mock<ProfileFunction>())
        freshCoordinator.runScheduledTraining()

        assertThat(log.debugMessages.any { it.contains("rate limit") }).isFalse()
        assertThat(log.debugMessages.any { it.contains("label set") }).isTrue()
    }

    @Test
    fun bootstrapIsNotBlockedByMinNewRowsWhenNoWeightsExistYet() = runBlocking {
        // No basal_adaptive_weights.json here (bootstrapNeeded = true). rowsAtLastTrain is set high enough
        // that newRows would be far below MIN_NEW_ROWS under the steady-state gate, simulating a persisted
        // counter left over from before a row-filtering rule change. The bootstrap path must still reach
        // training instead of waiting forever for newRows to climb back above the threshold.
        //
        // The eventual publish is stochastic (unseeded net), so this only asserts on the one thing the fix
        // changed: the MIN_NEW_ROWS gate must not be the reason for a skip.
        val log = CapturingLogger()
        val stateFile = File(tempDir, "basal_ml_training_state.json")
        stateFile.writeText("""{"lastTrainMs":0,"rowsAtLastTrain":100000}""")

        val freshCoordinator = BasalMlTrainingCoordinator(storage, learner, log, mock<ProfileFunction>())
        freshCoordinator.runScheduledTraining()

        assertThat(log.debugMessages.any { it.contains("new rows (need") }).isFalse()
    }

    @Test
    fun smbInEveryWindowStillReachesTraining() = runBlocking {
        // A user with an SMB in every label window has no row in the response label at all. The attempt
        // used to stop as "parse failed" before training, forever. The outcome label judges the result
        // instead, so the attempt must now run to the end (lastTrainedAtMs is set even when nothing is
        // published; only an attempt stopped early leaves it at 0).
        val bgs = List(200) { i -> 140.0 + 30.0 * sin(i / 9.0) }
        val lines = buildList {
            add("timestamp,bg,eventualBg,basal,target,accel,duraMin,duraAvg,iob,t3cAgg,basalScale,bolusU,cobG")
            bgs.forEachIndexed { i, bg -> add("${1_700_000_000_000L + i * 300_000L},$bg,39.0,1.0,100.0,0.1,30,45,0.5,1.0,1.0,0.3,0.0") }
        }
        csvFile.writeText(lines.joinToString("\n"))
        val profile = mock<EffectiveProfile> {
            on { getBasal(any()) } doReturn 1.0
            on { getIsfMgdlTimeFromMidnight(any()) } doReturn 100.0
        }
        val profileFunction = mock<ProfileFunction>()
        profileFunction.stub { onBlocking { getProfile() } doReturn profile }

        val freshCoordinator = BasalMlTrainingCoordinator(storage, learner, CapturingLogger(), profileFunction)
        freshCoordinator.runScheduledTraining()

        assertThat(freshCoordinator.lastTrainedAtMs()).isGreaterThan(0L)
    }

    @Test
    fun noRunningProfileDoesNotTrainTheBasalHeadOnTheResponseLabel() = runBlocking {
        // BasalMlTrainerWorker has no profile gate of its own, and ProfileFunction answers null until
        // the app has finished starting - exactly the state of a process WorkManager started itself
        // to run that worker. The basal head must then NOT fall back to the response label: a model
        // trained on it is published and reloaded like any other, and the adaptive basal key is on by
        // default, so the next tick would dose through it.
        //
        // The CSV written in setUp has 120 rows, above BASAL_MIN_ROWS (100), so the fallback would
        // fire here if nothing stopped it. No weights file exists, so the rate limit is bypassed too.
        val profileFunction = mock<ProfileFunction>() // getProfile() answers null

        val freshCoordinator = BasalMlTrainingCoordinator(storage, learner, CapturingLogger(), profileFunction)
        freshCoordinator.runScheduledTraining()

        assertThat(freshCoordinator.dashboardSnapshot().lastAttemptReason)
            .isEqualTo(BasalMlTrainingCoordinator.AttemptReason.NO_PROFILE)
        assertThat(File(tempDir, "basal_adaptive_weights.json").exists()).isFalse()
    }

    @Test
    fun aT3cPublishDoesNotOverwriteTheBasalAttemptReason() = runBlocking {
        // One field used to carry the reason for both heads, and the last writer won. With no running
        // profile the basal head records NO_PROFILE and trains nothing - but the T3C head keeps its own
        // label and still publishes, and that publish then rewrote the reason to PUBLISHED. The screen
        // said "a new model was saved" while the basal model had in fact trained on nothing, which is
        // the one question that line exists to answer.
        //
        // The CSV below is built so the T3C head really publishes, instead of asserting on a run that
        // may or may not have trained anything:
        //  - BG falls by a fixed 2 mg/dL per 5 min, so the measured 30-min move is 12 mg/dL on every row;
        //  - the target column is placed at bg - 12 * w, so the label of each row is exactly w;
        //  - w runs linearly from 0.6 to 2.0 with the BG, so the label is a straight line in feature 0.
        // That gives a label the net learns in a few epochs (far inside MAX_BASELINE_MAE_RATIO) and an
        // answer that moves with BG (far above BasalHeadHealthGate.CONSTANT_SPREAD).
        val rows = 80
        val lines = buildList {
            add("timestamp,bg,eventualBg,basal,target,accel,duraMin,duraAvg,iob,t3cAgg,basalScale,bolusU,cobG")
            for (i in 0 until rows) {
                val bg = 300.0 - 2.0 * i
                val weight = 0.6 + 1.4 * (300.0 - bg) / (2.0 * (rows - 1))
                val target = bg - 12.0 * weight
                add("${1_700_000_000_000L + i * 300_000L},$bg,39.0,1.0,$target,0.1,30,45,0.5,1.0,1.0,0.0,0.0")
            }
        }
        csvFile.writeText(lines.joinToString("\n"))
        val profileFunction = mock<ProfileFunction>() // getProfile() answers null

        val freshCoordinator = BasalMlTrainingCoordinator(storage, learner, CapturingLogger(), profileFunction)
        freshCoordinator.runScheduledTraining()

        // The T3C head published, so the old code had something to overwrite the reason with.
        assertThat(File(tempDir, "t3c_brain_weights.json").exists()).isTrue()
        assertThat(File(tempDir, "basal_adaptive_weights.json").exists()).isFalse()
        assertThat(freshCoordinator.dashboardSnapshot().lastAttemptReason)
            .isEqualTo(BasalMlTrainingCoordinator.AttemptReason.NO_PROFILE)
    }

    @Test
    fun dashboardSnapshotReadsOnlyBasalTrainingStateAndWeightsMetadata() {
        val weights = File(tempDir, "basal_adaptive_weights.json")
        weights.writeText("{}")
        File(tempDir, "basal_ml_training_state.json").writeText(
            """{"lastTrainMs":1700000000000,"rowsAtLastTrain":31}""",
        )
        val freshCoordinator = BasalMlTrainingCoordinator(storage, learner, CapturingLogger(), mock<ProfileFunction>())

        val snapshot = freshCoordinator.dashboardSnapshot()

        assertThat(snapshot.lastTrainedAtMs).isEqualTo(1_700_000_000_000L)
        assertThat(snapshot.sampleCount).isEqualTo(0)
        assertThat(snapshot.circuitOpen).isFalse()
        assertThat(snapshot.modelFileExists).isTrue()
        assertThat(snapshot.modelFileModifiedAtMs).isNotNull()
    }

    /** Study `AAPSLoggerTest` is final; capture debug lines the way the tip mockk verify did. */
    private class CapturingLogger : AAPSLogger {
        val debugMessages = mutableListOf<String>()

        override fun debug(message: String) = println("DEBUG: $message")
        override fun debug(enable: Boolean, tag: LTag, message: String) = debug(tag, message)
        override fun debug(tag: LTag, message: String) {
            debugMessages += message
            println("DEBUG: ${tag.tag} $message")
        }
        override fun debug(tag: LTag, accessor: () -> String) = debug(tag, accessor())
        override fun debug(tag: LTag, format: String, vararg arguments: Any?) = debug(tag, format)
        override fun warn(tag: LTag, message: String) = println("WARN: ${tag.tag} $message")
        override fun warn(tag: LTag, format: String, vararg arguments: Any?) = warn(tag, format)
        override fun info(tag: LTag, message: String) = println("INFO: ${tag.tag} $message")
        override fun info(tag: LTag, format: String, vararg arguments: Any?) = info(tag, format)
        override fun error(tag: LTag, message: String) = println("ERROR: ${tag.tag} $message")
        override fun error(message: String) = println("ERROR: $message")
        override fun error(message: String, throwable: Throwable) = println("ERROR: $message $throwable")
        override fun error(format: String, vararg arguments: Any?) = println("ERROR: $format")
        override fun error(tag: LTag, message: String, throwable: Throwable) = println("ERROR: ${tag.tag} $message $throwable")
        override fun error(tag: LTag, format: String, vararg arguments: Any?) = error(tag, format)
        override fun debug(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) =
            debug(tag, message)
        override fun info(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) =
            info(tag, message)
        override fun warn(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) =
            warn(tag, message)
        override fun error(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) =
            error(tag, message)
    }

    /**
     * BG closes about 60 % of the gap to target every 30 min, so it stays above target and really
     * falls: a correction the parser can score. Same fixture as the tip coordinator tests.
     */
    private fun writeSyntheticCsv(file: File, rowCount: Int) {
        val bgs = List(rowCount) { i -> 100.0 + 45.0 * exp(-0.1529 * i) }
        writeCsv(file, bgs)
    }

    /**
     * Writes a `basal_adaptive_records.csv` at 5-min cadence.
     *
     * eventualBg is deliberately floored to 39 on every row, to prove the label comes from the realized
     * future BG and not from that prediction column.
     */
    private fun writeCsv(file: File, bgs: List<Double>, target: Double = 100.0) {
        val header = "timestamp,bg,eventualBg,basal,target,accel,duraMin,duraAvg,iob,t3cAgg,basalScale"
        val startTs = 1_700_000_000_000L
        val stepMs = 5L * 60_000
        val lines = buildList {
            add(header)
            bgs.forEachIndexed { i, bg ->
                val ts = startTs + i * stepMs
                add("$ts,$bg,39.0,1.0,$target,0.1,30,45,0.5,1.0,1.0")
            }
        }
        file.writeText(lines.joinToString("\n"))
    }
}
