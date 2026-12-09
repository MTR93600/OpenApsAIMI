package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.plugins.aps.openAPSAIMI.AimiTickWorkingState
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The effects of a tick: the list in the working state, the form that crosses the border, the check, and the applier. */
class AimiTickEffectApplierTest {

    private val payload: JsonObject = buildJsonObject { put("t", 1_700_000_000_000L); put("u", 0.35) }

    /** One effect of every kind, in an order that is not the order of application. */
    private val oneOfEach: List<AimiTickEffect.Output> = listOf(
        AimiTickEffect.Record("ReportBolusIntent", payload),
        AimiTickEffect.DbCommand("deleteModeNotesOnStop", listOf("lunch")),
        AimiTickEffect.Notify("AIMI_SAFE_HOLD", listOf("3")),
        AimiTickEffect.SettingsOverlay("OApsAIMIMaxSMB", JsonPrimitive(1.5)),
        AimiTickEffect.Publish("status", payload),
        AimiTickEffect.Ack("advisor-7"),
        AimiTickEffect.Dismiss("AIMI_SAFE_HOLD"),
        AimiTickEffect.Request("tpoLlmConfirm", payload),
        AimiTickEffect.SettingsOverlay("OApsAIMIMaxSMB", JsonNull),
    )

    /** Notes each applied effect by its class name. Throws for the names in [failing]. */
    private class NotingHandlers(val failing: Set<String> = emptySet()) : AimiTickEffectHandlers {

        val applied = mutableListOf<String>()

        private fun note(effect: AimiTickEffect.Output) {
            val name = effect::class.simpleName.orEmpty()
            if (name in failing) throw IllegalStateException("$name is down")
            applied += name
        }

        override fun ack(effect: AimiTickEffect.Ack) = note(effect)
        override fun settingsOverlay(effect: AimiTickEffect.SettingsOverlay) = note(effect)
        override fun dbCommand(effect: AimiTickEffect.DbCommand) = note(effect)
        override fun notify(effect: AimiTickEffect.Notify) = note(effect)
        override fun dismiss(effect: AimiTickEffect.Dismiss) = note(effect)
        override fun record(effect: AimiTickEffect.Record) = note(effect)
        override fun request(effect: AimiTickEffect.Request) = note(effect)
        override fun publish(effect: AimiTickEffect.Publish) = note(effect)
    }

    @Test
    fun aNewWorkingStateHasNoEffectAndKeepsTheOrderOfWhatIsAdded() {
        val first = AimiTickWorkingState()
        assertTrue(first.effects.isEmpty())

        first.effects += oneOfEach

        assertEquals(oneOfEach, first.effects.toList())
        // The next tick gets a new working state: nothing of the tick before is in its list.
        assertTrue(AimiTickWorkingState().effects.isEmpty())
    }

    @Test
    fun eachKindHasItsOwnNumberAndVersionOne() {
        val numbers = oneOfEach.distinctBy { it::class }.associate { it::class.simpleName.orEmpty() to it.kind }

        assertEquals(
            mapOf(
                "Record" to 1, "Notify" to 2, "Dismiss" to 3, "DbCommand" to 4,
                "Ack" to 5, "SettingsOverlay" to 6, "Request" to 7, "Publish" to 8,
            ),
            numbers.toList().sortedBy { it.second }.toMap(),
        )
        assertTrue(oneOfEach.all { it.version == 1 })
    }

    @Test
    fun everyKindComesBackFromItsWireForm() {
        val check = aimiCheckTickEffects(oneOfEach.map { it.toWire() })

        assertEquals(oneOfEach, assertIs<AimiTickEffectsCheck.Accepted>(check).effects)
    }

    @Test
    fun anEmptyListIsAccepted() {
        assertTrue(assertIs<AimiTickEffectsCheck.Accepted>(aimiCheckTickEffects(emptyList())).effects.isEmpty())
    }

    @Test
    fun oneUnknownKindRefusesTheWholeList() {
        val wire = oneOfEach.map { it.toWire() } + AimiTickEffectWire(kind = 99, version = 1, body = JsonObject(emptyMap()))

        val refused = assertIs<AimiTickEffectsCheck.Refused>(aimiCheckTickEffects(wire))

        assertTrue(refused.reason.contains("kind 99 version 1"), refused.reason)
    }

