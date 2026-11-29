package app.aaps.plugins.aps.openAPSAIMI.parity

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The acceleration filter of the glucose calculator is shared by the whole process. The rig sets it
 * back at the start of a session, so what a scenario with a status from the table gives must not
 * depend on the sessions that ran before it. This test runs each such scenario after two different
 * other scenarios and asks for the same statuses and the same results, bit for bit.
 *
 * Robolectric is needed because the full tick loads classes that touch Android storage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AimiTableStatusOrderTest {

    @Test
    fun `a scenario with a status from the table does not depend on the scenarios before it`() {
        val scenarios = AimiReplayScenarios.withStatusFromTable
        scenarios.forEachIndexed { index, scenario ->
            // Two other table scenarios. Each leaves the filter at another value.
            val oneBefore = scenarios[(index + 1) % scenarios.size]
            val otherBefore = scenarios[(index + 3) % scenarios.size]

            AimiReplayRig.record(oneBefore, recording = false)
            val first = AimiReplayRig.record(scenario, recording = false)
            AimiReplayRig.record(otherBefore, recording = false)
            val second = AimiReplayRig.record(scenario, recording = false)

            assertEquals("${scenario.name}: the statuses", first.glucoseStatuses, second.glucoseStatuses)
            for (tick in scenario.ticks.indices) {
                val (numbers, texts) = AimiReplayDiff.resultDifferences(first.results[tick], second.results[tick])
                assertEquals("${scenario.name}, tick $tick", emptyList<String>(), numbers + texts)
            }
        }
    }
}
