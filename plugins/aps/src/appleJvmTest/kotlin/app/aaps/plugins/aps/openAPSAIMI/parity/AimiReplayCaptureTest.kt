package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.interfaces.aps.RT
import app.aaps.plugins.aimicontracts.AimiDecisionTrace
import app.aaps.plugins.aimicontracts.AimiSafetyReport
import app.aaps.plugins.aimicontracts.AimiTherapyCommand
import app.aaps.plugins.aimicontracts.AimiTickCapture
import app.aaps.plugins.aimicontracts.AimiTickResult
import app.aaps.plugins.aimitestkit.AimiTestSnapshots
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectWire
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A version 2 capture must come back from JSON as it went in, NaN and all.
 *
 * This test is here and not in `commonTest` because it needs `AimiTestSnapshots` from the test
 * kit to build the version 1 part, and only this source set has the test kit.
 *
 * `RT` holds `StringBuilder` fields, which are equal only to themselves. So a whole capture cannot
 * be compared with `assertEquals`: the test compares the JSON text of the two, and then the parts
 * that do have value equality.
 */
class AimiReplayCaptureTest {

    private val sum = 0.1 + 0.2
    private val negativeZero = -0.0

    private fun arguments(): AimiTickCapture {
        val state = AimiTestSnapshots.emptyState(generation = 4L)
        return AimiTickCapture(
            input = AimiTestSnapshots.emptyInput(tickId = 12L),
            state = state,
            models = AimiTestSnapshots.emptyModels(),
            expected = AimiTickResult(
                command = AimiTherapyCommand.Smb(insulinU = sum),
                nextState = state,
                trainingEvents = emptyList(),
                persistenceEvents = emptyList(),
                telemetry = AimiDecisionTrace(reasonCode = "TEST"),
                safety = AimiSafetyReport(holdReasonCode = null),
            ),
        )
    }

    private fun preferences(maxSmb: Double) = AimiPreferenceDump(
        booleans = mapOf("bool_key" to true),
        ints = mapOf("int_key" to 3),
        longs = mapOf("long_key" to 1_700_000_000_000L),
        doubles = mapOf("max_smb" to maxSmb, "nan_key" to Double.NaN, "zero_key" to negativeZero),
        strings = mapOf("string_key" to "text"),
        unset = setOf("unset_key"),
    )

    private fun capture() = AimiReplayCapture(
        sessionId = "session-a",
        tickIndex = 12,
        ticksSinceEngineCreated = 40,
        zoneId = "Europe/Paris",
        arguments = arguments(),
        preferencesBefore = preferences(maxSmb = 1.0),
        preferencesAfter = preferences(maxSmb = sum),
        clockReads = listOf(1_700_000_000_000L, 1_700_000_000_007L, 1_700_000_000_007L),
        reads = listOf(
            AimiRecordedRead(AIMI_SEAM_PERSISTENCE_LAYER, "getFutureCob", emptyList(), replayJsonElement(Double.serializer(), Double.NaN)),
            AimiRecordedRead(AIMI_SEAM_PERSISTENCE_LAYER, "getMostRecentCarbAmount", emptyList(), JsonNull),
            AimiRecordedRead(AIMI_SEAM_TIR_CALCULATOR, "calculateHour", listOf("65.0", "180.0"), JsonObject(mapOf("value" to JsonPrimitive(sum)))),
        ),
        effects = listOf(AimiRecordedEffect(target = "preferences", method = "put", arguments = listOf("max_smb", sum.toString()))),
        result = RT(
            runningDynamicIsf = true,
            timestamp = 1_700_000_000_123L,
            bg = 120.0,
            eventualBG = Double.NaN,
            units = 0.05,
            reason = StringBuilder("test reason"),
            duration = 30,
            rate = negativeZero,
            variable_sens = sum,
            consoleLog = mutableListOf("line one", "line two"),
        ),
    )

    @Test
    fun aCaptureComesBackFromJsonUnchanged() {
        val capture = capture()
        val text = capture.encodeToString()
        val back = AimiReplayCapture.decodeFromString(text)

        assertEquals(text, back.encodeToString())

        assertEquals(2, back.schemaVersion)
        assertEquals("session-a", back.sessionId)
        assertEquals(12, back.tickIndex)
        assertEquals(40, back.ticksSinceEngineCreated)
        assertEquals("Europe/Paris", back.zoneId)
        assertEquals(capture.clockReads, back.clockReads)
        assertEquals(capture.reads, back.reads)
        assertEquals(capture.effects, back.effects)
    }

