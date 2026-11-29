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
        with(evidence.getValue(AimiReplayScenarios.mealAdvisorAutoWindow)) {
            // The estimate is 7, 12 and 17 minutes old on ticks 0 to 2, and 22 minutes old on tick 3.
            check("the automatic run gives its bolus while the estimate is at most 20 minutes old", ticks.take(3).all { it.says("MEAL_ADVISOR_DIRECT_SEND (Auto)") && (it.units ?: 0.0) > 4.0 })
            check("no run of the meal advisor once the estimate is more than 20 minutes old", ticks.drop(3).none { it.says("MEAL_ADVISOR_APPLIED") })
            check("no bolus of 1 U or more after the window", ticks.drop(3).all { (it.units ?: 0.0) < 1.0 })
        }
        with(evidence.getValue(AimiReplayScenarios.mealAdvisorExplicitThenRefractory)) {
            check("the explicit run gives its bolus on the first tick", ticks[0].says("MEAL_ADVISOR_DIRECT_SEND (Explicit)") && (ticks[0].units ?: 0.0) > 4.0)
            check("the explicit run fills the carbs on board from the estimate", ticks[0].says("COB HYDRATION"))
            check("the first tick takes the explicit run back", ticks[0].says("Trigger Consumed") && wrote(0, "aimi_meal_advisor_trigger", false))
            // The bolus is 37 and 42 minutes old on ticks 1 and 2. The estimate is young enough and
            // no mode stands in the way, so only the recent bolus can stop the automatic run there.
            check("a bolus of the last 45 minutes stops the automatic run", ticks.subList(1, 3).none { it.says("MEAL_ADVISOR_APPLIED") || it.says("ADVISOR_SKIP") })
            check("the automatic run gives its bolus once that bolus is more than 45 minutes old", ticks[3].says("MEAL_ADVISOR_DIRECT_SEND (Auto)") && (ticks[3].units ?: 0.0) > 4.0)
            check("no run of the meal advisor once the estimate is more than 20 minutes old", ticks.drop(4).none { it.says("MEAL_ADVISOR_APPLIED") })
        }
        with(evidence.getValue(AimiReplayScenarios.mealAdvisorStaleEstimate)) {
            fun clears(tick: Int): Boolean = wrote(tick, "OApsAIMILastEstimatedCarbs", 0.0) && wrote(tick, "OApsAIMILastEstimatedCarbTime", 0.0)
            fun touches(tick: Int): Boolean = preferenceWrites[tick].any { (key, _) -> key.startsWith("OApsAIMILastEstimatedCarb") }
            check("no run of the meal advisor on any tick", ticks.none { it.says("MEAL_ADVISOR_APPLIED") })
            check("the estimate is kept while it is less than 24 hours old", (0..2).none { touches(it) })
            check("the tick that sees the estimate pass 24 hours clears it", clears(3))
            check("the estimate is cleared only once", (4..5).none { touches(it) })
        }
        with(evidence.getValue(AimiReplayScenarios.contextActivityEnds)) {
            check("the activity closes the exercise gate on the first tick", "EXERCISE_LOCKOUT" in ticks[0].markers && ticks[0].zeroTemp)
            check("the context module sees the activity on ticks 1 to 4", ticks.subList(1, 5).all { it.says("Active Contexts: 1") && it.says("ACTIVITY_CAP") })
            check("no SMB while the activity lasts", ticks.take(5).none { it.smb })
            check("the context module sees no intent from tick 5", ticks.drop(5).all { it.says("Context: No active intents") })
            check("the tick that sees the activity end writes the context list", wrote(5, "aimi_context_storage", "[]"))
            check("no other tick writes the context list", ticks.indices.filter { it != 5 }.none { tick -> preferenceWrites[tick].any { (key, _) -> key == "aimi_context_storage" } })
            check("an SMB after the activity", ticks.drop(5).any { it.smb })
        }
        with(evidence.getValue(AimiReplayScenarios.contextSlowCarbPassesDelay)) {
            check("the context module sees the meal on every tick", ticks.all { it.says("Active Contexts: 1") && it.says("SlowCarbMeal") })
            check("the meal is in its early phase before the delay", ticks.take(4).all { it.says("SlowCarbMeal MEDIUM EARLY") })
            check("no SMB before the delay", ticks.take(4).none { it.smb })
            check("the meal is absorbing after the delay", ticks.drop(4).all { it.says("SlowCarbMeal MEDIUM ABSORBING") })
            check("an SMB on the first tick after the delay", ticks[4].smb)
            check("the twin without the context gives an SMB one tick sooner", evidence.getValue(AimiReplayScenarios.declaredMeal).ticks[3].smb)
        }
        with(evidence.getValue(AimiReplayScenarios.t3cLegacyRiseToHyperFloor)) {
            check("the legacy way of T3C ends every tick", ticks.all { it.says("T3c Brittle Mode Active") })
            check("a temp basal of 30 minutes and no SMB on every tick", ticks.all { it.tempBasal && it.duration == 30 && !it.smb })
            check("no shadow tick of Autodrive", ticks.none { it.says("[T3c_SHADOW]") })
            check("two boluses in the last 20 minutes on ticks 1 and 2", ticks.subList(1, 3).all { it.says("T3c pre-bolus BLOCKED: DB_CAP (2 boluses") })
            check("fewer than two boluses in the last 20 minutes from tick 3", ticks.drop(3).none { it.says("T3c pre-bolus BLOCKED") })
            check("no hyper floor before 20 minutes at 160 mg/dL or more", ticks.take(6).none { it.says("T3c hyper floor") })
            check("the hyper floor holds the basal at the max basal from tick 6", ticks.drop(6).all { it.says("T3c hyper floor") && it.rate == 4.0 })
        }
        with(evidence.getValue(AimiReplayScenarios.t3cLegacyShadowAutodrive)) {
            check("the legacy way of T3C ends every tick", ticks.all { it.says("T3c Brittle Mode Active") })
            check("the shadow tick of Autodrive runs on every tick", ticks.all { it.says("[T3c_SHADOW]") })
            check("no SMB on any tick", ticks.none { it.smb })
        }
        with(evidence.getValue(AimiReplayScenarios.endoPainFlareEnds)) {
            check("the flare factors are on while the flare lasts", ticks.take(5).all { it.says("Endo:PainFlare (Basal x1.3, SMB x0.7") })
            check("the flare is over from tick 5", ticks.drop(5).all { it.says("Endo:PainFlare(Ended) (Basal x1.0, SMB x1.0") })
            check("the sensitivity of the tick is lower while the flare lasts", (ticks[4].sensitivity ?: 0.0) < (ticks[5].sensitivity ?: 0.0))
            check("the start of the flare is not written again", preferenceWrites.none { writes -> writes.any { (key, _) -> key == "oa_aimi_endo_flare_started_at_ms" } })
        }
        with(evidence.getValue(AimiReplayScenarios.iobWithLastBolusTime)) {
            check("the IOB array holds the time of the last bolus", scenario.ticks.all { it.iobArray.first().lastBolusTime > 0L })
            check("the tick works out the age of the last bolus from it", ticks.indices.all { ticks[it].says("lastBolusAge=${22 + 5 * it}.0 min") })
            check("the twin without the time does not", evidence.getValue(AimiReplayScenarios.steadyRise).ticks.none { it.says("lastBolusAge=22.0 min") })
        }

        // Step C2.d: the scenarios whose glucose status the rig makes from the table.
        val twinReport = StringBuilder()
        for (scenario in AimiReplayScenarios.withStatusFromTable) {
            val one = evidence.getValue(scenario)
            // The same session with what the fit gives set to 0 in the status of each tick.
            val twin = AimiScenarioEvidence(scenario, AimiReplayRig.record(scenario, recording = false, statusWithoutFit = true))
            val otherDose = one.ticks.indices.filter { tick ->
                listOf(one.ticks[tick].units, one.ticks[tick].rate, one.ticks[tick].duration) != listOf(twin.ticks[tick].units, twin.ticks[tick].rate, twin.ticks[tick].duration)
            }
            val otherPrediction = one.ticks.indices.filter { tick -> one.ticks[tick].eventualBg != twin.ticks[tick].eventualBg }
            val otherText = one.ticks.indices.filter { tick -> one.ticks[tick].reason != twin.ticks[tick].reason || one.ticks[tick].consoleLog != twin.ticks[tick].consoleLog }
            twinReport.appendLine("== ${scenario.name}, against the twin with no fit in the status ==")
            twinReport.appendLine("ticks with another bolus or temp basal: $otherDose")
            twinReport.appendLine("ticks with another eventual glucose: $otherPrediction")
            twinReport.appendLine("ticks with another reason or console log: $otherText")
            for (tick in otherDose) {
                twinReport.appendLine(
                    "  tick $tick: units ${one.ticks[tick].units} | ${twin.ticks[tick].units}, rate ${one.ticks[tick].rate} | ${twin.ticks[tick].rate}," +
                        " duration ${one.ticks[tick].duration} | ${twin.ticks[tick].duration}"
                )
            }
            fitReachesTheDose[scenario.name] = otherDose.isNotEmpty()
            with(one) {
                check("the status of every tick comes from the table", scenario.statusFromTable && statuses.size == ticks.size)
                check("the twin got no fit in its status", twin.statuses.all { it.bgAcceleration == 0.0 && it.deltaPl == 0.0 && it.deltaPn == 0.0 && it.corrSqu == 0.0 })
            }
        }
        File(TWIN_REPORT_FILE).writeText(twinReport.toString())

        fun AimiScenarioEvidence.hasFit(tick: Int): Boolean = statuses[tick].corrSqu != 0.0 && statuses[tick].bgAcceleration != 0.0
        fun AimiScenarioEvidence.hasNoFit(tick: Int): Boolean =
            statuses[tick].corrSqu == 0.0 && statuses[tick].bgAcceleration == 0.0 && statuses[tick].deltaPl == 0.0 && statuses[tick].deltaPn == 0.0
        fun AimiScenarioEvidence.accelerationPasses(level: Double): Boolean =
            statuses.zipWithNext().any { (before, after) -> before.bgAcceleration <= level && after.bgAcceleration > level }
        fun AimiScenarioEvidence.fitChangesADose(): Boolean = fitReachesTheDose.getValue(scenario.name)

        with(evidence.getValue(AimiReplayScenarios.tableNoisyTrace)) {
            val signs = statuses.map { it.bgAcceleration > 0.0 }
            check("a fit on every tick", ticks.indices.all { hasFit(it) })
            check("the acceleration changes its sign at least 4 times", signs.zipWithNext().count { (before, after) -> before != after } >= 4)
            check("a fit with R² below 0.5 on at least one tick", statuses.any { it.corrSqu < 0.5 })
        }
        with(evidence.getValue(AimiReplayScenarios.tableRiseOnset)) {
            check("the acceleration is below 0 on the first tick", statuses.first().bgAcceleration < 0.0)
            for (level in listOf(0.0, 0.2, 0.4, 1.0)) check("the acceleration passes $level between two ticks", accelerationPasses(level))
            check("a tick between each two levels", listOf(0.0 to 0.2, 0.2 to 0.4, 0.4 to 1.0).all { (low, high) -> statuses.any { it.bgAcceleration > low && it.bgAcceleration <= high } })
            check("the fit in the status changes a temp basal", fitChangesADose())
        }
        with(evidence.getValue(AimiReplayScenarios.tablePeakTurnAround)) {
            check("the acceleration is above 0 on ticks 0 to 4", (0..4).all { statuses[it].bgAcceleration > 0.0 })
            check("the acceleration is below 0 from tick 5", (5..11).all { statuses[it].bgAcceleration < 0.0 })
            check("the delta changes its sign at the peak, between ticks 7 and 8", statuses[7].delta > 0.0 && statuses[8].delta < 0.0)
            check("an SMB on the rise and none after the peak", ticks.take(7).any { it.smb } && ticks.drop(7).none { it.smb })
            check("the fit in the status changes a temp basal", fitChangesADose())
        }
        with(evidence.getValue(AimiReplayScenarios.tableSensorGap)) {
            check("the table holds 6 filled rows", scenario.bucketedRows.orEmpty().count { it.filledGap } == 6)
            check("a fit before the gap", hasFit(0) && hasFit(1))
            check("no fit on the first three ticks after the gap", (2..4).all { hasNoFit(it) })
            check("a fit again from the fourth tick after the gap", (5..7).all { hasFit(it) })
            check("the fit in the status changes a temp basal", fitChangesADose())
        }
        with(evidence.getValue(AimiReplayScenarios.tableCompressionLow)) {
            check("an acceleration below -5 on the way down", statuses.any { it.bgAcceleration < -5.0 })
            check("an acceleration above 9 on the way back", statuses.any { it.bgAcceleration > 9.0 })
            check("a zero temp on the three low ticks", (2..4).all { ticks[it].zeroTemp })
            check("no SMB on any tick", ticks.none { it.smb })
        }
        with(evidence.getValue(AimiReplayScenarios.tableNewSensor)) {
            check("the table has one row on the first tick", scenario.bucketedRows.orEmpty().count { it.timestamp <= scenario.ticks.first().timeMs } == 1)
            check("no fit with fewer than 4 rows", (0..2).all { hasNoFit(it) })
            check("a fit from 4 rows on", (3..7).all { hasFit(it) })
            check("the fit in the status changes a temp basal", fitChangesADose())
        }
        with(evidence.getValue(AimiReplayScenarios.tableLowReadings)) {
            check("the glucose of the status is 39 mg/dL or below on ticks 3 to 5", (3..5).all { statuses[it].glucose <= 39.0 })
            check("a fit while 4 rows in a row are above 39 mg/dL", (0..3).all { hasFit(it) } && hasFit(9))
            check("no fit on ticks 4 to 8", (4..8).all { hasNoFit(it) })
            check("a zero temp on ticks 0 to 8", (0..8).all { ticks[it].zeroTemp })
            check("no SMB on any tick", ticks.none { it.smb })
        }
        with(evidence.getValue(AimiReplayScenarios.tableOneMinuteSource)) {
            check("the ticks are one minute apart", scenario.ticks.zipWithNext().all { (before, after) -> after.timeMs - before.timeMs == 60_000L })
            check("there are 5 readings for each row of the table", scenario.glucose.size >= 5 * (scenario.bucketedRows.orEmpty().size - 1))
            check("ticks 3 to 7 see the same table", (4..7).all { statuses[it].date == statuses[3].date && statuses[it].deltaPl == statuses[3].deltaPl })
            check("the acceleration of the same table is the same on ticks 3 to 7", (4..7).all { statuses[it].bgAcceleration == statuses[3].bgAcceleration })
            check("a fit with an acceleration above 0 from tick 3", (3..11).all { hasFit(it) && statuses[it].bgAcceleration > 0.0 })
        }
    }

    /** Per table scenario, whether the fit in the status changes a bolus or a temp basal on at least one tick. Filled by the test above. */
    private val fitReachesTheDose = sortedMapOf<String, Boolean>()

    /** True when the tick thread of tick [tick] wrote [value] to the preference [key]. */
    private fun AimiScenarioEvidence.wrote(tick: Int, key: String, value: Any): Boolean = preferenceWrites[tick].any { it == key to value }

    private companion object {

        const val REPORT_FILE = "build/reports/aimi-dose-lock/coverage.txt"
        const val TWIN_REPORT_FILE = "build/reports/aimi-dose-lock/coverage-fit-twins.txt"
    }
}
