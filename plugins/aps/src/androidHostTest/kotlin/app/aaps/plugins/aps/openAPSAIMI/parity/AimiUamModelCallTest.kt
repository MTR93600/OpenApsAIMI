package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.plugins.aps.openAPSAIMI.AimiUamHandler
import app.aaps.plugins.aps.openAPSAIMI.AimiUamInference
import app.aaps.plugins.aps.openAPSAIMI.uam.UamPureModel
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
 * The UAM model is a call of the tick, not an input value: the tick works out the features and then
 * asks. These tests hold that a capture holds each call (`AimiReplayCapture.uamCalls`), that a replay
 * gives the recorded answers back, and that a replay which asks another question is not exact.
 *
 * A scenario runs the UAM model the app ships, as a pure function. Some tests here give the rig a
 * stand-in in its place: a model whose answers are easy to tell from the real ones.
 *
 * No test here is a dose lock: nothing is judged.
 *
 * Robolectric is needed because the full tick loads classes that touch Android storage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AimiUamModelCallTest {

    /** The scenario of the tests with a stand-in model: a rise with no declared meal. */
    private val scenario: AimiReplayScenario = AimiReplayScenarios.undeclaredFastRise

    private fun diffs(session: AimiRigSession, replayed: List<AimiReplayedTick>): List<AimiTickDiff> =
        session.captures.indices.map { AimiReplayDiff.compare(session.captures[it], replayed[it], session.sideEffects[it]) }

    private fun replay(captures: List<AimiReplayCapture>, session: AimiRigSession): List<AimiReplayedTick> =
        AimiReplayRig.replay(captures = captures, recordedClockCallers = session.clockCallers, unwritableFiles = scenario.unwritableFiles)

    private fun inexactTicks(diffs: List<AimiTickDiff>): List<String> = diffs.filterNot { it.exact }.map { diff ->
        "tick ${diff.tickIndex}: " + (diff.resultDifferences + diff.textDifferences + diff.tickEffectDifferences + diff.uamCallDifferences).take(3).joinToString { it.take(160) }
    }

    private fun callsOf(session: AimiRigSession): List<List<AimiRecordedUamCall>> =
        session.captures.map { capture -> checkNotNull(capture.uamCalls) { "tick ${capture.tickIndex} holds no record of its calls to the UAM model" } }

    /**
     * A scenario runs the shipped model, as the app does. Every capture holds, for each call of its
     * tick, the dose the pure model gives for the recorded features. The answers are written to
     * `build/reports/aimi-dose-lock/uam-answers.txt` of the module.
     */
    @Test
    fun `with the shipped model every capture holds the answer of the model for the features of its call`() {
        val lines = mutableListOf<String>()
        var callCount = 0
        var aboveZero = 0
        for (lockScenario in AimiReplayScenarios.all) {
            val session = AimiReplayRig.record(lockScenario)
            val calls = callsOf(session)
            for ((tick, ofTick) in calls.withIndex()) {
                for (call in ofTick) {
                    val (inputs, _) = AimiUamInference.sanitizeWithCount(call.features.toFloatArray())
                    val expected = AimiUamInference.doseFromRaw(UamPureModel.predict(inputs))
                    assertEquals("'${lockScenario.name}', tick $tick: the answer of the shipped model", expected, call.output)
                    assertEquals("'${lockScenario.name}', tick $tick: the number of features", UAM_FEATURE_COUNT, call.features.size)
                    if (call.withReason) assertTrue("'${lockScenario.name}', tick $tick: the model wrote no line", call.reasonText.isNotEmpty())
                    callCount += 1
                    if (call.output > 0f) aboveZero += 1
                }
            }
            lines += "'${lockScenario.name}' answers per tick: " + calls.joinToString(" | ") { ofTick -> ofTick.joinToString(" ") { it.output.toString() } }
        }
        val file = File("build/reports/aimi-dose-lock/uam-answers.txt")
        file.parentFile.mkdirs()
        file.writeText(lines.joinToString("\n"))
        assertTrue("the tick of no scenario called the model", callCount > 0)
        assertTrue("the shipped model proposed insulin in no call", aboveZero > 0)
    }

    /**
     * With a stand-in model the captures hold its answers, the replay runs no model and is exact,
     * and the model reaches the result: the session differs from the session with the shipped model.
     * (`AimiG1ReplayTest` holds the exact replay for the shipped model, on every scenario.)
     */
    @Test
    fun `a session with a model replays exactly from the recorded calls`() {
        val withModel = AimiReplayRig.record(scenario, uamStandIn = RigUamStandIn)
        val withShippedModel = AimiReplayRig.record(scenario)
        val calls = callsOf(withModel)

        assertTrue("the stand-in proposed insulin in no tick", calls.flatten().any { it.output > 0f })
        assertTrue("the stand-in wrote its line in no call", calls.flatten().any { it.reasonText == RigUamStandIn.LINE })
        assertEquals("the tick asks the same questions with both models, in the first tick", callsOf(withShippedModel).first().map { it.features }, calls.first().map { it.features })
        assertNotEquals("the model changed no result", withShippedModel.results, withModel.results)
        assertEquals(emptyList<String>(), inexactTicks(diffs(withModel, replay(withModel.captures, withModel))))
    }

    /** A capture whose recorded answer is another one gives another result: the replay really takes the answer from the capture. */
    @Test
    fun `a changed recorded answer changes the replayed result`() {
        val session = AimiReplayRig.record(scenario, uamStandIn = RigUamStandIn)
        val tick = callsOf(session).indexOfFirst { ofTick -> ofTick.any { it.output > 0f } }
        val changed = session.captures.mapIndexed { index, capture ->
            if (index == tick) capture.copy(uamCalls = capture.uamCalls?.map { it.copy(output = 0f) }) else capture
        }

        val diff = diffs(session, replay(changed, session))[tick]

        assertFalse("the replay did not see the changed answer", diff.exact)
        assertEquals("the features are still the recorded ones", emptyList<String>(), diff.uamCallDifferences)
        assertTrue("no field of the result changed", (diff.resultDifferences + diff.textDifferences).isNotEmpty())
    }

    /** A replayed tick that asks with other features than the recorded ones is reported, also when its result is the same. */
    @Test
    fun `changed recorded features are a difference of the replay`() {
        val session = AimiReplayRig.record(scenario, uamStandIn = RigUamStandIn)
        val changed = session.captures.mapIndexed { index, capture ->
            if (index == 0) capture.copy(uamCalls = capture.uamCalls?.map { it.copy(features = it.features.mapIndexed { at, value -> if (at == BG_FEATURE) value + 1f else value }) }) else capture
        }

        val diff = diffs(session, replay(changed, session)).first()

        assertFalse(diff.exact)
        assertTrue("the difference does not name the feature: ${diff.uamCallDifferences}", diff.uamCallDifferences.all { it.contains("feature $BG_FEATURE:") })
        assertEquals("only the question differs, the answers are the recorded ones", emptyList<String>(), diff.resultDifferences + diff.textDifferences)
    }

    /**
     * A capture written before the calls were recorded replays with the shipped model as a pure
     * function, with a note. It is exact for a session that ran the shipped model: the replay asks
     * the same model again and gets the same answers and the same lines.
     */
    @Test
    fun `a capture with no record of the calls replays with the shipped model`() {
        val session = AimiReplayRig.record(scenario)
        assertTrue("the shipped model proposed insulin in no tick", callsOf(session).flatten().any { it.output > 0f })
        val old = session.captures.map { it.copy(uamCalls = null) }

        val found = diffs(session, replay(old, session))

        assertEquals(emptyList<String>(), inexactTicks(found))
        assertTrue(found.all { diff -> diff.notes.any { it.startsWith("uamCalls:") } })
    }

    /**
     * A capture of a phone that had no UAM model file, written before the calls were recorded: it
     * holds no calls, and its arguments say `uamModelPresent` false. The tick of that phone got 0
     * for every call. The replay answers 0 too and is exact, with a note. The same captures without
     * that mark (true, or no value) replay with the shipped model as before, and are then not exact
     * for this session, because the shipped model asks for insulin in it.
     */
    @Test
    fun `a capture that says the phone had no model replays with the answer 0`() {
        val session = AimiReplayRig.record(scenario, uamStandIn = NoUamModelPredictor)
        assertNotEquals("the shipped model changes no result of this scenario", AimiReplayRig.record(scenario).results, session.results)
        fun oldCaptures(modelPresent: Boolean?): List<AimiReplayCapture> = session.captures.map { capture ->
            capture.copy(uamCalls = null, fullArguments = checkNotNull(capture.fullArguments).copy(uamModelPresent = modelPresent))
        }

        val found = diffs(session, replay(oldCaptures(modelPresent = false), session))

        assertEquals(emptyList<String>(), inexactTicks(found))
        assertTrue(found.all { diff -> diff.notes.any { it.startsWith("uamCalls:") && it.contains("no UAM model") } })
        for (modelPresent in listOf(true, null)) {
            val withShippedModel = diffs(session, replay(oldCaptures(modelPresent), session))
            assertTrue("uamModelPresent=$modelPresent: the replay did not run the shipped model", inexactTicks(withShippedModel).isNotEmpty())
            assertTrue(withShippedModel.all { diff -> diff.notes.any { it.startsWith("uamCalls:") && it.contains("shipped UAM model") } })
        }
    }

    /**
     * Test stand-in for the UAM model, not a trained model: 0.1 U for each mg/dL of rise over 5 minutes
     * (feature [DELTA_FEATURE]), from 0 up to 1 U. It adds one line to the text of the tick.
     */
    private object RigUamStandIn : AimiUamHandler.AimiUamPredictor {

        const val LINE = "UAM stand-in of the rig\n"

        override fun predict(features: FloatArray, reason: StringBuilder?, rh: TextResolver): Float {
            reason?.append(LINE)
            return (0.1f * features[DELTA_FEATURE]).coerceIn(0f, 1f)
        }
    }

    private companion object {

        /** The number of features of `calculateSMBFromUamModel`. */
        const val UAM_FEATURE_COUNT = 18

        /** The positions of the glucose value and of the delta in the features of `calculateSMBFromUamModel`. */
        const val BG_FEATURE = 2
        const val DELTA_FEATURE = 5
    }
}
