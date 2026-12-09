package app.aaps.plugins.aps.openAPSAIMI.parity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A replay must be fed from the capture alone. A recording and its replay run in the same process
 * here, so a value the recording left in a process-wide place could help the replay, and the gate
 * G1 (`AimiG1ReplayTest`) would pass by accident. These tests hold that it cannot.
 *
 * Robolectric is needed because the full tick loads classes that touch Android storage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AimiReplayLeftoverTest {

    private val scenarios: List<AimiReplayScenario> = listOf(
        AimiReplayScenarios.quietFallFoldsSensitivityRatio,
        AimiReplayScenarios.flatAtTarget,
    )

    private fun diffs(session: AimiRigSession, replayed: List<AimiReplayedTick>): List<AimiTickDiff> =
        session.captures.indices.map { AimiReplayDiff.compare(session.captures[it], replayed[it], session.sideEffects[it]) }

    private fun inexactTicks(diffs: List<AimiTickDiff>): List<String> = diffs.filterNot { it.exact }.map { diff ->
        "tick ${diff.tickIndex}: " + (diff.resultDifferences + diff.textDifferences + diff.tickEffectDifferences).take(3).joinToString { it.take(160) }
    }

    /**
     * Between the recording and the replay, the process-wide values get other values than a new
     * process has (`AimiRigProcessStatics.fillWithLeftovers`). The replay must still be exact: it
     * starts as a new process would. The same for a second recording: it gives the same results.
     */
    @Test
    fun `a session does not depend on what the session before left in the process`() {
        for (scenario in scenarios) {
            val session = AimiReplayRig.record(scenario)

            AimiRigProcessStatics.fillWithLeftovers()
            val replayed = AimiReplayRig.replay(captures = session.captures, recordedClockCallers = session.clockCallers, unwritableFiles = scenario.unwritableFiles)
            AimiRigProcessStatics.fillWithLeftovers()
            val again = AimiReplayRig.record(scenario, recording = false)

            assertEquals("replay of '${scenario.name}' after leftovers", emptyList<String>(), inexactTicks(diffs(session, replayed)))
            for (index in session.results.indices) {
                val (numbers, texts) = AimiReplayDiff.resultDifferences(session.results[index], again.results[index])
                assertEquals("'${scenario.name}', tick $index, recording | recording after leftovers", emptyList<String>(), numbers + texts)
            }
        }
    }

    /**
     * The ISF of the profile that the shell notes before a tick is an input of the tick, so the
     * capture holds it and the replay notes it again. A capture without it (a file written before
     * the value was recorded) still replays, but not exactly: the sensitivity estimator of the
     * replay takes no sample, so its state record is missing and the decision line differs.
     *
     * This also holds that the comparison looks at the effects of a tick: the result of the tick is
     * the same in both replays, only the effects differ.
     */
    @Test
    fun `the profile ISF of the shell comes from the capture`() {
        val scenario = AimiReplayScenarios.quietFallFoldsSensitivityRatio
        val session = AimiReplayRig.record(scenario)
        val without = session.captures.map { capture -> capture.copy(fullArguments = capture.fullArguments?.copy(profileStaticIsfMgdl = null)) }

        val replayed = diffs(session, AimiReplayRig.replay(captures = session.captures, recordedClockCallers = session.clockCallers))
        val replayedWithout = diffs(session, AimiReplayRig.replay(captures = without, recordedClockCallers = session.clockCallers))

        assertEquals(List(session.captures.size) { 45.0 }, session.captures.map { it.fullArguments?.profileStaticIsfMgdl })
        assertEquals(emptyList<String>(), inexactTicks(replayed))
        assertEquals("no tick of the replay without the profile ISF is exact", 0, replayedWithout.count { it.exact })
        assertEquals(emptyList<String>(), replayedWithout.flatMap { it.resultDifferences + it.textDifferences })
        assertTrue(
            "the state record of the estimator is missing in the replay without the profile ISF",
            replayedWithout.any { diff -> diff.tickEffectDifferences.any { it.startsWith("Record SensitivityRatioState: 1 recorded | 0 replayed") } },
        )
    }
}
