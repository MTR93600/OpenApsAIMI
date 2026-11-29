package app.aaps.plugins.aps.openAPSAIMI.parity

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Step C2.c of the Rust core plan: the tick uses one time, its own, and reads no clock.
 *
 * The rig notes every time read the tick thread makes during a tick: `aimiWallClockMs()`,
 * `DateUtil.now()` of the engine and `DateUtil.now()` of its collaborators. This test holds the
 * list of the places that still read, so that a change that adds a clock read to the tick fails.
 *
 * What the rig cannot see, and this test does not cover: a direct `Clock.System.now()`, a
 * `TimeZone.currentSystemDefault()`, and the functions of `DateUtil` that read the zone inside.
 *
 * Robolectric is needed because the full tick loads classes that touch Android storage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AimiTickTimeReadsTest {

    /** A read of [RigTimeReads] without its line numbers: `kind Class.function < Class.function`. */
    private fun place(kind: String, read: String): String = "$kind " + read.split(" < ").joinToString(" < ") { it.substringBeforeLast(':') }

    private fun places(reads: RigTimeReads): List<String> =
        reads.wallClock.map { place(WALL, it) } + reads.engineDateUtil.map { place(ENGINE, it) } + reads.collaboratorDateUtil.map { place(COLLABORATOR, it) }

    /**
     * Every place that reads a time on the tick thread, in any tick of any scenario, is in one of
     * the two known lists, and every place of the lists still reads.
     *
     * When this test fails because a place is new: do not add it to a list. Give that code the time
     * of the tick (`AimiTickTime`) instead. When it fails because a place reads no more: take it out
     * of its list.
     *
     * The test also writes what it measured to `build/reports/aimi-dose-lock/time-reads.txt`, with
     * the line of each read and how often it was made.
     */
    @Test
    fun `the tick thread reads a clock only at the known places`() {
        val seen = sortedSetOf<String>()
        val report = StringBuilder()
        for (scenario in AimiReplayScenarios.all) {
            val session = AimiReplayRig.record(scenario, recording = false)
            session.timeReads.forEach { seen += places(it) }
            report.appendLine("'${scenario.name}'")
            report.appendLine("  wall clock reads per tick: " + session.timeReads.joinToString(" ") { it.wallClock.size.toString() })
            report.appendLine("  DateUtil.now reads of the engine per tick: " + session.timeReads.joinToString(" ") { it.engineDateUtil.size.toString() })
            report.appendLine("  DateUtil.now reads of the collaborators per tick: " + session.timeReads.joinToString(" ") { it.collaboratorDateUtil.size.toString() })
            val withLines = session.timeReads.flatMap { reads ->
                reads.wallClock.map { "$WALL $it" } + reads.engineDateUtil.map { "$ENGINE $it" } + reads.collaboratorDateUtil.map { "$COLLABORATOR $it" }
            }
            for ((read, count) in withLines.groupingBy { it }.eachCount().toSortedMap()) report.appendLine("  $count x $read")
        }
        report.appendLine()
        report.appendLine("Every place, without lines:")
        seen.forEach { report.appendLine(it) }
        // The measured list as a file, for the person who has to bring the expected lists up to date.
        val file = File("build/reports/aimi-dose-lock/time-reads.txt")
        file.parentFile.mkdirs()
        file.writeText(report.toString())

        val known = (KEPT_READS + READS_STILL_TO_REMOVE).toSortedSet()
        assertEquals("a place is in both lists", KEPT_READS.size + READS_STILL_TO_REMOVE.size, known.size)
        assertEquals("new places that read a clock in the tick", emptyList<String>(), (seen - known).toList())
        assertEquals("places of the lists that read no clock any more", emptyList<String>(), (known - seen).toList())
    }

    private companion object {

        const val WALL = "wall"
        const val ENGINE = "engineDateUtil"
        const val COLLABORATOR = "collaboratorDateUtil"

        /**
         * Reads that stay a real clock on purpose: they measure how long a part of the tick took, or
         * they are the freshness test of a cache that a background job fills.
         */
        val KEPT_READS: List<String> = listOf(
            "wall AimiLoopTelemetry.appendRing < AimiLoopTelemetry.access",
            "wall AimiLoopTelemetry.appendRing < AimiLoopTelemetry.enterPhase",
            "wall AimiLoopTelemetry.enterPhase < BuildDecisionContextBootstrapKt.decideDecisionContextInitRtSosAndFlatShadow",
            "wall AimiLoopTelemetry.enterPhase < DecideMaxIobGateKt.decideMaxIobExceededTempBasal",
            "wall AimiLoopTelemetry.enterPhase < DecideSignalPrepPkpdKt.decideSignalPreparationPkpdRuntime",
            "wall AimiLoopTelemetry.enterPhase < DetermineBasalaimiSMB2\$runEarlyDetermineBasalStages\$out\$1.enterBootstrap",
            "wall AimiLoopTelemetry.enterPhase < DetermineBasalaimiSMB2.runAimiSnapshotMedicalJsonAndHormonitorExportStage",
            "wall DetermineBasalInvocationCaches.loadTdd24hTotalAmountState < DetermineBasalInvocationCaches.getTdd24hTotalAmountState",
            "wall DetermineBasalInvocationCaches.loadTddCalculate1DaySparseState < DetermineBasalInvocationCaches.getTddCalculate1DaySparseState",
            "wall DetermineBasalInvocationCaches.loadTirCalculate1Day65180State < DetermineBasalInvocationCaches.getTirCalculate1Day65180State",
            "wall DetermineBasalaimiSMB2.determine_basal",
        )

        /**
         * Reads that must go. Each gives an age or a duration that the tick compares with a threshold
         * or puts into a calculation. This list must only get shorter.
         *
         * It got longer once, on 2026-11-29, when new scenarios ran parts of the dose path that no
         * scenario had run before. Those places are converted now.
         *
         * Each part of the list says why its places are still here.
         */
        val READS_STILL_TO_REMOVE: List<String> = listOf(
            // Item 10 of step C2.c: the glucose status calculator goes with the next step (C2.d).
            "collaboratorDateUtil GlucoseStatusCalculatorAimi.compute < DetermineBasalaimiSMB2.computeGlucosePack",
            "collaboratorDateUtil GlucoseStatusCalculatorAimi.shouldRecompute < GlucoseStatusCalculatorAimi.getAimiFeatures",
            "collaboratorDateUtil GlucoseStatusCalculatorAimi.storeAndReturn < GlucoseStatusCalculatorAimi.compute",

            // The two reads that feed TPO. The `AimiTpo` of the rig does nothing, so no scenario runs
            // their effect. The second place is `applyTpoTickSmbCeiling(dateUtil.now())`.
            "engineDateUtil DetermineBasalaimiSMB2\$updatePhysioLatentState\$1.nowMs < DecidePhysioLatentKt.decideUpdatePhysioLatentState",
            "engineDateUtil DetermineBasalaimiSMB2.runRealtimePhysioIobProfilerAndInsulinObserver < DetermineBasalaimiSMB2.access",

            // Put back on the clock on 2026-11-29. With the time of the tick, a dominant pattern that
            // is exactly 20 minutes old is still held (`PhysiologicalPatternHysteresis`), and that
            // changes predictions of the dose lock. The author has to agree to that change first.
            "engineDateUtil DetermineBasalaimiSMB2.runRecursiveBeliefResolve < RunRecursiveBeliefResolveKt.decideRecursiveBeliefResolve",

            // Put back on the clock on 2026-11-29. The profiler counts the age of each IOB entry from
            // this read. The first entry has the time of the tick, so with the time of the tick its age
            // is exactly zero, the activity is exactly zero, and the insulin observer never confirms an
            // onset (`PKPD_OBS onset` changes in 29 ticks of the dose lock). The author has to decide.
            "wall InsulinActionProfiler.calculate < DetermineBasalaimiSMB2.runRealtimePhysioIobProfilerAndInsulinObserver",

            // Not converted yet on 2026-11-29: the time of the live RBT tick (episode memory). It is the
            // rest of item 9 of step C2.c.
            "engineDateUtil DetermineBasalaimiSMB2\$resolveAndWireRbtLiveTick\$1.nowMs < DecideRbtLiveTickKt.decideRbtLiveTick",
        )
    }
}
