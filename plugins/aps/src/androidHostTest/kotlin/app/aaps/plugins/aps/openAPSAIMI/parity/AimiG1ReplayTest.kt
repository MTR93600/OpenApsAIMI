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
     * difference between the recorded and the replayed number is given.
     *
     * @param beyondFirstGap false for gate G1: strict replay from the captures alone. True to
     * look behind the first gap: the glucose table is carried over beside the captures, and an
     * unrecorded read gets a neutral value and does not stop the tick.
     */
    private fun findings(scenario: AimiReplayScenario, beyondFirstGap: Boolean): String {
        val session = AimiReplayRig.record(scenario)
        val replayed = AimiReplayRig.replay(
            captures = session.captures,
            lenient = beyondFirstGap,
            bridge = session.bridge.takeIf { beyondFirstGap },
            recordedClockCallers = session.clockCallers,
        )
        val diffs = session.captures.indices.map { AimiReplayDiff.compare(session.captures[it], replayed[it], session.sideEffects[it]) }
        for (diff in diffs) {
            // The details of each tick, for the person who reads the test report.
            println("G1 '${scenario.name}' beyondFirstGap=$beyondFirstGap tick ${diff.tickIndex}: exact=${diff.exact} safeHold=${diff.safeHold}")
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
            "clock reads of other threads during the tick, per tick: " + perTick { it.otherThreadClockReads },
            "DateUtil.now reads, never recorded, per tick: " + perTick { it.dateUtilNowReads },
            "notes: " + diffs.flatMap { it.notes }.distinct().sorted().joinToString("; "),
        ).joinToString("\n") { it.trimEnd() }
    }

    private fun assertFindings(expected: Map<String, String>, beyondFirstGap: Boolean) {
        val actual = AimiReplayScenarios.all.associate { it.name to findings(it, beyondFirstGap) }
        for ((name, text) in actual) println("G1 FINDINGS '$name' beyondFirstGap=$beyondFirstGap\n$text")
        assertEquals(expected, actual)
    }

    /**
     * Gate G1 itself: the replay has the captures and nothing more.
     *
     * G1 does not pass yet. The texts below are the known gap list of step C1, per scenario, as
     * the rig measures it today. No tick replays, and every tick stops at the same first gap: the
     * tick reads the glucose table of the IOB calculator through its glucose calculator, no seam
     * records that read, so the replayed tick has no glucose data and leaves with "no GS".
     *
     * The numbers here must only go down. When a fix closes a gap this test fails, and the list
     * must then be brought up to date. Do not make the comparison weaker to keep it green.
     */
    @Test
    fun `gate G1 - the known gaps of a replay from the captures alone`() {
        assertFindings(G1_FINDINGS, beyondFirstGap = false)
    }

    /**
     * What lies behind the first gap. This is not gate G1: the glucose table is carried from the
     * recording to the replay beside the captures, and an unrecorded read does not stop the tick.
     *
     * The texts below are again the known gap list of step C1, and again the numbers must only go
     * down. Today the numbers of the result replay bit for bit in every tick of the three
     * scenarios, and the texts of the result do not.
     */
    @Test
    fun `behind the first gap - the known gaps when the glucose table is carried over`() {
        assertFindings(BEYOND_FIRST_GAP_FINDINGS, beyondFirstGap = true)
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

        const val SMB_NOTE =
            "microBolusAllowed: the capture says true in pump.pumpCanSmb, but config.values.apsUseSmb is false, so the adapter of version 1 would pass false"

        /** The lines that are the same for the three scenarios in a replay from the captures alone. */
        val G1_READ_LINES: String = """
            unrecorded preference keys:
            unrecorded reads of the tick: iobCobCalculator.ads.getBucketedDataTableCopy
            unrecorded reads of other threads:
            recorded reads the replay did not ask for: persistenceLayer.getTherapyEventDataFromTime, tddCalculator.averageTDD, tirCalculator.averageTIR
        """.trimIndent()

        const val G1_NOTES =
            "notes: cache reads differ from the record: first other entry is bolusCache in the record and effectiveProfileCache in the replay; " +
                "clock reads differ from the record: first other entry is AdvancedPredictionEngine.predictCurves in the record and AimiLoopTelemetry.enterPhase in the replay; " +
                SMB_NOTE

        val G1_FINDINGS: Map<String, String> = mapOf(
            "flat at target" to listOf(
                "ticks 6, exact 0, safe holds 0",
                "first difference: tick 0, field eventualBG",
                "number fields of the result that differ, per tick: 207 207 207 207 207 207",
                "text fields of the result that differ, per tick: 99 109 109 109 109 109",
                "preference writes that differ: aimi_pkpd_pace_migrated",
                "database writes and side effects that differ, per tick: 1 1 1 1 1 1",
                G1_READ_LINES,
                "clock reads, recorded minus replayed, per tick: 60 61 60 60 61 61",
                "clock reads past the end of the record, per tick: 0 0 0 0 0 0",
                "clock reads of other threads during the tick, per tick: 0 0 0 0 0 0",
                "DateUtil.now reads, never recorded, per tick: 6 6 6 6 6 6",
                G1_NOTES,
            ).joinToString("\n"),
            "steady rise" to listOf(
                "ticks 8, exact 0, safe holds 0",
                "first difference: tick 0, field eventualBG",
                "number fields of the result that differ, per tick: 208 208 208 208 208 208 208 208",
                "text fields of the result that differ, per tick: 112 143 146 145 155 154 154 154",
                "preference writes that differ: aimi_pkpd_pace_migrated, oa_aimi_last_prebolus_time_ms",
                "database writes and side effects that differ, per tick: 1 1 1 1 1 1 1 1",
                G1_READ_LINES,
                "clock reads, recorded minus replayed, per tick: 64 74 73 73 74 75 75 76",
                "clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0",
                "clock reads of other threads during the tick, per tick: 0 0 0 0 0 0 0 0",
                "DateUtil.now reads, never recorded, per tick: 6 6 6 6 6 6 6 6",
                G1_NOTES,
            ).joinToString("\n"),
            "fall toward low" to listOf(
                "ticks 6, exact 0, safe holds 0",
                "first difference: tick 0, field eventualBG",
                "number fields of the result that differ, per tick: 208 207 207 207 207 207",
                "text fields of the result that differ, per tick: 113 110 123 123 123 122",
                "preference writes that differ: aimi_pkpd_pace_migrated",
                "database writes and side effects that differ, per tick: 1 1 1 1 1 1",
                G1_READ_LINES,
                "clock reads, recorded minus replayed, per tick: 64 59 61 61 61 58",
                "clock reads past the end of the record, per tick: 0 0 0 0 0 0",
                "clock reads of other threads during the tick, per tick: 0 0 0 0 0 0",
                "DateUtil.now reads, never recorded, per tick: 6 6 6 6 6 6",
                G1_NOTES,
            ).joinToString("\n"),
        )

        /** The lines that are the same for the three scenarios behind the first gap. */
        val BEYOND_READ_LINES: String = """
            unrecorded preference keys:
            unrecorded reads of the tick: persistenceLayer.getTherapyEventDataFromTime
            unrecorded reads of other threads: persistenceLayer.getBgReadingsDataFromTime
            recorded reads the replay did not ask for:
        """.trimIndent()

        const val BEYOND_NOTES =
            "notes: clock reads differ from the record: first other entry is UnifiedReactivityLearner.exportToCSV in the record and " +
                "DetermineBasalaimiSMB2.runPostBasalEngineLearnersRtInstrumentationAndAuditorStage in the replay; " +
                SMB_NOTE

        val BEYOND_FIRST_GAP_FINDINGS: Map<String, String> = mapOf(
            "flat at target" to listOf(
                "ticks 6, exact 0, safe holds 0",
                "first difference: tick 0, field consoleLog[40]",
                "number fields of the result that differ, per tick: 0 0 0 0 0 0",
                "text fields of the result that differ, per tick: 2 30 30 30 30 30",
                "preference writes that differ:",
                "database writes and side effects that differ, per tick: 0 0 0 0 0 0",
                BEYOND_READ_LINES,
                "clock reads, recorded minus replayed, per tick: 0 1 0 0 0 0",
                "clock reads past the end of the record, per tick: 0 0 0 0 0 0",
                "clock reads of other threads during the tick, per tick: 2 2 2 2 2 2",
                "DateUtil.now reads, never recorded, per tick: 43 42 43 42 43 42",
                BEYOND_NOTES,
            ).joinToString("\n"),
            "steady rise" to listOf(
                "ticks 8, exact 0, safe holds 0",
                "first difference: tick 0, no field of the result, see the reads",
                "number fields of the result that differ, per tick: 0 0 0 0 0 0 0 0",
                "text fields of the result that differ, per tick: 0 29 29 29 29 29 30 30",
                "preference writes that differ:",
                "database writes and side effects that differ, per tick: 0 0 0 0 0 0 0 0",
                BEYOND_READ_LINES,
                "clock reads, recorded minus replayed, per tick: 0 1 0 0 0 0 0 1",
                "clock reads past the end of the record, per tick: 0 0 0 0 0 0 0 0",
                "clock reads of other threads during the tick, per tick: 2 3 3 3 3 3 3 3",
                "DateUtil.now reads, never recorded, per tick: 44 53 57 56 57 56 57 56",
                BEYOND_NOTES,
            ).joinToString("\n"),
            "fall toward low" to listOf(
                "ticks 6, exact 0, safe holds 0",
                "first difference: tick 0, no field of the result, see the reads",
                "number fields of the result that differ, per tick: 0 0 0 0 0 0",
                "text fields of the result that differ, per tick: 0 27 27 27 27 27",
                "preference writes that differ:",
                "database writes and side effects that differ, per tick: 0 0 0 0 0 0",
                BEYOND_READ_LINES,
                "clock reads, recorded minus replayed, per tick: 0 1 0 0 0 0",
                "clock reads past the end of the record, per tick: 0 0 0 0 0 0",
                "clock reads of other threads during the tick, per tick: 2 2 2 2 2 2",
                "DateUtil.now reads, never recorded, per tick: 44 42 43 42 43 43",
                BEYOND_NOTES,
            ).joinToString("\n"),
        )
    }
}
