package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.plugins.aps.openAPSAIMI.AimiGlucoseInput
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
    fun `a glucose input with no rows is not a failure and takes the no GS path`() {
        val capture = firstCapture()
        val arguments = checkNotNull(capture.fullArguments)
        val empty = capture.copy(fullArguments = arguments.copy(glucose = AimiGlucoseInput.of(emptyList()).toReplayDto()))

        val reason = text(replayThroughText(empty), "reason")

        assertFalse(reason, reason.startsWith("AIMI safe"))
        assertTrue(reason, reason.contains("no GS"))
    }
}