    @Test
    fun theSchemaVersionIsWrittenToTheFile() {
        val root = aimiReplayJson.parseToJsonElement(capture().encodeToString()).jsonObject
        assertEquals("2", root.getValue("schemaVersion").jsonPrimitive.content)
        assertEquals(AIMI_REPLAY_SCHEMA_VERSION, 2)
    }

    @Test
    fun doublesKeepTheirBitsInEveryPart() {
        val back = AimiReplayCapture.decodeFromString(capture().encodeToString())

        val result = back.result
        assertEquals(Double.NaN.toRawBits(), result.eventualBG!!.toRawBits())
        assertEquals(negativeZero.toRawBits(), result.rate!!.toRawBits())
        assertEquals(sum.toRawBits(), result.variable_sens!!.toRawBits())
        assertEquals(1_700_000_000_123L, result.timestamp)
        assertEquals("test reason", result.reason.toString())
        assertEquals(listOf("line one", "line two"), result.consoleLog?.toList())

        val doubles = back.preferencesAfter.doubles
        assertEquals(sum.toRawBits(), doubles.getValue("max_smb").toRawBits())
        assertEquals(Double.NaN.toRawBits(), doubles.getValue("nan_key").toRawBits())
        assertEquals(negativeZero.toRawBits(), doubles.getValue("zero_key").toRawBits())
        assertEquals(1.0.toRawBits(), back.preferencesBefore.doubles.getValue("max_smb").toRawBits())
        assertEquals(setOf("unset_key"), back.preferencesBefore.unset)

        val command = back.arguments.expected.command
        assertTrue(command is AimiTherapyCommand.Smb)
        assertEquals(sum.toRawBits(), (command as AimiTherapyCommand.Smb).insulinU.toRawBits())

        assertTrue(aimiReplayJson.decodeFromJsonElement(Double.serializer(), back.reads[0].result).isNaN())
        val recordedSum = back.reads[2].result.jsonObject.getValue("value")
        assertEquals(sum.toRawBits(), aimiReplayJson.decodeFromJsonElement(Double.serializer(), recordedSum).toRawBits())
    }

    @Test
    fun aFileFromBeforeTheNewFieldsStillDecodes() {
        val root = aimiReplayJson.parseToJsonElement(capture().encodeToString()).jsonObject
        assertTrue(root.containsKey("dateUtilReads") && root.containsKey("fullArguments"))
        val oldFile = JsonObject(root - "dateUtilReads" - "fullArguments").toString()

        val back = AimiReplayCapture.decodeFromString(oldFile)

        assertEquals(emptyList(), back.dateUtilReads)
        assertNull(back.fullArguments)
        assertEquals(12, back.tickIndex)
    }

    @Test
    fun theEffectsOfTheTickComeBackInOrder() {
        val effects = listOf(
            AimiTickEffectWire(kind = 1, version = 1, body = JsonObject(mapOf("stream" to JsonPrimitive("ReportHealth"), "payload" to JsonObject(mapOf("n" to JsonPrimitive(2)))))),
            AimiTickEffectWire(kind = 3, version = 1, body = JsonObject(mapOf("id" to JsonPrimitive("AIMI_SAFE_HOLD")))),
        )

        val back = AimiReplayCapture.decodeFromString(capture().copy(tickEffects = effects).encodeToString())

        assertEquals(effects, back.tickEffects)
    }

    @Test
    fun aFileFromBeforeTheEffectsOfTheTickStillDecodes() {
        val root = aimiReplayJson.parseToJsonElement(capture().encodeToString()).jsonObject
        assertTrue(root.containsKey("tickEffects"))
        val oldFile = JsonObject(root - "tickEffects").toString()

        val back = AimiReplayCapture.decodeFromString(oldFile)

        assertEquals(emptyList(), back.tickEffects)
        assertEquals(AIMI_REPLAY_SCHEMA_VERSION, back.schemaVersion)
    }

    @Test
    fun theDateUtilValuesComeBackInOrder() {
        val capture = capture().copy(dateUtilReads = listOf(1_700_000_000_003L, 1_700_000_000_001L, 1_700_000_000_003L))

        val back = AimiReplayCapture.decodeFromString(capture.encodeToString())

        assertEquals(listOf(1_700_000_000_003L, 1_700_000_000_001L, 1_700_000_000_003L), back.dateUtilReads)
    }

    @Test
    fun theVersionOnePartIsKeptWhole() {
        val capture = capture()
        val back = AimiReplayCapture.decodeFromString(capture.encodeToString())
        assertEquals(capture.arguments, back.arguments)
    }
}
