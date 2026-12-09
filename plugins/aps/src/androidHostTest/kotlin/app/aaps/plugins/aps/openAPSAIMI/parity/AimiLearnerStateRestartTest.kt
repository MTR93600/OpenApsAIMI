package app.aaps.plugins.aps.openAPSAIMI.parity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * After a restart of the app, a learner goes on from the state its file holds.
 *
 * Each case runs one scenario with a restart two times: as it is, and with a state file that cannot
 * be written, so that the engine after the restart finds no file. The two sessions are the same up
 * to the restart, because the learner works from its memory there. After the restart they must
 * differ: that shows that the new engine loaded what the ticks before the restart left in the file.
 *
 * The test also writes what differs to `build/reports/aimi-dose-lock/learner-state-restart.txt`.
 *
 * Robolectric is needed because the full tick loads classes that touch Android storage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AimiLearnerStateRestartTest {

    /** A scenario with one restart, and the state [file] of the learner it is about. */
    private class Case(val scenario: AimiReplayScenario, val file: String)

    /** The file writes of the tick thread in one tick. A refused write counts as the same write. */
    private fun AimiRigSession.writes(tick: Int): List<String> = fileWrites[tick].ofTick.map { it.removeSuffix(REFUSED) }

    @Test
    fun `the engine after a restart loads the state the ticks before left in the file`() {
        val report = StringBuilder()
        for (case in CASES) {
            val name = case.scenario.name
            val restartTick = case.scenario.restartBeforeTicks.single()
            val kept = AimiReplayRig.record(case.scenario, recording = false)
            val lost = AimiReplayRig.record(case.scenario.withUnwritableFile("$name, ${case.file} cannot be written", case.file), recording = false)
            val stateWrite = "write /aimi/${case.file} "

            assertTrue(
                "$name: a tick before the restart saves ${case.file}",
                (0 until restartTick).any { tick -> kept.fileWrites[tick].ofTick.any { it.startsWith(stateWrite) && !it.endsWith(REFUSED) } },
            )
            report.appendLine("'$name', ${case.file}, restart before tick $restartTick")
            var differencesAfterRestart = 0
            for (tick in case.scenario.ticks.indices) {
                val (numbers, texts) = AimiReplayDiff.resultDifferences(kept.results[tick], lost.results[tick])
                val changedWrites = (kept.writes(tick) - lost.writes(tick).toSet()).map { it.substringBeforeLast(' ').substringBeforeLast(' ') }.distinct()
                if (tick < restartTick) {
                    assertEquals("$name, tick $tick, before the restart: the result with and without the file", emptyList<String>(), numbers + texts)
                    assertEquals("$name, tick $tick, before the restart: the file writes with and without the file", kept.writes(tick), lost.writes(tick))
                } else {
                    differencesAfterRestart += numbers.size + texts.size + changedWrites.size
                    report.appendLine("  tick $tick: ${numbers.size} number fields, ${texts.size} text fields, writes with another content: $changedWrites")
                    (numbers + texts).forEach { report.appendLine("    ${it.take(SHOWN_CHARACTERS)}") }
                }
            }
            assertTrue("$name: after the restart nothing shows that ${case.file} was loaded", differencesAfterRestart > 0)
        }
        // What differs, as a file, for the person who wants to see what each state reaches.
        val file = File("build/reports/aimi-dose-lock/learner-state-restart.txt")
        file.parentFile.mkdirs()
        file.writeText(report.toString())
    }

    private companion object {

        const val REFUSED = " refused"
        const val SHOWN_CHARACTERS = 220

        val CASES: List<Case> = listOf(
            Case(AimiReplayScenarios.restartAfterLowChangedBasalLearner, "aimi_basal_learner.json"),
            Case(AimiReplayScenarios.restartWithLearnedCycleState, "oapsaimi_wcycle_learned.json"),
            Case(AimiReplayScenarios.restartInsidePrebolusWindow, "circadian_meal_profile.json"),
            Case(AimiReplayScenarios.restartAfterSensitivityRatioFold, "sensitivity_ratio_state.json"),
        )
    }
}
