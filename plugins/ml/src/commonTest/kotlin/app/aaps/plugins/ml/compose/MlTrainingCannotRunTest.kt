// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import app.aaps.plugins.aimilearning.corpus.residual.AimiResidualCorpusExclusion
import app.aaps.plugins.aimilearning.corpus.residual.ResidualCorpusExclusion
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import app.aaps.plugins.aimilearning.training.TrainingOutcome
import app.aaps.plugins.aimilearning.training.TrainingOutcomeKind
import app.aaps.plugins.aimilearning.training.TrainingOutcomeText
import app.aaps.plugins.ml.serving.RegistryStatus
import app.aaps.plugins.ml.training.MlTrainingRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the training card says to a person whose training does not run.
 *
 * All four cases here come from one real log: a run of 3079 rows that the engine refused with
 * `INSUFFICIENT_DATA` after keeping 1977 of them, 23 short of the minimum, while the screen showed
 * two split counters that both passed and called it an engine fault.
 */
class MlTrainingCannotRunTest {

    private val keptLine = "Kernel: DONNEES_INSUFFISANTES (fewer labelled rows than the minimum) kept=1977 ms=13"
    private val leftOutLine = "Left out: NO_BASELINE=1905 NO_PREDICTION_BG30=267 PENDING=18"

    private fun done(text: String) = lastTraining(MlTrainingRecord(lastStartMs = 0L, outcomeText = text)) as MlLastTraining.Done

    /** Built by the real encoder, so the test cannot drift from the stored format. */
    private fun outcomeText(kind: TrainingOutcomeKind, code: String?, detail: String) =
        TrainingOutcomeText.encode(
            TrainingOutcome(atMs = 1_700_000_000_000L, kind = kind, failureCode = code, corpusRows = 3079, detail = detail),
        )

    /**
     * The engine is not broken when it counts the rows and finds too few. That sentence is the most
     * frightening one on the screen and it was the one a normal user met most often.
     */
    @Test
    fun tooFewRowsIsNotReportedAsAnEngineFault() {
        val last = done(outcomeText(TrainingOutcomeKind.KERNEL_FAILED, "INSUFFICIENT_DATA", "$keptLine $leftOutLine"))
        assertEquals(MlTrainingResult.NOT_ENOUGH_DATA, last.result)
        assertNull(last.code, "the raw word stays in the log, not in the result line")
    }

    /** A real engine fault must still read as one. */
    @Test
    fun anotherKernelFailureStillReadsAsAFault() {
        val last = done(outcomeText(TrainingOutcomeKind.KERNEL_FAILED, "ABI_MISMATCH", "Kernel: ABI_MISMATCH"))
        assertEquals(MlTrainingResult.KERNEL_FAILED, last.result)
        assertEquals("ABI_MISMATCH", last.code)
    }

    /**
     * The number that decided, with the number it had to reach. The split counters it sat beside both
     * passed their own minimum, which is why nobody could see what was wrong.
     */
    @Test
    fun theDecidingNumberIsCarriedWithItsTarget() {
        val last = done(outcomeText(TrainingOutcomeKind.KERNEL_FAILED, "INSUFFICIENT_DATA", "$keptLine $leftOutLine"))
        assertEquals(1977, last.keptRows)
        assertEquals(TrainRunConstants.MIN_LABELLED_ROWS, last.keptNeeded)
        assertNull(last.samplesNeeded, "the engine's own number replaces the Kotlin estimate")
    }

    /** A run that never reached the engine has no kept count, and keeps the old estimate. */
    @Test
    fun aRunThatNeverReachedTheEngineHasNoKeptCount() {
        val last = done(outcomeText(TrainingOutcomeKind.NOT_ENOUGH_DATA, null, leftOutLine))
        assertNull(last.keptRows)
        assertEquals(TrainRunConstants.MIN_LABELLED_ROWS, last.samplesNeeded)
    }

    /**
     * The reasons are the answer to "why can I not train", and the run the engine refused is exactly
     * the one that used to hide them: they were read only for a Kotlin refusal.
     */
    @Test
    fun theReasonsAreShownOnAnEngineRefusalToo() {
        val last = done(outcomeText(TrainingOutcomeKind.KERNEL_FAILED, "INSUFFICIENT_DATA", "$keptLine $leftOutLine"))
        assertEquals(MlLeftOutReason.NoBaseline, last.mainReason, "the largest reason, not the whole list")
        assertTrue(last.leftOut!!.contains("NO_BASELINE=1905"), "the full list stays for support")
    }

    @Test
    fun theLargestReasonIsTheFirstOneWritten() {
        assertEquals(MlLeftOutReason.Pending, dominantLeftOut("PENDING=40 NO_BASELINE=2"))
        assertNull(dominantLeftOut(null))
        assertNull(dominantLeftOut("  "))
    }

    @Test
    fun anUnknownReasonKeepsItsNameInsteadOfBeingLost() {
        assertEquals(MlLeftOutReason.Other("SOMETHING_NEW"), dominantLeftOut("SOMETHING_NEW=4"))
    }

    /**
     * The guarantee that makes the plain sentences hold: a reason added to a corpus builder has no
     * entry here, falls to [MlLeftOutReason.Other], and this test fails before anybody sees a code.
     */
    @Test
    fun everyReasonACorpusBuilderCanEmitHasItsOwnCase() {
        val names = ResidualCorpusExclusion.entries.map { it.name } +
            AimiResidualCorpusExclusion.entries.map { it.name } +
            listOf("PENDING", "NO_REGIME", "IMPORTED_TWIN")
        names.forEach { name ->
            assertNotEquals(MlLeftOutReason.Other(name), leftOutReason(name), "$name has no sentence on the screen")
        }
    }

    /**
     * The screen and the button used to disagree: the worker refuses every automatic run while a
     * trial doses, and the screen said a run could start at the next loop run. "Train now" works,
     * because a manual run passes that gate.
     */
    @Test
    fun aRunningTrialIsSaidToHoldTheAutomaticTraining() {
        val next = nextTraining(
            pluginOn = true, kernelAvailable = true, registry = RegistryStatus.NotReadable,
            lastStartMs = 0L, nowMs = 10L, trialRunning = true,
        )
        assertEquals(MlTrainingNext.TrialRunning, next)
    }

    @Test
    fun withoutATrialNothingChanges() {
        val next = nextTraining(
            pluginOn = true, kernelAvailable = true, registry = RegistryStatus.NotReadable,
            lastStartMs = 0L, nowMs = 10L, trialRunning = false,
        )
        assertEquals(MlTrainingNext.ListNotReadable, next)
    }

    /** The plugin being off still comes first: a trial cannot hide a stopped plugin. */
    @Test
    fun theTrialDoesNotHideAStoppedPluginOrAMissingEngine() {
        val off = nextTraining(false, true, RegistryStatus.NotReadable, 0L, 10L, trialRunning = true)
        assertEquals(MlTrainingNext.PluginOff, off)
        val noEngine = nextTraining(true, false, RegistryStatus.NotReadable, 0L, 10L, trialRunning = true)
        assertEquals(MlTrainingNext.NoEngine, noEngine)
    }
}
