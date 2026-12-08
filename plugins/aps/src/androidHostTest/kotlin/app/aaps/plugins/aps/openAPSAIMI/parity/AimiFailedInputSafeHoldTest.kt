package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.plugins.aps.openAPSAIMI.AimiGlucoseInput
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorInput
import app.aaps.plugins.aps.openAPSAIMI.learning.AimiReactivityInput
import app.aaps.plugins.aps.openAPSAIMI.physio.AimiPhysioInput
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectWire
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * An input the shell could not prepare must end in the safe hold of the tick, not in a loop run
 * with no result and not in a normal dose.
 *
 * The first tick of a recorded scenario is run again on a fresh engine, once as recorded and once
 * with an input marked as failed. The capture goes through JSON text first, so a recorded failed
 * tick is shown to replay as a failed tick.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AimiFailedInputSafeHoldTest {

    private fun firstCapture(): AimiReplayCapture = AimiReplayRig.record(AimiReplayScenarios.steadyRise).captures.first()

    private fun replayThroughText(capture: AimiReplayCapture): JsonObject =
        AimiReplayRig.replay(listOf(AimiReplayCapture.decodeFromString(capture.encodeToString()))).single().result as JsonObject

    private fun text(result: JsonObject, field: String): String = (result[field] as JsonPrimitive).content

    private fun lines(result: JsonObject, field: String): String =
        (result[field] as? JsonArray)?.joinToString("\n") { (it as JsonPrimitive).content }.orEmpty()

    private fun absent(element: JsonElement?): Boolean = element == null || element is JsonNull

    private fun assertSafeHold(result: JsonObject, cause: String) {
        val reason = text(result, "reason")
        assertTrue(reason, reason.startsWith("AIMI safe hold"))
        assertTrue(reason, reason.contains("AimiTickInputFailedException"))
        // No SMB in a safe hold.
        assertTrue("units=${result["units"]}", absent(result["units"]))
        val errors = lines(result, "consoleError")
        assertTrue(errors, errors.contains(cause))
    }

    @Test
    fun `the tick as recorded is no safe hold`() {
        val result = replayThroughText(firstCapture())

        assertFalse(text(result, "reason"), text(result, "reason").startsWith("AIMI safe"))
    }

    @Test
    fun `a failed physiology input ends in the safe hold of the tick`() {
        val capture = firstCapture()
        val arguments = checkNotNull(capture.fullArguments)
        val cause = "physiology input: IllegalStateException: store down"
        val failed = capture.copy(fullArguments = arguments.copy(physio = AimiPhysioInput.failed(cause).toReplayDto()))

        val result = replayThroughText(failed)

        assertSafeHold(result, cause)
        // The same failed capture gives the same safe hold again.
        assertEquals(result, replayThroughText(failed))
    }

    @Test
    fun `a tick that ends in the safe hold still gives its abort count to the report journal`() {
        val capture = firstCapture()
        val arguments = checkNotNull(capture.fullArguments)
        val failed = capture.copy(fullArguments = arguments.copy(physio = AimiPhysioInput.failed("physiology input: IllegalStateException: store down").toReplayDto()))

        val replayed = AimiReplayRig.replay(listOf(AimiReplayCapture.decodeFromString(failed.encodeToString()))).single()

        // The count is a record of the failed tick. The rig, as the shell, gave it to the journal after the tick.
        val healthLines = replayed.sideEffects.filter { it.startsWith("ReportJournal.AIMI_Report_health_v1.jsonl") }
        assertTrue(healthLines.toString(), healthLines.any { it.contains("\"kind\":\"TICK_ABORTED\",\"n\":1") })
    }

    /**
     * The safe hold notifications are effects of the tick, and the shell shows them: the notice
     * from the third hold in a row, the alarm one time at the sixth, and both are taken away by the
     * first normal tick. The count of holds stays in the engine.
     */
    @Test
    fun `safe holds in a row give the notice then the alarm and a normal tick takes both away`() {
        val session = AimiReplayRig.record(AimiReplayScenarios.safeHoldsThenNormalTick, recording = false)

        val held = session.results.map { text(it as JsonObject, "reason").startsWith("AIMI safe hold") }
        assertEquals(listOf(false, true, true, true, true, true, true, false), held)
        val notice = listOf("NotificationManager.post AIMI_SAFE_HOLD")
        assertEquals(
            listOf(
                emptyList(), emptyList(), emptyList(),
                notice, notice, notice,
                listOf("NotificationManager.post AIMI_SAFE_HOLD_ALARM"),
                listOf("NotificationManager.dismiss AIMI_SAFE_HOLD", "NotificationManager.dismiss AIMI_SAFE_HOLD_ALARM"),
            ),
            session.notifications.map { it.ofTick },
        )
    }

    @Test
    fun `a failed reactivity input ends in the safe hold of the tick`() {
        val capture = firstCapture()
        val arguments = checkNotNull(capture.fullArguments)
        val cause = "reactivity input: IllegalStateException: learner down"
        val failed = capture.copy(fullArguments = arguments.copy(reactivity = AimiReactivityInput.failed(cause)))

        assertSafeHold(replayThroughText(failed), cause)
    }

    @Test
    fun `a failed glucose input ends in the safe hold of the tick`() {
        val capture = firstCapture()
        val arguments = checkNotNull(capture.fullArguments)
        val cause = "glucose input: IllegalStateException: table down"
        val failed = capture.copy(fullArguments = arguments.copy(glucose = AimiGlucoseInput.failed(cause).toReplayDto()))

        val result = replayThroughText(failed)

        assertSafeHold(result, cause)
        // The same failed capture gives the same safe hold again.
        assertEquals(result, replayThroughText(failed))
    }

    @Test
    fun `a failed meal advisor input ends in the safe hold of the tick`() {
        val capture = firstCapture()
        val arguments = checkNotNull(capture.fullArguments)
        val cause = "meal advisor input: IllegalStateException: preferences down"
        val failed = capture.copy(fullArguments = arguments.copy(mealAdvisor = AimiMealAdvisorInput.failed(cause)))

        val result = replayThroughText(failed)

        assertSafeHold(result, cause)
        // The same failed capture gives the same safe hold again.
        assertEquals(result, replayThroughText(failed))
    }

    @Test
    fun `an effect of an unknown kind refuses the output of the tick and ends in the safe hold`() {
        val capture = AimiReplayCapture.decodeFromString(firstCapture().encodeToString())
        val unknown = AimiTickEffectWire(kind = 99, version = 1, body = JsonObject(emptyMap()))

        val result = AimiReplayRig.replay(listOf(capture), tamperOutput = { _, output -> output + unknown }).single().result as JsonObject

        val reason = text(result, "reason")
        assertTrue(reason, reason.startsWith("AIMI safe hold"))
        assertTrue(reason, reason.contains("AimiTickOutputRefusedException"))
        // No SMB in a safe hold.
        assertTrue("units=${result["units"]}", absent(result["units"]))
    }

    @Test
    fun `an effect of an unknown version refuses the output of the tick and ends in the safe hold`() {
        val capture = AimiReplayCapture.decodeFromString(firstCapture().encodeToString())
        val newer = AimiTickEffectWire(kind = 1, version = 2, body = JsonObject(emptyMap()))

        val result = AimiReplayRig.replay(listOf(capture), tamperOutput = { _, output -> output + newer }).single().result as JsonObject

        assertTrue(text(result, "reason"), text(result, "reason").startsWith("AIMI safe hold"))
    }

    @Test
    fun `a glucose input with no rows is not a failure and takes the no GS path`() {
        val capture = firstCapture()
        val arguments = checkNotNull(capture.fullArguments)
        val empty = capture.copy(fullArguments = arguments.copy(glucose = AimiGlucoseInput.of(emptyList()).toReplayDto()))

        val reason = text(replayThroughText(empty), "reason")

        assertFalse(reason, reason.startsWith("AIMI safe"))
        assertTrue(reason, reason.contains("no GS"))
    }
}
