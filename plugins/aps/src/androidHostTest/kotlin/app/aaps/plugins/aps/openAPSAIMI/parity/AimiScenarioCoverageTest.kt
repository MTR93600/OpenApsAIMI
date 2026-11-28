package app.aaps.plugins.aps.openAPSAIMI.parity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Checks that each scenario of [AimiReplayScenarios] does what its name says, from the result of
 * its ticks. A scenario that stops doing so no longer covers its part of the dose path, and the
 * dose lock ([AimiDoseLockTest]) would then lock less than it seems to.
 *
 * The test also writes what every scenario reached to `build/reports/aimi-dose-lock/coverage.txt`
 * of the module, for the person who wants to see it.
 *
 * Robolectric is needed because the full tick loads classes that touch Android storage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AimiScenarioCoverageTest {

    private fun AimiScenarioEvidence.check(fact: String, holds: Boolean) {
        assertTrue("scenario '${scenario.name}' no longer does what it is for: $fact", holds)
    }

    private fun AimiScenarioEvidence.hasMarker(marker: String): Boolean = marker in markers

    @Test
    fun `each scenario reaches what its name says`() {
        val evidence = AimiReplayScenarios.all.associateWith { AimiScenarioEvidence(it, AimiReplayRig.record(it, recording = false)) }
        val report = evidence.values.joinToString("\n") { one ->
            one.report(markersOfOtherScenarios = evidence.values.filter { it !== one }.flatMap { it.markers }.toSet())
        }
        val file = File(REPORT_FILE)
        file.parentFile.mkdirs()
        file.writeText(report)

        assertTrue("there are ${evidence.size} scenarios", evidence.size >= 10)
        for (one in evidence.values) {
            assertTrue("${one.scenario.name} has ${one.ticks.size} ticks", one.ticks.size in 6..12)
            one.ticks.forEachIndexed { index, tick ->
                assertFalse("${one.scenario.name}, tick $index did not run to its end: ${tick.reason}", tick.reason.startsWith("AIMI safe"))
                assertFalse("${one.scenario.name}, tick $index left early: ${tick.reason}", tick.reason == "no GS")
            }
        }

        with(evidence.getValue(AimiReplayScenarios.flatAtTarget)) {
            check("no SMB on any tick", ticks.none { it.smb })
            check("a temp basal at the profile rate on every tick", ticks.all { it.tempBasal && it.rate == 0.9 })
        }
        with(evidence.getValue(AimiReplayScenarios.steadyRise)) {
            check("an SMB on at least one tick", ticks.any { it.smb })
        }
        with(evidence.getValue(AimiReplayScenarios.fallTowardLow)) {
            check("a zero temp on at least one tick", ticks.any { it.zeroTemp })
            check("no SMB on any tick", ticks.none { it.smb })
        }
        with(evidence.getValue(AimiReplayScenarios.declaredMeal)) {
            check("mealCOB above zero in the arguments of every tick", scenario.ticks.all { it.mealData.mealCOB > 0.0 })
            check("COB above zero in the result of at least one tick", ticks.any { (it.cob ?: 0.0) > 0.0 })
            check("an SMB on at least one tick", ticks.any { it.smb })
            check("the meal priority path is taken", hasMarker("MEAL_PRIORITY_ELIGIBLE"))
        }
        with(evidence.getValue(AimiReplayScenarios.undeclaredFastRise)) {
            check("no carbs in the arguments", scenario.ticks.all { it.mealData.mealCOB == 0.0 && it.mealData.carbs == 0.0 })
            check("the undeclared meal path is taken", hasMarker("MEAL_UNDECLARED"))
            check("Autodrive runs", hasMarker("AUTODRIVE_V3"))
            check("an SMB on at least one tick", ticks.any { it.smb })
        }
        with(evidence.getValue(AimiReplayScenarios.highPlateau)) {
            check("glucose stays near 250 mg/dL", scenario.ticks.all { it.glucoseStatus.glucose in 245.0..255.0 })
            check("more than 2 U on board on every tick", scenario.ticks.all { it.iobArray.first().iob > 2.0 })
            check("the plateau limit of the max SMB is reached", hasMarker("MAXSMB_PLATEAU_CRITICAL") || hasMarker("MAXSMB_PLATEAU_MODERATE"))
        }
        with(evidence.getValue(AimiReplayScenarios.fastFall)) {
            check("a zero temp on at least one tick", ticks.any { it.zeroTemp })
            check("no SMB on any tick", ticks.none { it.smb })
            check("the low-glucose suspend stops the insulin", ticks.any { it.says("LGS_") })
        }
        with(evidence.getValue(AimiReplayScenarios.lowThenRebound)) {
            val firstLow = scenario.ticks.indexOfFirst { it.glucoseStatus.glucose < 70.0 }
            check("glucose goes below 70 mg/dL", firstLow >= 0)
            check("the low-glucose suspend stops the insulin on a low tick", ticks[firstLow].zeroTemp && ticks[firstLow].says("LGS_"))
            check("glucose is back above 100 mg/dL at the end", scenario.ticks.last().glucoseStatus.glucose > 100.0)
            check("the post-hypo path is taken after the low", ticks.drop(firstLow + 1).any { it.says("Post-hypo") })
            check("no SMB on any tick", ticks.none { it.smb })
        }
        with(evidence.getValue(AimiReplayScenarios.steadyRiseAtNight)) {
            val day = evidence.getValue(AimiReplayScenarios.steadyRise)
            check("the night path is taken", hasMarker("NGR_NIGHT_GROWTH"))
            check("the day twin does not take the night path", !day.hasMarker("NGR_NIGHT_GROWTH"))
            assertNotEquals(
                "scenario '${scenario.name}' no longer does what it is for: the dose is not the same as in the day twin",
                day.ticks.map { listOf(it.units, it.rate, it.eventualBg) },
                ticks.map { listOf(it.units, it.rate, it.eventualBg) },
            )
        }
        with(evidence.getValue(AimiReplayScenarios.raisedTempTarget)) {
            check("a temp target of 140 mg/dL in the arguments", scenario.ticks.all { it.profile.temptargetSet && it.profile.target_bg == 140.0 })
            check("no SMB on any tick", ticks.none { it.smb })
        }
        with(evidence.getValue(AimiReplayScenarios.loweredTempTarget)) {
            check("a temp target of 80 mg/dL in the arguments", scenario.ticks.all { it.profile.temptargetSet && it.profile.target_bg == 80.0 })
            assertEquals("scenario '${scenario.name}' no longer does what it is for: the target of the first tick", 80.0, ticks.first().targetBg)
            check("a temp basal above the profile rate on at least one tick", ticks.any { it.tempBasal && (it.rate ?: 0.0) > 0.9 })
        }
        with(evidence.getValue(AimiReplayScenarios.smbOffByPreference)) {
            check("no SMB on any tick", ticks.none { it.smb })
            check("the twin with the switch on gives an SMB", evidence.getValue(AimiReplayScenarios.undeclaredFastRise).ticks.any { it.smb })
            check("a temp basal above the profile rate on at least one tick", ticks.any { it.tempBasal && (it.rate ?: 0.0) > 0.9 })
        }
        with(evidence.getValue(AimiReplayScenarios.microBolusNotAllowed)) {
            check("micro bolus not allowed in the arguments", scenario.ticks.none { it.microBolusAllowed })
            check("no SMB on any tick", ticks.none { it.smb })
            check("a temp basal above the profile rate on at least one tick", ticks.any { it.tempBasal && (it.rate ?: 0.0) > 0.9 })
        }
        with(evidence.getValue(AimiReplayScenarios.lunchModeByNote)) {
            check("the lunch mode is on", hasMarker("LEGACY_MODE_LUNCH"))
            check("the first tick gives the prebolus", ticks.first().smb)
        }
        with(evidence.getValue(AimiReplayScenarios.sportModeByNote)) {
            check("the exercise gate closes on every tick", ticks.all { "EXERCISE_LOCKOUT" in it.markers })
            check("no SMB on any tick", ticks.none { it.smb })
        }
        with(evidence.getValue(AimiReplayScenarios.stopNoteEndsMealMode)) {
            // The database writes are in the captures, so this scenario is recorded once more.
            val deletes = AimiReplayRig.record(scenario, recording = true).captures.map { capture ->
                capture.effects.count { it.method == "deleteLastEventMatchingKeyword" }
            }
            check("the dinner mode is on at the first tick and gives its prebolus", "LEGACY_MODE_DINNER" in ticks.first().markers && ticks.first().smb)
            check("the dinner mode is off after the stop note", ticks.drop(3).none { "LEGACY_MODE_DINNER" in it.markers })
            check("no database write before the stop note", deletes.take(3).all { it == 0 })
            check("after the stop note every tick asks the database to delete the mode notes", deletes.drop(3).all { it > 0 })
        }
        with(evidence.getValue(AimiReplayScenarios.walkWithRaisedHeartRate)) {
            check("the steps and the heart rate reach the tick", ticks.all { it.says("PHYSIO_RT Steps=") && it.says("HR=128bpm") })
            check("the effort belief sees the effort", hasMarker("EFFORT_BELIEF") && hasMarker("EXERCISE_ACUTE"))
            check("no SMB on any tick", ticks.none { it.smb })
        }
        val child = evidence.getValue(AimiReplayScenarios.smallChild)
        val largeAdult = evidence.getValue(AimiReplayScenarios.largeAdult)
        with(child) {
            check("no temp basal above the max basal of 1 U/h", ticks.all { (it.rate ?: 0.0) <= 1.0 })
            check("an SMB on at least one tick", ticks.any { it.smb })
            check("every SMB is below 0.5 U", ticks.all { (it.units ?: 0.0) < 0.5 })
        }
        with(largeAdult) {
            check("a temp basal above 4 U/h, the max basal of the adult profile, on at least one tick", ticks.any { (it.rate ?: 0.0) > 4.0 })
            check("no temp basal above the max basal of 10 U/h", ticks.all { (it.rate ?: 0.0) <= 10.0 })
        }
    }

    private companion object {

        const val REPORT_FILE = "build/reports/aimi-dose-lock/coverage.txt"
    }
}
