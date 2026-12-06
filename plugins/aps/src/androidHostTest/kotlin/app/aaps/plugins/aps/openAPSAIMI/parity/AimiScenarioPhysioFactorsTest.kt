package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.keys.BooleanKey
import app.aaps.plugins.aps.openAPSAIMI.physio.AimiPhysioInput
import app.aaps.plugins.aps.openAPSAIMI.physio.HealthContextSnapshot
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioMultiplierRules
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioMultipliersMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.gate.CosineGateSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A measure, not a lock of the dose: the physiology multipliers of each tick of the dose lock
 * scenarios, at the two places where the loop applies them.
 *
 * - The shell (`OpenAPSAIMIPlugin.invoke`) applies `isfFactor`, `smbFactor` and `basalFactor` to
 *   the profile before the tick. The rig has no shell: a scenario gives the profile as it is, so
 *   in the lock these factors are 1.0 by construction. This test works out what a shell would
 *   have applied for the health data of the scenario.
 * - The tick applies its own multipliers at its T9 stage, only with `AimiPhysioAssistantEnable` on.
 *
 * Both come from the same rules ([PhysioMultiplierRules.decide]) on the same snapshot, so they
 * are the same three numbers.
 */
class AimiScenarioPhysioFactorsTest {

    private class Factors(val isf: Double, val basal: Double, val smb: Double) {

        constructor(multipliers: PhysioMultipliersMTR) : this(multipliers.isfFactor, multipliers.basalFactor, multipliers.smbFactor)

        val text: String get() = "ISF x$isf basal x$basal SMB x$smb"
    }

    private class TickFactors(val shell: Factors, val tickAsRecorded: Factors, val tickWithSwitchOn: Factors)

    private fun measure(scenario: AimiReplayScenario): List<TickFactors> {
        val preferences = RigPreferences()
        scenario.preferences(preferences)
        val assistantOn = preferences.get(BooleanKey.AimiPhysioAssistantEnable)
        val gate = CosineGateSettings.read(preferences)
        val resting = HealthContextSnapshot(hrNow = 72, rhrResting = 60)
        return scenario.ticks.map { tick ->
            val snapshot = scenario.healthAt?.invoke(tick.timeMs)?.snapshot ?: resting
            fun rules(iob: Double, cob: Double): PhysioMultipliersMTR = PhysioMultiplierRules.decide(
                currentBG = tick.glucoseStatus.glucose,
                currentDelta = tick.glucoseStatus.delta,
                iob = iob,
                cob = cob,
                recentHypo = false,
                snapshot = snapshot,
                context = AimiPhysioInput.noData().context,
                gate = gate,
                nowMs = tick.timeMs,
            ).multipliers
            // The shell gives the IOB and the carbs to the rules, the tick gives 0 and 0.
            val shell = rules(iob = tick.iobArray.first().iob, cob = tick.mealData.carbs)
            val tickWithSwitchOn = rules(iob = 0.0, cob = 0.0)
            TickFactors(
                shell = Factors(shell),
                tickAsRecorded = Factors(if (assistantOn) tickWithSwitchOn else PhysioMultipliersMTR.NEUTRAL),
                tickWithSwitchOn = Factors(tickWithSwitchOn),
            )
        }
    }

    @Test
    fun `the physiology factors of every tick of the dose lock scenarios`() {
        val notNeutral = mutableListOf<String>()
        for (scenario in AimiReplayScenarios.all) {
            val ticks = measure(scenario)
            ticks.forEachIndexed { index, factors ->
                // The details of each tick, for the person who reads the test report.
                println(
                    "PHYSIO_FACTORS '${scenario.name}' tick $index: shell ${factors.shell.text} | " +
                        "tick T9 as recorded ${factors.tickAsRecorded.text} | tick T9 with the switch on ${factors.tickWithSwitchOn.text}",
                )
                // No scenario turns the assistant switch on, so the tick applies nothing at T9.
                assertEquals("${scenario.name}, tick $index", "ISF x1.0 basal x1.0 SMB x1.0", factors.tickAsRecorded.text)
                // The shell and the tick run the same rules on the same snapshot.
                assertEquals("${scenario.name}, tick $index", factors.shell.text, factors.tickWithSwitchOn.text)
            }
            if (ticks.any { it.shell.text != "ISF x1.0 basal x1.0 SMB x1.0" }) notNeutral += scenario.name
            if (scenario.name == "walk with raised heart rate") {
                // 1650 steps in 15 minutes is the heavy activity brake: every factor ends on its cap.
                for (factors in ticks) assertEquals("ISF x1.15 basal x0.85 SMB x0.9", factors.shell.text)
            }
        }
        assertEquals(46, AimiReplayScenarios.all.size)
        assertEquals(402, AimiReplayScenarios.all.sumOf { it.ticks.size })
        assertEquals(listOf("walk with raised heart rate"), notNeutral)
        assertTrue(AimiReplayScenarios.all.none { scenario -> RigPreferences().also(scenario.preferences).get(BooleanKey.AimiPhysioAssistantEnable) })
    }
}
