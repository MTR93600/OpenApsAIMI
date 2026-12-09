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
        for (scenario in AimiReplayScenarios.allWithNoModelTwins) {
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
     *
     * It got longer by one name when the real TPO replaced the `AimiTpo` fake: two leaves of the real
     * TPO are fakes now. `AiCoachingService` fails when it is called, and `TpoNotifications` only
     * notes its calls.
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
     * The tick of the replay is fed from the captures alone, and a read the capture cannot answer
     * throws. The shell of the replay gets one thing more: the files its storage cannot write
     * (`AimiReplayScenario.unwritableFiles`). No tick learns that, see `AimiReplayRig.replay`.
     */
    private fun findings(scenario: AimiReplayScenario): String {
        val session = AimiReplayRig.record(scenario)
        val replayed = AimiReplayRig.replay(captures = session.captures, recordedClockCallers = session.clockCallers, unwritableFiles = scenario.unwritableFiles)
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
            diff.tickEffectDifferences.take(12).forEach { println("G1   tickfx  ${it.take(300)}") }
            diff.uamCallDifferences.take(6).forEach { println("G1   uamcall ${it.take(300)}") }
            diff.unrecordedReads.take(8).forEach { println("G1   unread  $it") }
        }
        val firstInexact = diffs.firstOrNull { !it.exact }
        fun perTick(count: (AimiTickDiff) -> Int): String = diffs.joinToString(" ") { count(it).toString() }
        return listOf(
            "ticks ${diffs.size}, exact ${diffs.count { it.exact }}, safe holds ${diffs.count { it.safeHold != null }}",
            "first difference: " + (firstInexact?.let { "tick ${it.tickIndex}, " + (it.firstDifferentField?.let { field -> "field $field" } ?: "no field of the result, see the effects and the reads") } ?: "none"),
            "number fields of the result that differ, per tick: " + perTick { it.resultDifferences.size },
            "text fields of the result that differ, per tick: " + perTick { it.textDifferences.size },
            "preference writes that differ: " + diffs.flatMap { diff -> diff.preferenceEffectDifferences.map { it.substringBefore(':') } }.distinct().sorted().joinToString(", "),
            "database writes and side effects that differ, per tick: " + perTick { it.persistenceEffectDifferences.size + it.sideEffectDifferences.size },
            "values of the effects of the tick that differ, per tick: " + perTick { it.tickEffectDifferences.size },
            "calls to the UAM model that differ, per tick: " + perTick { it.uamCallDifferences.size },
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
     * and the full arguments. Since step C2.a the therapy notes are an argument of the tick and
     * are in the capture too (`AimiReplayArguments.therapyNotes`): the tick reads them no more, so
     * no read of the tick thread is unrecorded, and a replay sees the meal, sport and stop modes
     * of its recording. With that, no tick ends in a safe hold.
     *
     * Since step C2.b the state of `UnifiedReactivityLearner` is an argument of the tick too
     * (`AimiReplayArguments.reactivity`), and the analysis of the learner runs after the tick,
     * outside the recording. The tick asks the learner nothing, so its log lines and the factor
     * in `learnersInfo` replay as recorded, the learner reads no clock and no `DateUtil.now()`
     * inside the tick, and its background reads (`getBgReadingsDataFromTime`,
     * `getTherapyEventDataFromTime`) are no part of a tick.
     *
     * Since step C2.b2 the physiology of the person is an argument of the tick too
     * (`AimiReplayArguments.physio`): the health snapshot, the context, the steps and the heart
     * rate. The tick asks the physiology adapter and the health repository nothing, so the walk
     * scenario replays with its steps and its heart rate. With that, all 19 scenarios are exact
     * in every tick, see `exactFindings`.
     *
     * Since step C2.c the time of the tick and its time zone are an argument of the tick too
     * (`AimiTickTime`, in the capture as `AimiReplayArguments.currentTime` and `tickZoneId`). The
     * replay makes the time of each tick from these two and no more from the zone of the process.
     * The local hour, the day of the week, the time stamps of the log lines and of the records, and
     * the basal governor of `BasalNeuralLearner` take the time of the tick and read no clock.
     *
     * Still open after step C2.c: the tick still reads the wall clock and `DateUtil.now()` where it
     * works out an age or a duration (`AimiTickTimeReadsTest` holds the list). So a capture still
     * holds a list of clock values per tick (`clockReads`, `dateUtilReads`) and not one time, and a
     * replay still gives them back in order. In the recording, the glucose calculator reads
     * `DateUtil.now()` through its own `DateUtil`, which the recorder does not see; the replay
     * answers for the calculator from the capture, so it makes no such read.
     *
     * Since 2026-12-09 the comparison also covers the effects a tick gives back
     * (`AimiReplayCapture.tickEffects`): their kinds, their order and their content. Before that only
     * the result, the database writes, the preference writes and the journal lines were compared, so
     * a tick could give other records in a replay and still count as exact. The first input found
     * that way is the ISF of the profile that the shell notes before a tick: the tick reads it from
     * `IsfSourceTelemetry`, and the capture holds it now (`AimiReplayArguments.profileStaticIsfMgdl`).
     * A replay also starts as a new process would: every process-wide value is reset before it, see
     * `AimiRigProcessStatics` and `AimiReplayLeftoverTest`.
     *
     * Still outside the capture: the other values a shell of the app sets in process-wide places
     * before a tick (the rest of `IsfSourceTelemetry`, `CommandedIsf`, the `PEAK_GOV` line of
     * `PkpdTickTelemetry`, the caches of the auditor). The rig sets
     * none of them, so no scenario shows them. The UAM confidence was one of them until 2026-12-09: it
     * is an argument of the tick now, and the capture holds it (`AimiReplayArguments.uamConfidence`).
     *
     * The numbers here must only go down. When a fix closes a gap this test fails, and the list
     * must then be brought up to date. Do not make the comparison weaker to keep it green.
     */
    @Test
    fun `gate G1 - the known gaps of a replay from the captures alone`() {
        val actual = AimiReplayScenarios.allWithNoModelTwins.associate { it.name to findings(it) }
        for ((name, text) in actual) println("G1 FINDINGS '$name'\n$text")
        // The measured list as a file, for the person who has to bring the expected list up to date.
        val file = File("build/reports/aimi-dose-lock/g1-findings.txt")
        file.parentFile.mkdirs()
        file.writeText(actual.entries.joinToString("\n\n") { (name, text) -> "'$name'\n$text" })
        for ((name, text) in actual) assertEquals("G1 findings of '$name'", G1_FINDINGS_WITH_TWINS[name], text)
        assertEquals(G1_FINDINGS_WITH_TWINS.keys, actual.keys)
    }

    private companion object {

        val FAKED_COLLABORATORS: List<String> = listOf(
            "ActivePlugin",
            "AiCoachingService",
            "AimiAuditor",
            "AimiBehaviorProfileSource",
            "AimiContextLlm",
            "AimiEmergencySos",
            "AimiSmbComparison",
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
            "TpoNotifications",
            "UiInteraction",
        )

        /**
         * The findings of a scenario of [ticks] ticks that replays exactly: every tick gives the
         * recorded result bit for bit, with the same texts, the same effects, the same writes and the same number of
         * clock reads, and the replay asked for nothing the capture does not hold.
         *
         * "clock reads of other threads during the tick: some" is not a difference of the replay:
         * the background jobs of a tick read the clock while the tick runs.
         *
         * @param clockReadsOfOtherThreads "some", or "none" for a scenario in which no tick starts a background job.
         */
        fun exactFindings(ticks: Int, clockReadsOfOtherThreads: String = "some"): String {
            val zeros = List(ticks) { "0" }.joinToString(" ")
            return """
                ticks $ticks, exact $ticks, safe holds 0
                first difference: none
                number fields of the result that differ, per tick: $zeros
                text fields of the result that differ, per tick: $zeros
                preference writes that differ:
                database writes and side effects that differ, per tick: $zeros
                values of the effects of the tick that differ, per tick: $zeros
                calls to the UAM model that differ, per tick: $zeros
                unrecorded preference keys:
                unrecorded reads of the tick:
                unrecorded reads of other threads:
                recorded reads the replay did not ask for:
                clock reads, recorded minus replayed, per tick: $zeros
                clock reads past the end of the record, per tick: $zeros
                clock reads of other threads during the tick: $clockReadsOfOtherThreads
                DateUtil.now reads of the engine, recorded minus replayed, per tick: $zeros
                DateUtil.now reads of the engine past the end of the record, per tick: $zeros
                DateUtil.now reads of the engine on other threads during the tick, per tick: $zeros
                DateUtil.now reads of the collaborators, never recorded, per tick: $zeros
                notes:
            """.trimIndent()
        }

        /**
         * The measured gap list of each scenario, as `findings` gives it. The test writes the list
         * it measures to `build/reports/aimi-dose-lock/g1-findings.txt` of the module.
         */
        val G1_FINDINGS: Map<String, String> = mapOf(
            "flat at target" to exactFindings(ticks = 6),
            "steady rise" to exactFindings(ticks = 8),
            "fall toward low" to exactFindings(ticks = 6),
            "declared meal with carbs on board" to exactFindings(ticks = 10),
            "undeclared fast rise" to exactFindings(ticks = 10),
            "high plateau with insulin on board" to exactFindings(ticks = 8),
            "fast fall with insulin on board" to exactFindings(ticks = 9),
            "low then rebound" to exactFindings(ticks = 12),
            "steady rise at night" to exactFindings(ticks = 8),
            "raised temp target" to exactFindings(ticks = 8),
            "lowered temp target" to exactFindings(ticks = 8),
            "SMB off by preference" to exactFindings(ticks = 10),
            "micro bolus not allowed" to exactFindings(ticks = 8),
            "lunch mode by note" to exactFindings(ticks = 10),
            "sport mode by note" to exactFindings(ticks = 6),
            "stop note ends a meal mode" to exactFindings(ticks = 7),
            "stop note does not delete a cannula change" to exactFindings(ticks = 6),
            "stop note expires inside the session" to exactFindings(ticks = 7),
            "walk with raised heart rate" to exactFindings(ticks = 8),
            "small child profile" to exactFindings(ticks = 8),
            "large adult profile" to exactFindings(ticks = 8),
            "meal advisor automatic window" to exactFindings(ticks = 12),
            "meal advisor explicit run then refractory" to exactFindings(ticks = 8),
            "meal advisor stale estimate" to exactFindings(ticks = 6),
            "meal advisor trigger with a stale estimate" to exactFindings(ticks = 6),
            "meal advisor commands written during ticks" to exactFindings(ticks = 6),
            "context activity ends" to exactFindings(ticks = 10),
            "context slow carb meal passes its delay" to exactFindings(ticks = 10),
            "T3C legacy way, rise to the hyper floor" to exactFindings(ticks = 10),
            "T3C legacy way, Autodrive in shadow" to exactFindings(ticks = 6),
            "endometriosis pain flare ends" to exactFindings(ticks = 10),
            "IOB with a last bolus time" to exactFindings(ticks = 8),
            "cycle, mode with no bleeding" to exactFindings(ticks = 8),
            "pregnancy switch with no due date" to exactFindings(ticks = 8),
            "pregnancy at the upper limit of the weeks" to exactFindings(ticks = 8),
            "cycle day changes at midnight" to exactFindings(ticks = 8),
            "pregnancy reaches week 8 at midnight" to exactFindings(ticks = 8),
            "cycle, ovulation to luteal at midnight" to exactFindings(ticks = 8),
            "twin: cycle, ovulation to luteal with a cycle log that cannot be written" to exactFindings(ticks = 8),
            "TPO, manual Boost runs out" to exactFindings(ticks = 10),
            "TPO, post-hypo session starts and runs out" to exactFindings(ticks = 12),
            "cycle day is later than the average length" to exactFindings(ticks = 8),
            "table status, noisy trace" to exactFindings(ticks = 8),
            "table status, rise onset" to exactFindings(ticks = 10),
            "table status, peak turn-around" to exactFindings(ticks = 12),
            "table status, sensor gap of 35 minutes" to exactFindings(ticks = 8),
            "table status, compression low" to exactFindings(ticks = 10),
            "table status, new sensor with few rows" to exactFindings(ticks = 8),
            "table status, values of 39 or below" to exactFindings(ticks = 10),
            "table status, one reading per minute" to exactFindings(ticks = 12),
            // Every tick of these two ends in the meal mode, before the tick starts a background job.
            // So no other thread reads the clock. The first one is replayed over its restart.
            "restart inside the prebolus window" to exactFindings(ticks = 4, clockReadsOfOtherThreads = "none"),
            "no restart inside the prebolus window" to exactFindings(ticks = 4, clockReadsOfOtherThreads = "none"),
            "restart inside the prebolus window, prebolus not delivered" to exactFindings(ticks = 4, clockReadsOfOtherThreads = "none"),
            "restart after the second prebolus" to exactFindings(ticks = 5, clockReadsOfOtherThreads = "none"),
            "no restart after the second prebolus" to exactFindings(ticks = 5, clockReadsOfOtherThreads = "none"),
            "restart after the second prebolus, second prebolus not delivered" to exactFindings(ticks = 5, clockReadsOfOtherThreads = "none"),
            "meal advisor command with a small estimate" to exactFindings(ticks = 8),
            "restart after a low changed the basal learner" to exactFindings(ticks = 12),
            "restart with a learned cycle state" to exactFindings(ticks = 8),
            "quiet fall that folds the sensitivity ratio" to exactFindings(ticks = 11),
            "twin: table status, noisy trace with a UAM confidence of 0.0" to exactFindings(ticks = 8),
            "twin: table status, noisy trace with the highest UAM confidence" to exactFindings(ticks = 8),
        )

        /**
         * [G1_FINDINGS], then the same findings for the twin of each scenario with no UAM model
         * (`AimiReplayScenarios.withoutUamModel`). With the shipped model the replay gives the recorded
         * answers of the model back and runs no model; with no model the answer is 0 in both.
         */
        val G1_FINDINGS_WITH_TWINS: Map<String, String> = G1_FINDINGS + G1_FINDINGS.mapKeys { AimiReplayScenarios.NO_UAM_MODEL_TWIN + it.key }
    }
}
