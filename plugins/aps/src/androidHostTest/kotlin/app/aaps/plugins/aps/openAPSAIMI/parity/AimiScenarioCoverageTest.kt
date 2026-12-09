package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.keys.DoubleKey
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

    /** The writes that replace the state file [name] in the tick with this number, see [AimiScenarioEvidence.fileWrites]. */
    private fun AimiScenarioEvidence.stateFileWrites(tick: Int, name: String): List<String> = fileWrites[tick].filter { it.startsWith("write /aimi/$name ") }

    /** The writes to the cycle log in the tick with this number, see [AimiScenarioEvidence.fileWrites]. */
    private fun AimiScenarioEvidence.cycleLogWrites(tick: Int): List<String> = fileWrites[tick].filter { it.startsWith("append /aimi/oapsaimi_wcycle.csv ") }

    private fun AimiScenarioEvidence.cycleLogIsWrittenOnEveryTick(): Boolean =
        ticks.indices.all { tick -> cycleLogWrites(tick).isNotEmpty() && cycleLogWrites(tick).none { it.endsWith(" refused") } }

    /** The counts the tick with this number added to the health file of the report journal, each as `<day> <kind> n=<count>`. */
    private fun AimiScenarioEvidence.healthLines(tick: Int): List<String> = sideEffects[tick].filter { it.startsWith(HEALTH_LINE_START) && it.contains(HEALTH_KIND_FIELD) }.map { line ->
        val found = checkNotNull(HEALTH_LINE.find(line)) { "no day, kind and count in: $line" }
        "${found.groupValues[1]} ${found.groupValues[2]} n=${found.groupValues[3]}"
    }

    @Test
    fun `each scenario reaches what its name says`() {
        val evidence = AimiReplayScenarios.all.associateWith { AimiScenarioEvidence(it, AimiReplayRig.record(it, recording = false)) }
        val report = evidence.values.joinToString("\n") { one ->
            one.report(markersOfOtherScenarios = evidence.values.filter { it !== one }.flatMap { it.markers }.toSet())
        }
        val file = File(REPORT_FILE)
        file.parentFile.mkdirs()
        file.writeText(report)

        // What the real TPO did in each scenario, for the person who wants to see it.
        File(TPO_REPORT_FILE).writeText(evidence.values.joinToString("\n") { it.tpoReport() })

        assertTrue("there are ${evidence.size} scenarios", evidence.size >= 10)
        val restartScenarios = setOf(
            AimiReplayScenarios.restartInsidePrebolusWindow,
            AimiReplayScenarios.noRestartInsidePrebolusWindow,
            AimiReplayScenarios.restartWithPrebolusNotDelivered,
            AimiReplayScenarios.restartAfterSecondPrebolus,
            AimiReplayScenarios.noRestartAfterSecondPrebolus,
            AimiReplayScenarios.restartWithSecondPrebolusNotDelivered,
        )
        for (one in evidence.values) {
            // The restart scenarios are about one tick, the one after the restart, and are short.
            val wantedTicks = if (one.scenario in restartScenarios) 4..5 else 6..12
            assertTrue("${one.scenario.name} has ${one.ticks.size} ticks", one.ticks.size in wantedTicks)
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
        with(evidence.getValue(AimiReplayScenarios.cycleDayIsLate)) {
            // One time per day of the cycle: the first tick gives the notification, the others do not.
            check(
                "the late day notification is given on the first tick only",
                sideEffects.map { ofTick -> ofTick.count { it == "NotificationManager.post" } } == listOf(1, 0, 0, 0, 0, 0, 0, 0),
            )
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
            check("TPO is off: it holds no session on any tick", tpoSessions.all { it == "no session" })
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
        with(evidence.getValue(AimiReplayScenarios.noRestartInsidePrebolusWindow)) {
            check("the first tick gives the lunch prebolus of 2.5 U", ticks[0].units == 2.5 && ticks[0].says("LEGACY_MODE_LUNCH P1=2.50U"))
            check(
                "the second tick sees the delivered bolus and clears the pending prebolus",
                ticks[1].says("PREBOLUS_DELIVERED_CONFIRMED: clearing pending 2.5U") && wrote(1, "oa_aimi_pending_legacy_prebolus_unit_milli", 0L),
            )
            check(
                "with no restart the latch holds: the second tick gives no second prebolus",
                ticks[1].units == 0.0 && ticks[1].says("LEGACY prebolus tag=LUNCH_P1 déjà délivré cette activation") && !ticks[1].says("LEGACY_MODE_LUNCH P1"),
            )
        }
        with(evidence.getValue(AimiReplayScenarios.restartInsidePrebolusWindow)) {
            // The fired-at stamp of the prebolus lives only in memory. Until 2026-12-08 a restart inside
            // the 0..7 min window of the mode made the mode give its prebolus again, also when the
            // first one was in the database. Now the stamp of a first prebolus is put back from the
            // time the preferences hold (`LegacyPrebolusLatch.restoreFirstPrebolusFromStore`).
            val twin = evidence.getValue(AimiReplayScenarios.noRestartInsidePrebolusWindow)
            check("the first tick gives the lunch prebolus of 2.5 U", ticks[0].units == 2.5 && ticks[0].says("LEGACY_MODE_LUNCH P1=2.50U"))
            check(
                "after the restart the second tick sees the delivered bolus and clears the pending prebolus",
                ticks[1].says("PREBOLUS_DELIVERED_CONFIRMED: clearing pending 2.5U") && wrote(1, "oa_aimi_pending_legacy_prebolus_unit_milli", 0L),
            )
            check(
                "after the restart the latch is put back from the stored time: the second tick gives no second prebolus",
                ticks[1].units == 0.0 && ticks[1].says("LEGACY prebolus tag=LUNCH_P1: asked 5 min ago, before the restart of the app") &&
                    ticks[1].says("LEGACY prebolus tag=LUNCH_P1 déjà délivré cette activation") && !ticks[1].says("LEGACY_MODE_LUNCH P1") &&
                    !wrote(1, "oa_aimi_pending_legacy_prebolus_unit_milli", 2500L),
            )
            check("no tick after the restart asks for the first prebolus again", ticks.drop(1).none { it.says("LEGACY_PB1_PRIORITY_CARRY") || it.says("LEGACY_MODE_LUNCH P1") })
            check("the second prebolus of 2.0 U comes on the fourth tick", ticks[3].units == 2.0 && ticks[3].says("LEGACY_MODE_LUNCH P2=2.00U"))
            assertEquals(
                "scenario '${scenario.name}': the bolus and the temp basal of every tick against the twin with no restart",
                twin.ticks.map { listOf(it.units, it.rate, it.duration) },
                ticks.map { listOf(it.units, it.rate, it.duration) },
            )
        }
        with(evidence.getValue(AimiReplayScenarios.restartWithPrebolusNotDelivered)) {
            check("the first tick gives the lunch prebolus of 2.5 U", ticks[0].units == 2.5 && ticks[0].says("LEGACY_MODE_LUNCH P1=2.50U"))
            check("no tick sees a delivered bolus", ticks.none { it.says("PREBOLUS_DELIVERED_CONFIRMED") })
            check(
                "the prebolus is not in the database, so every tick after the restart asks for the pending 2.5 U again",
                ticks.drop(1).all { it.units == 2.5 && it.says("LEGACY_PB1_PRIORITY_CARRY: re-propose 2.5U") },
            )
            check("the latch is not put back: the carry of the pending prebolus comes first", ticks.none { it.says("before the restart of the app") })
        }
        with(evidence.getValue(AimiReplayScenarios.noRestartAfterSecondPrebolus)) {
            check("the fourth tick gives the second lunch prebolus of 2.0 U", ticks[3].units == 2.0 && ticks[3].says("LEGACY_MODE_LUNCH P2=2.00U"))
            check(
                "with no restart the latch holds: the fifth tick gives no second prebolus again",
                ticks[4].units == 0.0 && ticks[4].says("LEGACY prebolus tag=LUNCH_P2 déjà délivré cette activation"),
            )
        }
        with(evidence.getValue(AimiReplayScenarios.restartAfterSecondPrebolus)) {
            // Until 2026-12-09 the latch of a second prebolus was not put back after a restart, so a
            // restart inside its window made the mode give the second prebolus again, also when it was
            // in the database. Now a second prebolus keeps its own time in the preferences
            // (`LegacyPrebolusLatch.restoreSecondPrebolusFromStore`).
            val twin = evidence.getValue(AimiReplayScenarios.noRestartAfterSecondPrebolus)
            check(
                "the fourth tick gives the second lunch prebolus of 2.0 U and keeps its time",
                ticks[3].units == 2.0 && ticks[3].says("LEGACY_MODE_LUNCH P2=2.00U") &&
                    wrote(3, "oa_aimi_last_legacy_second_prebolus_time_ms", scenario.ticks[3].timeMs),
            )
            check(
                "after the restart the fifth tick sees the delivered bolus and clears the pending prebolus",
                ticks[4].says("PREBOLUS_DELIVERED_CONFIRMED: clearing pending 2.0U") && wrote(4, "oa_aimi_pending_legacy_prebolus_unit_milli", 0L),
            )
            check(
                "after the restart the latch is put back from the stored time: the fifth tick gives no second prebolus again",
                ticks[4].units == 0.0 && ticks[4].says("LEGACY prebolus tag=LUNCH_P2: asked 5 min ago, before the restart of the app") &&
                    ticks[4].says("LEGACY prebolus tag=LUNCH_P2 déjà délivré cette activation") && !ticks[4].says("LEGACY_MODE_LUNCH P2"),
            )
            assertEquals(
                "scenario '${scenario.name}': the bolus and the temp basal of every tick against the twin with no restart",
                twin.ticks.map { listOf(it.units, it.rate, it.duration) },
                ticks.map { listOf(it.units, it.rate, it.duration) },
            )
        }
        with(evidence.getValue(AimiReplayScenarios.restartWithSecondPrebolusNotDelivered)) {
            check("the fourth tick gives the second lunch prebolus of 2.0 U", ticks[3].units == 2.0 && ticks[3].says("LEGACY_MODE_LUNCH P2=2.00U"))
            check("no tick sees the second prebolus delivered", ticks.none { it.says("PREBOLUS_DELIVERED_CONFIRMED: clearing pending 2.0U") })
            check(
                "the second prebolus is not in the database, so the tick after the restart asks for the pending 2.0 U again",
                ticks[4].units == 2.0 && ticks[4].says("LEGACY_PB1_PRIORITY_CARRY: re-propose 2.0U"),
            )
            check("the latch is not put back: the carry of the pending prebolus comes first", !ticks[4].says("before the restart of the app"))
        }
        with(evidence.getValue(AimiReplayScenarios.restartAfterLowChangedBasalLearner)) {
            val twin = evidence.getValue(AimiReplayScenarios.lowThenRebound)
            check("tick 5 counts the low: the short-term multiplier goes to 0.900", ticks[5].says("shortTerm: 0.900"))
            check("the tick before the restart holds 0.931 and saves the state of the basal learner", ticks[7].says("shortTerm: 0.931") && stateFileWrites(7, BASAL_LEARNER_FILE).isNotEmpty())
            check("the twin with no restart still holds 0.931 in tick 8", twin.ticks[8].says("shortTerm: 0.931"))
            // The new engine has forgotten the time of the last low, so it counts the low again:
            // 0.931 x 0.90. A learner that had not loaded its file would start from 1.000 and show 0.900.
            check("the tick after the restart starts from the loaded 0.931 and lowers it again", ticks[8].says("shortTerm: 0.838"))
        }
        with(evidence.getValue(AimiReplayScenarios.restartWithLearnedCycleState)) {
            val twin = evidence.getValue(AimiReplayScenarios.cycleNoBleedMode)
            check("the tick before the restart saves the state of the cycle learner", stateFileWrites(3, CYCLE_LEARNER_FILE).isNotEmpty())
            // The state of the cycle learner is in its file and nowhere else, so a restart loses none of it.
            check(
                "every tick saves the same state of the cycle learner as the twin with no restart",
                ticks.indices.all { stateFileWrites(it, CYCLE_LEARNER_FILE) == twin.stateFileWrites(it, CYCLE_LEARNER_FILE) },
            )
        }
        with(evidence.getValue(AimiReplayScenarios.quietFallFoldsSensitivityRatio)) {
            check("no SMB on any tick", ticks.none { it.smb })
            check(
                "tick 8 saves the state of the sensitivity ratio, and no other tick does",
                ticks.indices.map { stateFileWrites(it, SENSITIVITY_RATIO_FILE).size } == listOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0),
            )
        }
        with(evidence.getValue(AimiReplayScenarios.sportModeByNote)) {
            check("the exercise gate closes on every tick", ticks.all { "EXERCISE_LOCKOUT" in it.markers })
            check("no SMB on any tick", ticks.none { it.smb })
        }
        with(evidence.getValue(AimiReplayScenarios.stopNoteEndsMealMode)) {
            // The tick asks with a database command, and the rig, as the shell, makes the deletes.
            val deletes = databaseWrites.map { writes -> writes.count { it.startsWith("persistenceLayer.deleteLastEventMatchingKeyword(") } }
            check("the dinner mode is on at the first tick and gives its prebolus", "LEGACY_MODE_DINNER" in ticks.first().markers && ticks.first().smb)
            check("the dinner mode is off after the stop note", ticks.drop(3).none { "LEGACY_MODE_DINNER" in it.markers })
            check("no database write before the stop note", deletes.take(3).all { it == 0 })
            check("after the stop note every tick asks the database to delete the mode notes", deletes.drop(3).all { it > 0 })
            check("the first tick with the stop note takes the dinner note away, and only that", deletedTherapyEvents[3] == listOf("NOTE: dinner") && deletedTherapyEvents.flatten().size == 1)
        }
        with(evidence.getValue(AimiReplayScenarios.stopNoteKeepsCannulaChange)) {
            // The stop note is written 7 minutes after the first tick: it is on from tick 2.
            check("the lunch mode is on before the stop note", "LEGACY_MODE_LUNCH" in ticks.first().markers)
            check("the lunch mode is off with the stop note", ticks.drop(2).none { "LEGACY_MODE_LUNCH" in it.markers })
            check("the stop note takes the lunch note away", deletedTherapyEvents[2] == listOf("NOTE: lunch"))
            check("the cannula change with the key word \"sport\" in its note is never deleted", deletedTherapyEvents.flatten().none { it.startsWith("CANNULA_CHANGE") })
        }
        with(evidence.getValue(AimiReplayScenarios.stopNoteExpiresInsideSession)) {
            // The stop note is on at ticks 2 and 3 (10 and 15 minutes) and over from tick 4.
            check("the dinner mode is on before the stop note", "LEGACY_MODE_DINNER" in ticks.first().markers)
            check("the stop note takes the dinner note away", deletedTherapyEvents[2] == listOf("NOTE: dinner"))
            check("the deletes are asked for only while the stop note is on", databaseWrites.map { it.isNotEmpty() } == listOf(false, false, true, true, false, false, false))
            check("the dinner mode does not come back when the stop note is over", ticks.drop(2).none { "LEGACY_MODE_DINNER" in it.markers })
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
        with(evidence.getValue(AimiReplayScenarios.mealAdvisorTriggerWithStaleEstimate)) {
            check("no run of the meal advisor on any tick", ticks.none { it.says("MEAL_ADVISOR_APPLIED") })
            check(
                "the first tick clears the stale estimate, then the trigger, in this order",
                preferenceWrites[0].filter { (key, _) -> key.startsWith("OApsAIMILastEstimatedCarb") || key == "aimi_meal_advisor_trigger" } ==
                    listOf<Pair<String, Any?>>("OApsAIMILastEstimatedCarbs" to 0.0, "OApsAIMILastEstimatedCarbTime" to 0.0, "aimi_meal_advisor_trigger" to false),
            )
            check("nothing is cleared a second time", ticks.indices.drop(1).none { tick -> preferenceWrites[tick].any { (key, _) -> key.startsWith("OApsAIMILastEstimatedCarb") || key == "aimi_meal_advisor_trigger" } })
        }
        with(evidence.getValue(AimiReplayScenarios.mealAdvisorLimitLift)) {
            fun clearsTrigger(tick: Int): Boolean = wrote(tick, "aimi_meal_advisor_trigger", false)
            check("no advisor bolus on any tick: the estimate is too small", ticks.none { it.says("MEAL_ADVISOR_APPLIED") })
            check("tick 5 takes the command: it raises the SMB limits and clears the command", ticks[5].says("MaxSMB raised to 30U") && clearsTrigger(5))
            check("tick 5 gives an SMB", ticks[5].smb)
            check("the limits are raised on tick 5 only", ticks.indices.filter { ticks[it].says("MaxSMB raised to 30U") } == listOf(5))
            check("the command is cleared one time", ticks.indices.filter { clearsTrigger(it) } == listOf(5))
        }
        with(evidence.getValue(AimiReplayScenarios.mealAdvisorCommandsDuringTicks)) {
            val withoutCommands = AimiReplayRig.record(scenario, recording = false, withoutScreenWrites = true)
            fun clearsTrigger(tick: Int): Boolean = wrote(tick, "aimi_meal_advisor_trigger", false)
            check("a command written while tick 0 runs does not change tick 0", results[0] == withoutCommands.results[0])
            check("tick 0 does not clear the command it did not see", !clearsTrigger(0))
            check("tick 1 gives the explicit bolus for the first command", ticks[1].says("MEAL_ADVISOR_DIRECT_SEND (Explicit)") && ticks[1].says("ADVISOR_CALC carbs=60g"))
            check("tick 1 does not clear the second command, written while it ran", ticks[1].says("Trigger Consumed") && !clearsTrigger(1))
            check("tick 2 gives the explicit bolus for the second command and clears it", ticks[2].says("MEAL_ADVISOR_DIRECT_SEND (Explicit)") && ticks[2].says("ADVISOR_CALC carbs=40g") && clearsTrigger(2))
            check("no command is left after tick 2", (3..5).none { ticks[it].says("MEAL_ADVISOR_DIRECT_SEND (Explicit)") || clearsTrigger(it) })
        }
        with(evidence.getValue(AimiReplayScenarios.mealAdvisorExplicitThenRefractory)) {
            // The same session run the way `DualEngineSimulator` runs a simulated tick.
            val simulated = AimiReplayRig.record(scenario, recording = false, asSimulator = true)
            val simulatedTicks = simulated.results.map { AimiTickEvidence(it) }
            check("a simulated tick does not see the command or the estimate of the user", simulatedTicks.none { it.says("MEAL_ADVISOR") || it.says("COB HYDRATION") })
            check(
                "a simulated tick never clears the command or the estimate of the user",
                simulated.preferenceWrites.none { writes -> writes.ofTick.any { (key, _) -> key == "aimi_meal_advisor_trigger" || key.startsWith("OApsAIMILastEstimatedCarb") } },
            )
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

        // The UAM confidence is an input of the tick. The same session at 0.0, at the default of the
        // setting and at its highest value: held here side by side, so that a change shows.
        with(evidence.getValue(AimiReplayScenarios.tableNoisyTraceUamConfidenceZero)) {
            val atDefault = evidence.getValue(AimiReplayScenarios.tableNoisyTrace)
            val atMax = evidence.getValue(AimiReplayScenarios.tableNoisyTraceUamConfidenceMax)
            check("the confidence of the three sessions is 0.0, the default of the setting and its highest value", scenario.uamConfidence == 0.0 &&
                atDefault.scenario.uamConfidence == DoubleKey.AimiUamConfidence.defaultValue && atMax.scenario.uamConfidence == DoubleKey.AimiUamConfidence.max)
            check("with a confidence of 0.0 Autodrive does not take the first tick, and the tick gives no temp basal", !ticks[0].says("V3 ENGAGED") && !ticks[0].tempBasal)
            check(
                "with the default confidence Autodrive takes the first tick and gives a temp basal above the profile rate",
                atDefault.ticks[0].says("V3 ENGAGED") && atDefault.ticks[0].tempBasal && (atDefault.ticks[0].rate ?: 0.0) > 0.9,
            )
            check("no session gives an SMB on the first tick", listOf(this, atDefault, atMax).none { it.ticks[0].smb })
        }

        // The cycle and the pregnancy scenarios, against the same session with both features off.
        val riseTwin = AimiScenarioEvidence(
            AimiReplayScenarios.riseWithoutCycleOrPregnancy,
            AimiReplayRig.record(AimiReplayScenarios.riseWithoutCycleOrPregnancy, recording = false),
        )
        file.appendText("\n" + riseTwin.report(markersOfOtherScenarios = emptySet()))
        fun AimiScenarioEvidence.doses(): List<List<Any?>> = ticks.map { listOf(it.units, it.rate, it.duration, it.eventualBg, it.sensitivity) }
        with(riseTwin) {
            check("the twin runs no cycle and no pregnancy code", ticks.none { it.says("WCycle:") || it.says("🤰") })
        }
        with(evidence.getValue(AimiReplayScenarios.cycleNoBleedMode)) {
            check("the phase is LUTEAL on every tick, with the amplitude of the mode", ticks.all { it.says("WCycle: ♀️ LUTEAL J1 | amp=0.60 | base=(1.15,1.07) ic=1.09") })
            check("the multipliers are applied, not only shown", ticks.all { it.says("dawn=gov apply") })
            check("the row of the cycle log is written on every tick", cycleLogIsWrittenOnEveryTick())
            check("the cycle learner starts at 1.00 and learns from tick to tick", ticks[0].says("learn=(1.00,1.00)") && ticks[1].says("learn=(1.02,1.01)"))
            assertNotEquals("scenario '${scenario.name}' no longer does what it is for: the dose is not the same as in the twin", riseTwin.doses(), doses())
        }
        with(evidence.getValue(AimiReplayScenarios.pregnancySwitchNoDueDate)) {
            check("the tick says that there is no due date", ticks.all { it.says("PREGNANCY MODE ON but No Due Date") })
            check("no factor of the week of pregnancy", ticks.none { it.says("GESTATION ACTIVE") })
            // Measured on 2026-11-29: in this session the switch alone changes no bolus, no temp
            // basal, no eventual glucose and no sensitivity. Held here, so that a change shows.
            assertEquals("scenario '${scenario.name}': the dose against the twin", riseTwin.doses(), doses())
        }
        with(evidence.getValue(AimiReplayScenarios.pregnancyAtTermClamp)) {
            check("the weeks are held at 42 on every tick", ticks.all { it.says("GESTATION ACTIVE: 42 SA (Past due date: turn off right after birth)") })
            check("the factors of the profile are 1.70 and 1/1.70", ticks.all { it.says("Factors: Basal x1.70 | ISF x0.59 | CR x0.59") })
            check("the profile basal and the profile sensitivity are changed", ticks.all { it.says("Adjusted: Basal 0.90->1.53 | ISF 45->26") })
            assertNotEquals("scenario '${scenario.name}' no longer does what it is for: the dose is not the same as in the twin", riseTwin.doses(), doses())
        }

        // The two scenarios that cross local midnight, against the same session with both features off.
        val midnightTwin = AimiScenarioEvidence(
            AimiReplayScenarios.riseAcrossMidnightWithoutCycleOrPregnancy,
            AimiReplayRig.record(AimiReplayScenarios.riseAcrossMidnightWithoutCycleOrPregnancy, recording = false),
        )
        file.appendText("\n" + midnightTwin.report(markersOfOtherScenarios = emptySet()))
        with(midnightTwin) {
            check("the twin runs no cycle and no pregnancy code", ticks.none { it.says("WCycle:") || it.says("🤰") })
        }
        with(evidence.getValue(AimiReplayScenarios.cycleDayChangesAtMidnight)) {
            check("ticks 0 to 3 are on day 28 of the cycle, LUTEAL", ticks.take(4).all { it.says("WCycle: ♀️ LUTEAL J28 | amp=1.00 | base=(1.25,1.12) ic=1.15") })
            check("ticks 4 to 7 are on day 1 of the next cycle, MENSTRUATION", ticks.drop(4).all { it.says("WCycle: ♀️ MENSTRUATION J1 | amp=1.00 | base=(0.92,1.00) ic=0.95") })
            check("the multipliers are applied, not only shown", ticks.all { it.says("dawn=gov apply") })
            check("the row of the cycle log is written on every tick", cycleLogIsWrittenOnEveryTick())
            assertNotEquals("scenario '${scenario.name}' no longer does what it is for: the dose is not the same as in the twin", midnightTwin.doses(), doses())
        }
        val ovulationToLuteal = evidence.getValue(AimiReplayScenarios.cycleOvulationToLutealAtMidnight)
        with(ovulationToLuteal) {
            fun sensitivityAgainstTwin(tick: Int): Int {
                val own = checkNotNull(ticks[tick].sensitivity) { "tick $tick has no sensitivity" }
                val ofTwin = checkNotNull(midnightTwin.ticks[tick].sensitivity) { "tick $tick of the twin has no sensitivity" }
                return own.compareTo(ofTwin)
            }
            check("ticks 0 to 3 are on day 16 of the cycle, OVULATION, with neutral multipliers", ticks.take(4).all { it.says("WCycle: ♀️ OVULATION J16 | amp=1.00 | base=(1.00,1.00) ic=1.00 isf=1.05") })
            check("ticks 4 to 7 are on day 17, LUTEAL, with its multipliers", ticks.drop(4).all { it.says("WCycle: ♀️ LUTEAL J17 | amp=1.00 | base=(1.25,1.12) ic=1.15 isf=0.85") })
            check("the multipliers are applied, not only shown", ticks.all { it.says("dawn=gov apply") })
            check("the ISF of ovulation is applied on ticks 0 to 3", ticks.take(4).all { it.says("WCycle ISF: OVULATION x1.05") })
            check("the ISF of the luteal phase is applied on ticks 4 to 7", ticks.drop(4).all { it.says("WCycle ISF: LUTEAL x0.85") })
            check("the sensitivity of the tick is above the one of the twin in ovulation", (0..3).all { sensitivityAgainstTwin(it) > 0 })
            check("the sensitivity of the tick is below the one of the twin in the luteal phase", (4..7).all { sensitivityAgainstTwin(it) < 0 })
            check("the row of the cycle log is written on every tick", cycleLogIsWrittenOnEveryTick())
            check("the report journal counts no failed write of the cycle log", sideEffects.flatten().none { it.contains("WCYCLE_CSV_FAIL") })
            assertNotEquals("scenario '${scenario.name}' no longer does what it is for: the dose is not the same as in the twin", midnightTwin.doses(), doses())
        }
        // A cycle log that cannot be written changes nothing in the result of a tick: the tick gives
        // the row back as a record and never learns whether the shell could write it. The same
        // session with such a log gives the same numbers, the same reason and the same console log
        // on every tick. Only the shell sees the failed write, and counts it in the report journal.
        with(evidence.getValue(AimiReplayScenarios.cycleLogCannotBeWritten)) {
            check("the shell tries to write the row of the cycle log on every tick, and the storage refuses it", ticks.indices.all { tick ->
                cycleLogWrites(tick).isNotEmpty() && cycleLogWrites(tick).all { it.endsWith(" refused") }
            })
            assertEquals("${scenario.name}: the lines of the health file of the report journal, per tick", CYCLE_LOG_FAIL_HEALTH_LINES, ticks.indices.map { healthLines(it) })
            // The same session on a phone with no UAM model: the journal also counts the ticks with no model.
            val withoutModel = scenario.withoutUamModel(AimiReplayScenarios.NO_UAM_MODEL_TWIN + scenario.name)
            val withoutModelEvidence = AimiScenarioEvidence(withoutModel, AimiReplayRig.record(withoutModel, recording = false))
            assertEquals(
                "${withoutModel.name}: the lines of the health file of the report journal, per tick",
                CYCLE_LOG_FAIL_HEALTH_LINES_WITHOUT_UAM_MODEL,
                withoutModelEvidence.ticks.indices.map { withoutModelEvidence.healthLines(it) },
            )
            for (tick in ticks.indices) {
                val (numbers, _) = AimiReplayDiff.resultDifferences(ovulationToLuteal.results[tick], results[tick])
                assertEquals("${scenario.name}, tick $tick: the numbers of the result against the session with a cycle log that works", emptyList<String>(), numbers)
                assertEquals("${scenario.name}, tick $tick: the reason against the session with a cycle log that works", ovulationToLuteal.ticks[tick].reason, ticks[tick].reason)
                assertEquals("${scenario.name}, tick $tick: the console log against the session with a cycle log that works", ovulationToLuteal.ticks[tick].consoleLog, ticks[tick].consoleLog)
            }
        }
        with(evidence.getValue(AimiReplayScenarios.pregnancyWeek8AtMidnight)) {
            check("ticks 0 to 3 are in week 7, with the factor 0.91 (the curve is smooth)", ticks.take(4).all { it.says("GESTATION ACTIVE: 7 SA") && it.says("Factors: Basal x0.91 | ISF x1.10 | CR x1.10") })
            check("ticks 4 to 7 are in week 8, with the factor 0.90", ticks.drop(4).all { it.says("GESTATION ACTIVE: 8 SA") && it.says("Factors: Basal x0.90 | ISF x1.11 | CR x1.11") })
            check("the sensitivity of the tick is higher from midnight on", (ticks[3].sensitivity ?: 0.0) < (ticks[4].sensitivity ?: 0.0))
            assertNotEquals("scenario '${scenario.name}' no longer does what it is for: the dose is not the same as in the twin", midnightTwin.doses(), doses())
        }
        // The two TPO scenarios.
        fun AimiScenarioEvidence.tpoCalls(tick: Int): List<String> = sideEffects[tick].filter { it.startsWith("TpoNotifications.") }
        fun AimiScenarioEvidence.writesTo(tick: Int, key: String): Boolean = preferenceWrites[tick].any { (name, _) -> name == key }
        with(evidence.getValue(AimiReplayScenarios.tpoManualBoostRunsOut)) {
            val ceilings = listOf(DoubleKey.OApsAIMIHighBGMaxSMB, DoubleKey.ApsMaxBasal, DoubleKey.autodriveMaxBasal)
            check("the Boost runs on ticks 0 to 4, with the three ceilings raised by 30 %", (0..4).all { tick ->
                tpoSessions[tick].startsWith("MANUAL_BOOST MICRO ACTIVE") && ceilings.all { tpoSessions[tick].contains("${it.key} ${it.defaultValue} -> ${it.defaultValue * 1.3}") }
            })
            check("the Boost ends 22 minutes after the first tick", tpoSessions[0].contains("ends at tick time +${22 * 60_000L} ms"))
            // Ticks 0 and 6 end in the drift terminator, which gives a result with no target.
            check("the target is 80 mg/dL while the Boost runs", ticks[0].targetBg == null && (1..4).all { ticks[it].targetBg == 80.0 })
            check("the target is the 100 mg/dL of the profile after the Boost", ticks[6].targetBg == null && listOf(5, 7, 8, 9).all { ticks[it].targetBg == 100.0 })
            check("no session from tick 5", (5..9).all { tpoSessions[it] == "no session" })
            check("the tick that sees the end writes the three ceilings back", ceilings.all { wrote(5, it.key, it.defaultValue) })
            check("no other tick writes a ceiling", (0..9).filter { it != 5 }.none { tick -> ceilings.any { writesTo(tick, it.key) } })
            check("the tick that sees the end takes the start notification away and shows the end notification", tpoCalls(5) == listOf("TpoNotifications.cancel", "TpoNotifications.show"))
            check("no other tick calls the notifications of TPO", (0..9).filter { it != 5 }.all { tpoCalls(it).isEmpty() })
            check("the twin without the Boost has a target above 80 mg/dL on every tick", evidence.getValue(AimiReplayScenarios.highPlateau).ticks.mapNotNull { it.targetBg }.let { targets -> targets.size >= 4 && targets.all { it > 80.0 } })
        }
        val postHypoTwin = AimiScenarioEvidence(AimiReplayScenarios.postHypoWithoutTpo, AimiReplayRig.record(AimiReplayScenarios.postHypoWithoutTpo, recording = false))
        File(TPO_REPORT_FILE).appendText("\n" + postHypoTwin.tpoReport())
        with(evidence.getValue(AimiReplayScenarios.tpoPostHypoSessionStarts)) {
            val maxSmb = DoubleKey.OApsAIMIMaxSMB
            check("no session on ticks 0 and 1", (0..1).all { tpoSessions[it] == "no session" })
            check("the session starts on tick $TPO_POST_HYPO_START_TICK", tpoSessions[TPO_POST_HYPO_START_TICK].startsWith("POST_HYPO_RECOVERY STRONG ACTIVE, started at tick time +"))
            check("the tick that starts the session writes a lower max SMB", wrote(TPO_POST_HYPO_START_TICK, maxSmb.key, 0.8) && maxSmb.defaultValue == 1.0)
            check("the tick that starts the session shows the start notification", tpoCalls(TPO_POST_HYPO_START_TICK) == listOf("TpoNotifications.show"))
            check("the session runs up to tick 10", (TPO_POST_HYPO_START_TICK..10).all { tpoSessions[it].startsWith("POST_HYPO_RECOVERY STRONG ACTIVE") })
            check("the session is over on the last tick", tpoSessions[11] == "no session")
            check("the last tick writes the max SMB of the person back", wrote(11, maxSmb.key, maxSmb.defaultValue))
            check("the last tick takes the start notification away and shows the end notification", tpoCalls(11) == listOf("TpoNotifications.cancel", "TpoNotifications.show"))
            check("no other tick writes the max SMB", (0..11).filter { it != TPO_POST_HYPO_START_TICK && it != 11 }.none { writesTo(it, maxSmb.key) })
            check("the twin with TPO off has no session", postHypoTwin.tpoSessions.all { it == "no session" })
            check("the twin with TPO off never writes the max SMB", (0..11).none { postHypoTwin.writesTo(it, maxSmb.key) })
            check("the twin with TPO off never calls the notifications of TPO", (0..11).all { postHypoTwin.tpoCalls(it).isEmpty() })
        }

        // The date and the zone of the cycle and pregnancy code come from the tick alone: the same
        // sessions in a process whose zone is 13 hours ahead of Paris (so on another local date, and
        // not near midnight there) give the same result, texts included.
        val zoneReport = StringBuilder()
        val linesThatFollowTheProcessZone = sortedSetOf<String>()
        for (scenario in listOf(
            AimiReplayScenarios.cycleNoBleedMode,
            AimiReplayScenarios.pregnancySwitchNoDueDate,
            AimiReplayScenarios.pregnancyAtTermClamp,
            AimiReplayScenarios.cycleDayChangesAtMidnight,
            AimiReplayScenarios.pregnancyWeek8AtMidnight,
            AimiReplayScenarios.cycleOvulationToLutealAtMidnight,
        )) {
            val elsewhere = AimiScenarioEvidence(scenario, AimiReplayRig.record(scenario, recording = false, processZoneId = "Pacific/Kiritimati"))
            val here = evidence.getValue(scenario)
            for (tick in here.ticks.indices) {
                assertEquals("${scenario.name}, tick $tick, dose in another process zone", here.doses()[tick], elsewhere.doses()[tick])
                assertEquals("${scenario.name}, tick $tick, reason in another process zone", here.ticks[tick].reason, elsewhere.ticks[tick].reason)
                assertEquals("${scenario.name}, tick $tick, console log size in another process zone", here.ticks[tick].consoleLog.size, elsewhere.ticks[tick].consoleLog.size)
                for ((one, other) in here.ticks[tick].consoleLog.zip(elsewhere.ticks[tick].consoleLog)) {
                    if (one == other) continue
                    zoneReport.appendLine("${scenario.name}, tick $tick: ${one.take(SHOWN_LINE_CHARS)} | ${other.take(SHOWN_LINE_CHARS)}")
                    assertFalse("${scenario.name}, tick $tick: a cycle or pregnancy line follows the zone of the process: $one | $other", one.contains("WCycle") || one.contains("🤰") || one.contains("└"))
                    linesThatFollowTheProcessZone += one.substringBefore(':')
                }
            }
        }
        File(ZONE_REPORT_FILE).writeText(zoneReport.toString())
        // Not from the cycle or the pregnancy code. One other place still reads the zone of the process:
        // `UnifiedReactivityLearner` picks the part of the day of its segment factor with the zone
        // of the process. Its analysis runs in the shell, and the tick gets the result as an input.
        // (`CircadianMealProfileStore` was the second place. It now gets the zone of the tick.)
        // This list must only get shorter.
        assertEquals(LINES_THAT_FOLLOW_THE_PROCESS_ZONE, linesThatFollowTheProcessZone.toList())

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
        const val ZONE_REPORT_FILE = "build/reports/aimi-dose-lock/coverage-process-zone.txt"
        const val TPO_REPORT_FILE = "build/reports/aimi-dose-lock/coverage-tpo.txt"
        const val SHOWN_LINE_CHARS = 200
        const val HEALTH_LINE_START = "ReportJournal.AIMI_Report_health_v1.jsonl: "

        const val BASAL_LEARNER_FILE = "aimi_basal_learner.json"
        const val CYCLE_LEARNER_FILE = "oapsaimi_wcycle_learned.json"
        const val SENSITIVITY_RATIO_FILE = "sensitivity_ratio_state.json"
        const val HEALTH_KIND_FIELD = "\"kind\":"
        val HEALTH_LINE = Regex("\"day\":\"([^\"]+)\".*\"kind\":\"([^\"]+)\",\"n\":(\\d+)")

        /**
         * What the shell writes to the health file of the report journal in the session with a cycle
         * log that cannot be written, per tick. The journal writes its counts at the first count of
         * a tick, when 30 minutes have passed or the day has changed. The row of the cycle log comes
         * before the count of the tick in the list of effects, so the failed write is the first count
         * of the tick: at tick 0 and at tick 6 it is one tick ahead of `TICK`.
         *
         * The scenario runs the shipped UAM model, as a phone does, so no tick is counted as "model
         * missing". Until 2026-12-09 the rig passed no model and this list held the lines of
         * [CYCLE_LOG_FAIL_HEALTH_LINES_WITHOUT_UAM_MODEL].
         */
        val CYCLE_LOG_FAIL_HEALTH_LINES: List<List<String>> = listOf(
            listOf("2026-03-10 WCYCLE_CSV_FAIL n=1"),
            emptyList(),
            emptyList(),
            emptyList(),
            listOf("2026-03-10 WCYCLE_CSV_FAIL n=4", "2026-03-10 TICK n=4"),
            emptyList(),
            listOf("2026-03-11 WCYCLE_CSV_FAIL n=3", "2026-03-11 TICK n=2"),
            emptyList(),
        )

        /** [CYCLE_LOG_FAIL_HEALTH_LINES] for the same session with no UAM model: every tick is also counted as "model missing". */
        val CYCLE_LOG_FAIL_HEALTH_LINES_WITHOUT_UAM_MODEL: List<List<String>> = listOf(
            listOf("2026-03-10 WCYCLE_CSV_FAIL n=1"),
            emptyList(),
            emptyList(),
            emptyList(),
            listOf("2026-03-10 WCYCLE_CSV_FAIL n=4", "2026-03-10 TICK n=4", "2026-03-10 UAM_MODEL_MISSING n=4"),
            emptyList(),
            listOf("2026-03-11 WCYCLE_CSV_FAIL n=3", "2026-03-11 TICK n=2", "2026-03-11 UAM_MODEL_MISSING n=2"),
            emptyList(),
        )

        /**
         * The tick on which the post-hypo session of TPO starts. The same pack must be proposed for
         * 10 minutes, and the ticks are 5 minutes apart, so the test of the 10 minutes is made exactly
         * on its limit. TPO gets the time of the tick, so the third tick (tick 2) is exactly 10 minutes
         * after the first, and the test (`>=`) passes there, always. When TPO read a clock, the count
         * of the clock reads of the two ticks decided between tick 2 and tick 3.
         */
        const val TPO_POST_HYPO_START_TICK = 2

        /** The start, up to the first colon, of each console log line that is not the same in another process zone. */
        val LINES_THAT_FOLLOW_THE_PROCESS_ZONE: List<String> = listOf(
            "  │ segmentFactor (EVENING_16_24)",
            "  │ segmentFactor (MORNING_6_11)",
        )
    }
}
