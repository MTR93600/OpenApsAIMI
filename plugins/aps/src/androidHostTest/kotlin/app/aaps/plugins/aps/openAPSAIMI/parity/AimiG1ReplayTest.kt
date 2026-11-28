package app.aaps.plugins.aps.openAPSAIMI.parity

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Gate G1 of the Rust core plan: a recorded tick of the Kotlin engine, run again on a fresh Kotlin
 * engine that is fed only from the capture, must give the same result bit for bit.
 *
 * Robolectric is needed because the full tick loads classes that touch Android storage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AimiG1ReplayTest {

    private fun reasonOf(result: JsonElement): String = ((result as JsonObject)["reason"] as JsonPrimitive).content

    /**
     * The recorder must not change the dose: the same scenario on two fresh engines, one with
     * recording off and one with recording on, gives the same result for every tick, bit for bit.
     * The text fields are compared too.
     *
     * The test also checks two things that this proof stands on:
     * - every tick ran to its end. A tick that throws ends in a safe hold, and two safe holds
     *   would be equal without proving anything;
     * - the rig is repeatable: two runs with recording off give the same results. Without that a
     *   difference between off and on could come from the rig and not from the recorder.
     */
    @Test
    fun `recording a tick does not change its result`() {
        for (scenario in AimiReplayScenarios.all) {
            val off = AimiReplayRig.record(scenario, recording = false)
            val on = AimiReplayRig.record(scenario, recording = true)
            val offAgain = AimiReplayRig.record(scenario, recording = false)

            assertEquals(scenario.name, scenario.ticks.size, on.captures.size)
            assertEquals(scenario.name, emptyList<AimiReplayCapture>(), off.captures)
            for (index in scenario.ticks.indices) {
                val reason = reasonOf(off.results[index])
                assertFalse("${scenario.name}, tick $index did not run to its end: $reason", reason.startsWith("AIMI safe"))
                assertFalse("${scenario.name}, tick $index left early: $reason", reason == "no GS")
                val (repeatNumbers, repeatTexts) = AimiReplayDiff.resultDifferences(off.results[index], offAgain.results[index])
                assertEquals("${scenario.name}, tick $index, recording off | recording off again", emptyList<String>(), repeatNumbers + repeatTexts)
                val (numbers, texts) = AimiReplayDiff.resultDifferences(off.results[index], on.results[index])
                assertEquals("${scenario.name}, tick $index, recording off | recording on", emptyList<String>(), numbers + texts)
            }
        }
    }

    /**
     * The collaborators of the engine that the rig replaces by fakes with fixed answers. What the
     * real ones would read from the database, the clock or the preferences is not seen by the
     * rig, so this is the list of its blind spots. It must only get shorter.
     */
    @Test
    fun `the faked collaborators of the rig engine are the known list`() {
        val session = AimiReplayRig.record(AimiReplayScenarios.flatAtTarget, recording = false)

        assertEquals(FAKED_COLLABORATORS, session.fakedCollaborators)
    }

    /**
     * Records [scenario], replays it, and gives the findings as text in a fixed order, so that a
     * test can hold them as a constant. Counts that are not the same in every run of the test are
     * left out: the number of clock reads of a recorded tick is one of them, so only the
     * difference between the recorded and the replayed number is given. The number of clock reads
     * other threads make while a tick runs is another: a background job that the tick started
     * reads the clock during the tick in one run and after it in the next. So only "some" or
     * "none" is given, and the count per tick is printed.
     *
     * The replay is fed from the captures alone, and a read the capture cannot answer throws.
     */
    private fun findings(scenario: AimiReplayScenario): String {
        val session = AimiReplayRig.record(scenario)
        val replayed = AimiReplayRig.replay(captures = session.captures, recordedClockCallers = session.clockCallers)
        // The size of each capture file, for the person who reads the test report.
        println("G1 SIZE '${scenario.name}' capture JSON bytes per tick: " + session.captures.joinToString(" ") { it.encodeToString().toByteArray(Charsets.UTF_8).size.toString() })
        val diffs = session.captures.indices.map { AimiReplayDiff.compare(session.captures[it], replayed[it], session.sideEffects[it]) }
        for (diff in diffs) {
            // The details of each tick, for the person who reads the test report.
            println("G1 '${scenario.name}' tick ${diff.tickIndex}: exact=${diff.exact} safeHold=${diff.safeHold} clockReadsOfOtherThreads=${diff.otherThreadClockReads}")
            diff.resultDifferences.take(6).forEach { println("G1   number  ${it.take(300)}") }
            diff.textDifferences.take(4).forEach { println("G1   text    ${it.take(300)}") }
            diff.preferenceEffectDifferences.take(6).forEach { println("G1   pref    $it") }
            (diff.persistenceEffectDifferences + diff.sideEffectDifferences).forEach { println("G1   effect  ${it.take(300)}") }
            diff.unrecordedReads.take(8).forEach { println("G1   unread  $it") }
        }
        val firstInexact = diffs.firstOrNull { !it.exact }
        fun perTick(count: (AimiTickDiff) -> Int): String = diffs.joinToString(" ") { count(it).toString() }
        return listOf(
            "ticks ${diffs.size}, exact ${diffs.count { it.exact }}, safe holds ${diffs.count { it.safeHold != null }}",
            "first difference: " + (firstInexact?.let { "tick ${it.tickIndex}, " + (it.firstDifferentField?.let { field -> "field $field" } ?: "no field of the result, see the reads") } ?: "none"),
            "number fields of the result that differ, per tick: " + perTick { it.resultDifferences.size },
            "text fields of the result that differ, per tick: " + perTick { it.textDifferences.size },
            "preference writes that differ: " + diffs.flatMap { diff -> diff.preferenceEffectDifferences.map { it.substringBefore(':') } }.distinct().sorted().joinToString(", "),
            "database writes and side effects that differ, per tick: " + perTick { it.persistenceEffectDifferences.size + it.sideEffectDifferences.size },
            "unrecorded preference keys: " + diffs.flatMap { it.unrecordedPreferenceReads }.distinct().sorted().joinToString(", "),
            "unrecorded reads of the tick: " + diffs.flatMap { diff -> diff.unrecordedReads.filter { it.onTickThread }.map { it.place } }.distinct().sorted().joinToString(", "),
            "unrecorded reads of other threads: " + diffs.flatMap { diff -> diff.unrecordedReads.filter { !it.onTickThread }.map { it.place } }.distinct().sorted().joinToString(", "),
            "recorded reads the replay did not ask for: " + diffs.flatMap { it.unusedReads }.distinct().sorted().joinToString(", "),
            "clock reads, recorded minus replayed, per tick: " + perTick { it.clockReadsRecorded - it.clockReadsReplayed },
            "clock reads past the end of the record, per tick: " + perTick { it.extraClockReads },
            "clock reads of other threads during the tick: " + if (diffs.any { it.otherThreadClockReads > 0 }) "some" else "none",
            "DateUtil.now reads of the engine, recorded minus replayed, per tick: " + perTick { it.dateUtilReadsRecorded - it.dateUtilReadsReplayed },
            "DateUtil.now reads of the engine past the end of the record, per tick: " + perTick { it.extraDateUtilReads },
            "DateUtil.now reads of the engine on other threads during the tick, per tick: " + perTick { it.otherThreadDateUtilReads },
            "DateUtil.now reads of the collaborators, never recorded, per tick: " + perTick { it.dateUtilNowReads },
            "notes: " + diffs.flatMap { it.notes }.distinct().sorted().joinToString("; "),
        ).joinToString("\n") { it.trimEnd() }
    }

    /**
     * Gate G1 itself: the replay has the captures and nothing more.
     *
     * G1 does not pass yet. The texts below are the known gap list, per scenario, as the rig
     * measures it today. Since step C1.g the capture holds what the tick gets from its glucose
     * calculator, the glucose table it reads itself, the `DateUtil.now()` values of the engine
     * and the full arguments. With that, in the first three scenarios (flat, rise, fall) every
     * number field of the result replays bit for bit in every tick, and so do the writes. Three
     * things are left there, and they keep every tick from being exact:
     * - `Therapy.refreshBlocking` reads the therapy events on another thread while the tick waits
     *   for it. That read is not recorded (`persistenceLayer.getTherapyEventDataFromTime`);
     * - `UnifiedReactivityLearner` has its own access to the database and its own `DateUtil`. From
     *   the second tick on its lines in the log differ, and it reads the clock one time more or less;
     * - the collaborators of the engine read `DateUtil.now()` through their own `DateUtil`, which
     *   the recorder does not see.
     *
     * The scenarios of step C2.0 show more:
     * - the therapy notes are not in the capture, because of the unrecorded read above. A replay
     *   of a session with a meal mode or a sport mode started by a note does not see the mode. It
     *   takes another path, asks for reads the capture does not hold, and every tick ends in a
     *   safe hold (lunch mode by note, sport mode by note). Before the rig cleared the snapshot
     *   that `Therapy` keeps in a static field, the replay got the notes of its own recording
     *   from that field, and these two scenarios looked exact in their numbers;
     * - the answers of the physiology adapter (health snapshot, steps, heart rate) are not in the
     *   capture. In the walk scenario the replayed tick gets a person at rest, and its temp basal
     *   `rate` is not the recorded one;
     * - where the reactivity factor of `UnifiedReactivityLearner` is not 1, the recorded
     *   `learnersInfo` holds it and the replayed one does not (high plateau, low then rebound);
     * - in some scenarios a recorded `persistenceLayer.getTherapyEventDataFromTime` read is not
     *   asked for by the replay, which asks with another time. In a replay the other threads get
     *   the clock of the machine, not a recorded value, and the read of the notes runs on one.
     *
     * The numbers here must only go down. When a fix closes a gap this test fails, and the list
     * must then be brought up to date. Do not make the comparison weaker to keep it green.
     */
    @Test
    fun `gate G1 - the known gaps of a replay from the captures alone`() {
        val actual = AimiReplayScenarios.all.associate { it.name to findings(it) }
        for ((name, text) in actual) println("G1 FINDINGS '$name'\n$text")
        // The measured list as a file, for the person who has to bring the expected list up to date.
        val file = File("build/reports/aimi-dose-lock/g1-findings.txt")
        file.parentFile.mkdirs()
        file.writeText(actual.entries.joinToString("\n\n") { (name, text) -> "'$name'\n$text" })
        for ((name, text) in actual) assertEquals("G1 findings of '$name'", G1_FINDINGS[name], text)
        assertEquals(G1_FINDINGS.keys, actual.keys)
    }

    private companion object {

        val FAKED_COLLABORATORS: List<String> = listOf(
            "AIMIInsulinDecisionAdapterMTR",
            "ActivePlugin",
            "AimiAuditor",
            "AimiBehaviorProfileSource",
            "AimiContextLlm",
            "AimiEmergencySos",
            "AimiHealthContext",
            "AimiSmbComparison",
            "AimiTpo",
            "AutosensDataStore",
            "BgSource",
            "DateUtil",
            "DecimalFormatter",
            "FabricPrivacy",
            "IobCobCalculator",
            "NotificationManager",
            "ProfileFunction",
            "ProfileUtil",
            "PumpWithConcentration",
            "TextResolver",
            "UiInteraction",
        )

        /**
         * The measured gap list of each scenario, as `findings` gives it. The test writes the list
         * it measures to `build/reports/aimi-dose-lock/g1-findings.txt` of the module.
         */
        val G1_FINDINGS: Map<String, String> = mapOf(
            "flat at target" to """
                ticks 6, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 28 28 28 28 28
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for:
                clock reads, recorded minus replayed, per tick: 0 1 0 0 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 3 2 3 2 3 2
                notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "steady rise" to """
                ticks 8, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 29 29 29 29 29 30 30
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for:
                clock reads, recorded minus replayed, per tick: 0 1 0 0 0 0 0 1
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 3 2 3 2 3 2 3 2
                notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "fall toward low" to """
                ticks 6, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 27 27 27 27 27
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for:
                clock reads, recorded minus replayed, per tick: 0 1 0 0 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 3 2 3 2 3 2
                notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "declared meal with carbs on board" to """
                ticks 10, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 29 29 29 29 29 29 29 29 29
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for:
                clock reads, recorded minus replayed, per tick: 0 1 0 0 0 0 0 1 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 3 2 3 2 3 2 3 2 3 2
                notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "undeclared fast rise" to """
                ticks 10, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 29 29 29 29 29 29 29 29 29
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for:
                clock reads, recorded minus replayed, per tick: 0 1 0 0 0 0 0 1 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 3 2 3 2 3 2 3 2 3 2
                notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "high plateau with insulin on board" to """
                ticks 8, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 1 1 1
                text fields of the result that differ, per tick: 0 0 0 0 0 31 1 40
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for: persistenceLayer.getTherapyEventDataFromTime
                clock reads, recorded minus replayed, per tick: 0 0 0 0 0 1 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 0 0 0 0 3 2 0 3
                notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "fast fall with insulin on board" to """
                ticks 9, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 0 0 0 0 0 0 0 0
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for: persistenceLayer.getTherapyEventDataFromTime
                clock reads, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 0 0 0 0 0 0 0 0 0
                notes:
            """.trimIndent(),
            "low then rebound" to """
                ticks 12, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 1 1 1 1 1
                text fields of the result that differ, per tick: 0 0 0 0 0 30 30 31 40 40 40 40
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for: persistenceLayer.getTherapyEventDataFromTime
                clock reads, recorded minus replayed, per tick: 0 0 0 0 0 1 0 0 0 0 0 1
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 3 0 0 0 0 3 2 3 2 3 2 3
                notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "steady rise at night" to """
                ticks 8, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 29 29 29 29 29 29 29
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for:
                clock reads, recorded minus replayed, per tick: 0 1 0 0 0 0 0 1
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 3 2 3 2 3 2 3 2
                notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "raised temp target" to """
                ticks 8, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 0 0 0 0 0 0 0
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for: persistenceLayer.getTherapyEventDataFromTime
                clock reads, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 0 0 0 0 0 0 0 0
                notes:
            """.trimIndent(),
            "lowered temp target" to """
                ticks 8, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 0 0 0 0 0 0 0
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for: persistenceLayer.getTherapyEventDataFromTime
                clock reads, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 3 0 0 0 0 0 0 0
                notes:
            """.trimIndent(),
            "SMB off by preference" to """
                ticks 10, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 28 28 28 28 28 28 28 28 28
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for:
                clock reads, recorded minus replayed, per tick: 0 1 0 0 0 0 0 1 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 3 2 3 2 3 2 3 2 3 2
                notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "micro bolus not allowed" to """
                ticks 8, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 0 0 0 0 0 0 0
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for: persistenceLayer.getTherapyEventDataFromTime
                clock reads, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 0 0 0 0 0 0 0 0
                notes:
            """.trimIndent(),
            "lunch mode by note" to """
                ticks 10, exact 0, safe holds 10
                first difference: tick 0, field bg
                number fields of the result that differ, per tick: 10 10 10 10 10 10 8 12 12 12
                text fields of the result that differ, per tick: 8 8 8 7 7 7 6 139 150 151
                preference writes that differ: oa_aimi_last_legacy_prebolus_time_ms, oa_aimi_last_prebolus_time_ms, oa_aimi_pending_legacy_prebolus_expiry_ms, oa_aimi_pending_legacy_prebolus_unit_milli
                database writes and side effects that differ, per tick: 0 0 1 1 1 1 1 1 1 1
                unrecorded preference keys:
                unrecorded reads of the tick: iobCobCalculator.ads.getBucketedDataTableCopy, persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for: glucoseStatusCalculatorAimi.getRecentGlucose, persistenceLayer.getTherapyEventDataFromTime, tddCalculator.averageTDD, tirCalculator.averageTIR
                clock reads, recorded minus replayed, per tick: 3 3 3 3 3 3 2 16 17 16
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 9 6 6 6 6 6 4 10 10 10
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 0 0 0 0 0 0 0 0 0 0
                notes: cache reads differ from the record: first other entry is tdd24h in the record and sensorInsertionMsCache in the replay; cache reads differ from the record: the replay stops before effectiveProfileCache; cache reads differ from the record: the replay stops before lastSmbCache; cache reads differ from the record: the replay stops before tempBasalsCache; clock reads differ from the record: first other entry is AimiLoopTelemetry.enterPhase in the record and DetermineBasalaimiSMB2.determine_basal in the replay; clock reads differ from the record: first other entry is Therapy.refreshIfNeededAsync in the record and DetermineBasalaimiSMB2.determine_basal in the replay
            """.trimIndent(),
            "sport mode by note" to """
                ticks 6, exact 0, safe holds 6
                first difference: tick 0, field bg
                number fields of the result that differ, per tick: 10 10 10 10 10 10
                text fields of the result that differ, per tick: 12 12 12 12 31 31
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 1 1 1 1
                unrecorded preference keys:
                unrecorded reads of the tick: glucoseStatusCalculatorAimi.getRecentGlucose, persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads:
                recorded reads the replay did not ask for: iobCobCalculator.ads.getBucketedDataTableCopy, persistenceLayer.getTherapyEventDataFromTime
                clock reads, recorded minus replayed, per tick: 9 9 9 9 9 10
                clock reads past the end of the record, per tick: 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 2 2 2 2 2 2
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 0 0 0 0 0 0
                notes: cache reads differ from the record: the replay stops before tdd24h; clock reads differ from the record: first other entry is BasalNeuralLearner.updateGovernanceWindow in the record and DetermineBasalaimiSMB2.determine_basal in the replay
            """.trimIndent(),
            "stop note ends a meal mode" to """
                ticks 7, exact 0, safe holds 3
                first difference: tick 0, field bg
                number fields of the result that differ, per tick: 10 10 8 0 0 0 0
                text fields of the result that differ, per tick: 8 8 6 0 29 29 29
                preference writes that differ: oa_aimi_last_legacy_prebolus_time_ms, oa_aimi_last_prebolus_time_ms, oa_aimi_pending_legacy_prebolus_expiry_ms, oa_aimi_pending_legacy_prebolus_unit_milli
                database writes and side effects that differ, per tick: 0 0 1 2 1 1 1
                unrecorded preference keys:
                unrecorded reads of the tick: iobCobCalculator.ads.getBucketedDataTableCopy, persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for: persistenceLayer.getTherapyEventDataFromTime
                clock reads, recorded minus replayed, per tick: 3 3 2 0 1 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 9 6 4 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 0 0 0 3 2 3 2
                notes: cache reads differ from the record: the replay stops before effectiveProfileCache; cache reads differ from the record: the replay stops before lastSmbCache; clock reads differ from the record: first other entry is AimiLoopTelemetry.enterPhase in the record and DetermineBasalaimiSMB2.determine_basal in the replay; clock reads differ from the record: first other entry is Therapy.refreshIfNeededAsync in the record and DetermineBasalaimiSMB2.determine_basal in the replay; clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "walk with raised heart rate" to """
                ticks 8, exact 0, safe holds 0
                first difference: tick 0, field consoleLog[7]
                number fields of the result that differ, per tick: 0 1 1 1 1 1 1 1
                text fields of the result that differ, per tick: 43 82 92 92 92 92 92 92
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for: persistenceLayer.getTherapyEventDataFromTime
                clock reads, recorded minus replayed, per tick: 0 0 1 0 0 0 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 0 3 2 3 2 3 2 3
                notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "small child profile" to """
                ticks 8, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 29 29 29 29 29 30 30
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime, persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for:
                clock reads, recorded minus replayed, per tick: 0 1 0 0 0 0 0 1
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 3 2 3 2 3 2 3 2
                notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay
            """.trimIndent(),
            "large adult profile" to """
                ticks 8, exact 0, safe holds 0
                first difference: tick 0, no field of the result, see the reads
                number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0
                text fields of the result that differ, per tick: 0 0 0 0 0 0 0 0
                preference writes that differ:
                database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0
                unrecorded preference keys:
                unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
                unrecorded reads of other threads: persistenceLayer.getTherapyEventDataFromTime
                recorded reads the replay did not ask for: persistenceLayer.getTherapyEventDataFromTime
                clock reads, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0
                clock reads of other threads during the tick: some
                DateUtil.now reads of the engine, recorded minus replayed, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine past the end of the record, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the engine on other threads during the tick, per tick: 0 0 0 0 0 0 0 0
                DateUtil.now reads of the collaborators, never recorded, per tick: 0 0 0 0 0 0 0 0
                notes:
            """.trimIndent(),
        )
    }
}