    @Test
    fun oneUnknownVersionRefusesTheWholeList() {
        val wire = oneOfEach.map { it.toWire() }.toMutableList()
        wire[0] = wire[0].copy(version = 2)

        val refused = assertIs<AimiTickEffectsCheck.Refused>(aimiCheckTickEffects(wire))

        assertTrue(refused.reason.contains("effect 0 of 9: kind 1 version 2"), refused.reason)
    }

    @Test
    fun aKnownKindWithAMissingFieldRefusesTheWholeList() {
        val wire = listOf(AimiTickEffectWire(kind = AimiTickEffect.KIND_RECORD, version = 1, body = buildJsonObject { put("stream", "ReportHealth") }))

        assertIs<AimiTickEffectsCheck.Refused>(aimiCheckTickEffects(wire))
    }

    @Test
    fun theDoseKindsAreNoOutputKinds() {
        // The dose is the decision of the tick. `SetTbr` and `Smb` have no kind number and cannot be put in the list.
        val dose: List<AimiTickEffect> = listOf(AimiTickEffect.Smb(1.0, "x"), AimiTickEffect.SetTbr(1.0, 30, false, false, 1.0))

        assertTrue(dose.none { it is AimiTickEffect.Output })
    }

    @Test
    fun theCommitSetIsAppliedFirstAndInItsOrderThenTheRestInTheOrderOfTheList() {
        val handlers = NotingHandlers()
        val applier = AimiTickEffectApplier(handlers) { effect, failure -> throw AssertionError("$effect failed", failure) }

        applier.applyBeforeResult(oneOfEach)
        assertEquals(listOf("Ack", "SettingsOverlay", "SettingsOverlay", "DbCommand"), handlers.applied)

        handlers.applied.clear()
        applier.applyAfterResult(oneOfEach)
        assertEquals(listOf("Record", "Notify", "Publish", "Dismiss", "Request"), handlers.applied)
    }

    @Test
    fun theStateOfALearnerIsWrittenBeforeTheResultAndNotASecondTimeAfterIt() {
        val written = mutableListOf<String>()
        val handlers = object : AimiTickEffectHandlers {
            override fun record(effect: AimiTickEffect.Record) {
                written += effect.stream
            }
        }
        val applier = AimiTickEffectApplier(handlers) { effect, failure -> throw AssertionError("$effect failed", failure) }
        val effects = AimiTickRecords.STATE_STREAMS.sorted().flatMap { stream -> listOf(AimiTickEffect.Record("x", payload), AimiTickEffect.Record(stream, payload)) }

        applier.applyBeforeResult(effects)
        assertEquals(AimiTickRecords.STATE_STREAMS.sorted(), written)

        written.clear()
        applier.applyAfterResult(effects)
        assertEquals(AimiTickRecords.STATE_STREAMS.map { "x" }, written)
    }

    @Test
    fun anEffectThatFailsDoesNotStopTheOthers() {
        val handlers = NotingHandlers(failing = setOf("Ack", "Notify"))
        val failed = mutableListOf<String>()
        val applier = AimiTickEffectApplier(handlers) { effect, failure -> failed += "${effect::class.simpleName}: ${failure.message}" }

        applier.applyBeforeResult(oneOfEach)
        applier.applyAfterResult(oneOfEach)

        assertEquals(listOf("SettingsOverlay", "SettingsOverlay", "DbCommand", "Record", "Publish", "Dismiss", "Request"), handlers.applied)
        assertEquals(listOf("Ack: Ack is down", "Notify: Notify is down"), failed)
    }

    @Test
    fun aKindWithNoHandlerIsReportedAndNotDroppedWithoutAWord() {
        val failed = mutableListOf<String>()
        val applier = AimiTickEffectApplier(object : AimiTickEffectHandlers {}) { effect, _ -> failed += effect::class.simpleName.orEmpty() }

        applier.applyBeforeResult(oneOfEach)
        applier.applyAfterResult(oneOfEach)

        assertEquals(oneOfEach.size, failed.size)
    }

    @Test
    fun aCancelledCoroutineIsNotAFailedEffect() {
        val handlers = object : AimiTickEffectHandlers {
            override fun record(effect: AimiTickEffect.Record): Unit = throw CancellationException("stop")
        }
        val applier = AimiTickEffectApplier(handlers) { _, _ -> throw AssertionError("a cancel must not be reported as a failure") }

        assertFailsWith<CancellationException> { applier.applyAfterResult(listOf(AimiTickEffect.Record("x", payload))) }
    }
}
