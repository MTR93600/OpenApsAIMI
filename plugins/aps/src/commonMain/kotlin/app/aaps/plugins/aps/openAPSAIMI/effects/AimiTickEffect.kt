package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.interfaces.aps.RT
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.orchestration.AimiTickContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What the common core gives back beside its result.
 *
 * There are two families:
 * - [SetTbr] and [Smb] describe the dose. The dose is the decision of the tick (the `RT` it
 *   returns), so these two are never in the list of effects of a tick. They are only written into
 *   the decision trace, see `AimiEffectProbe`.
 * - every [Output] is something the tick wants done outside itself: a line for a journal, a
 *   notification, a database command. The tick does none of it. It adds the effect to the list of
 *   its working state (`AimiTickWorkingState.effects`), and the shell applies the list after the
 *   tick, see [AimiTickEffectApplier].
 *
 * Design: `docs/aimi-ml-plugin/plan-coeur-rust-et-montre.md`, section 12 decies.
 */
internal sealed class AimiTickEffect {
    abstract fun encode(): String

    data class SetTbr(
        val rateUph: Double,
        val durationMin: Int,
        val overrideSafetyLimits: Boolean,
        val forceExact: Boolean,
        val adaptiveMultiplier: Double,
    ) : AimiTickEffect() {
        override fun encode(): String =
            "EFFECT SetTbr rate=${aimiFmt2(rateUph)} dur=$durationMin " +
                "override=$overrideSafetyLimits forceExact=$forceExact adaptive=${aimiFmt2(adaptiveMultiplier)}"
    }

    data class Smb(
        val units: Double,
        val owner: String,
    ) : AimiTickEffect() {
        override fun encode(): String = "EFFECT Smb units=${aimiFmt2(units)} owner=$owner"
    }

    /**
     * An effect of the list a tick gives back. Each kind has a number and a version, so that the
     * same list can later come from the Rust core: see [toWire] and [aimiCheckTickEffects].
     *
     * When the content of a kind changes, its version goes up. A shell that does not know the new
     * version refuses the whole output of the tick.
     */
    sealed class Output : AimiTickEffect() {

        /** The number of this kind of effect, one of the `KIND_` constants of [AimiTickEffect]. */
        abstract val kind: Int

        /** The version of the content of this kind. */
        abstract val version: Int

        /** The content of this effect, without its kind and its version. */
        protected abstract fun body(): JsonObject

        /** This effect in the form that crosses the border of the core. */
        fun toWire(): AimiTickEffectWire = AimiTickEffectWire(kind, version, body())

        override fun encode(): String = "EFFECT ${this::class.simpleName} ${body()}"
    }

    /**
     * One line for a journal nothing in the dose reads back, or the state of a learner for its state
     * file (`AimiTickRecords.STATE_STREAMS`). The shell writes it. The learner has already changed
     * its state in memory: the file is only read again when the app starts again.
     *
     * @property stream which journal, and which kind of line in it, or which state file.
     * @property payload the values of the line, or the new content of the state file.
     */
    data class Record(val stream: String, val payload: JsonObject) : Output() {

        override val kind: Int get() = KIND_RECORD
        override val version: Int get() = 1
        override fun body(): JsonObject = buildJsonObject { put(FIELD_STREAM, stream); put(FIELD_PAYLOAD, payload) }
    }

    /** Show the notification [id] to the user. [args] fill its text. */
    data class Notify(val id: String, val args: List<String>) : Output() {

        override val kind: Int get() = KIND_NOTIFY
        override val version: Int get() = 1
        override fun body(): JsonObject = buildJsonObject { put(FIELD_ID, id); put(FIELD_ARGS, textArray(args)) }
    }

    /** Take the notification [id] away. */
    data class Dismiss(val id: String) : Output() {

        override val kind: Int get() = KIND_DISMISS
        override val version: Int get() = 1
        override fun body(): JsonObject = buildJsonObject { put(FIELD_ID, id) }
    }

    /** A write to the database, by the name of the [command] and its [args]. The next tick must see it. */
    data class DbCommand(val command: String, val args: List<String>) : Output() {

        override val kind: Int get() = KIND_DB_COMMAND
        override val version: Int get() = 1
        override fun body(): JsonObject = buildJsonObject { put(FIELD_COMMAND, command); put(FIELD_ARGS, textArray(args)) }
    }

    /** The tick has handled the command of the user with this [id]. The shell clears the command only when it still has this id. */
    data class Ack(val id: String) : Output() {

        override val kind: Int get() = KIND_ACK
        override val version: Int get() = 1
        override fun body(): JsonObject = buildJsonObject { put(FIELD_ID, id) }
    }

    /** A value the tick lays over the setting [key] of the user. JSON `null` takes the value away again. */
    data class SettingsOverlay(val key: String, val value: JsonElement) : Output() {

        override val kind: Int get() = KIND_SETTINGS_OVERLAY
        override val version: Int get() = 1
        override fun body(): JsonObject = buildJsonObject { put(FIELD_KEY, key); put(FIELD_VALUE, value) }
    }

    /** Work the tick asks for on another thread. The answer is an input of a later tick. */
    data class Request(val name: String, val payload: JsonObject) : Output() {

        override val kind: Int get() = KIND_REQUEST
        override val version: Int get() = 1
        override fun body(): JsonObject = buildJsonObject { put(FIELD_NAME, name); put(FIELD_PAYLOAD, payload) }
    }

    /** A value for the screens, under a [topic]. */
    data class Publish(val topic: String, val payload: JsonObject) : Output() {

        override val kind: Int get() = KIND_PUBLISH
        override val version: Int get() = 1
        override fun body(): JsonObject = buildJsonObject { put(FIELD_TOPIC, topic); put(FIELD_PAYLOAD, payload) }
    }

    companion object {

        const val KIND_RECORD = 1
        const val KIND_NOTIFY = 2
        const val KIND_DISMISS = 3
        const val KIND_DB_COMMAND = 4
        const val KIND_ACK = 5
        const val KIND_SETTINGS_OVERLAY = 6
        const val KIND_REQUEST = 7
        const val KIND_PUBLISH = 8

        internal const val FIELD_STREAM = "stream"
        internal const val FIELD_PAYLOAD = "payload"
        internal const val FIELD_ID = "id"
        internal const val FIELD_ARGS = "args"
        internal const val FIELD_COMMAND = "command"
        internal const val FIELD_KEY = "key"
        internal const val FIELD_VALUE = "value"
        internal const val FIELD_NAME = "name"
        internal const val FIELD_TOPIC = "topic"

        private fun textArray(texts: List<String>): JsonArray = JsonArray(texts.map { JsonPrimitive(it) })
    }
}

/**
 * One effect of a tick in the form that crosses the border of the core, and that a replay capture
 * holds (`AimiReplayCapture.tickEffects`).
 *
 * @property kind the number of the kind of effect, one of the `KIND_` constants of `AimiTickEffect`.
 * @property version the version of [body] for this kind.
 * @property body the content of the effect.
 */
@Serializable
data class AimiTickEffectWire(
    val kind: Int,
    val version: Int,
    val body: JsonObject,
)

/**
 * What one call of `DetermineBasalaimiSMB2.determine_basal` gives back. The result and the effects
 * come back together, so the effects of a tick cannot be lost or taken by another caller.
 *
 * The caller must give this to `DetermineBasalaimiSMB2.checkedTickOutput` and apply what comes back
 * with [AimiTickEffectApplier]. The effects are applied by the caller, not by the tick.
 *
 * @property result the decision of the tick. Use it only through `checkedTickOutput`.
 * @property effects the effects of the tick, in the order the tick asked for them, in the form that
 * crosses the border of the core. Empty for a call that ran no tick (the tick before it was still
 * running). A tick that ended with an error still gives the effects it had collected before the error.
 * @property context the arguments of the call, for the safe hold of `checkedTickOutput`.
 */
class AimiTickOutcome internal constructor(
    val result: RT,
    val effects: List<AimiTickEffectWire>,
    internal val context: AimiTickContext,
)

/** What [aimiCheckTickEffects] found. */
internal sealed class AimiTickEffectsCheck {

    /** Every effect is of a known kind and version. [effects] are in the order of the list. */
    class Accepted(val effects: List<AimiTickEffect.Output>) : AimiTickEffectsCheck()

    /** At least one effect cannot be read. [reason] names the first one. No effect of the list may be applied. */
    class Refused(val reason: String) : AimiTickEffectsCheck()
}

/**
 * Reads the effects a tick gave back.
 *
 * The rule: **one effect of an unknown kind, of an unknown version, or with a content that cannot be
 * read, refuses the whole list.** The shell then applies none of the effects and does not use the
 * decision of that tick: it takes the safe hold (`DetermineBasalaimiSMB2.checkedTickOutput`). A
 * core that speaks a newer language than the shell must not be half understood.
 */
internal fun aimiCheckTickEffects(wire: List<AimiTickEffectWire>): AimiTickEffectsCheck {
    val effects = ArrayList<AimiTickEffect.Output>(wire.size)
    wire.forEachIndexed { index, item ->
        effects += item.toEffectOrNull() ?: return AimiTickEffectsCheck.Refused("effect $index of ${wire.size}: kind ${item.kind} version ${item.version} cannot be read")
    }
    return AimiTickEffectsCheck.Accepted(effects)
}

/** The effect of this wire form, or null when its kind or version is not known, or a field is missing. */
private fun AimiTickEffectWire.toEffectOrNull(): AimiTickEffect.Output? {
    if (version != 1) return null
    fun text(field: String): String? = (body[field] as? JsonPrimitive)?.takeIf { it.isString }?.content
    fun texts(field: String): List<String>? = (body[field] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { item -> item.isString }?.content ?: return null }
    fun payload(): JsonObject? = body[AimiTickEffect.FIELD_PAYLOAD] as? JsonObject
    return when (kind) {
        AimiTickEffect.KIND_RECORD           -> AimiTickEffect.Record(text(AimiTickEffect.FIELD_STREAM) ?: return null, payload() ?: return null)
        AimiTickEffect.KIND_NOTIFY           -> AimiTickEffect.Notify(text(AimiTickEffect.FIELD_ID) ?: return null, texts(AimiTickEffect.FIELD_ARGS) ?: return null)
        AimiTickEffect.KIND_DISMISS          -> AimiTickEffect.Dismiss(text(AimiTickEffect.FIELD_ID) ?: return null)
        AimiTickEffect.KIND_DB_COMMAND       -> AimiTickEffect.DbCommand(text(AimiTickEffect.FIELD_COMMAND) ?: return null, texts(AimiTickEffect.FIELD_ARGS) ?: return null)
        AimiTickEffect.KIND_ACK              -> AimiTickEffect.Ack(text(AimiTickEffect.FIELD_ID) ?: return null)
        AimiTickEffect.KIND_SETTINGS_OVERLAY -> AimiTickEffect.SettingsOverlay(text(AimiTickEffect.FIELD_KEY) ?: return null, body[AimiTickEffect.FIELD_VALUE] ?: return null)
        AimiTickEffect.KIND_REQUEST          -> AimiTickEffect.Request(text(AimiTickEffect.FIELD_NAME) ?: return null, payload() ?: return null)
        AimiTickEffect.KIND_PUBLISH          -> AimiTickEffect.Publish(text(AimiTickEffect.FIELD_TOPIC) ?: return null, payload() ?: return null)
        else                                 -> null
    }
}

internal fun aimiTraceRead(key: String, value: String): String = "READ key=$key value=$value"

internal fun aimiTraceWrite(key: String, value: String): String = "WRITE key=$key value=$value"

internal fun aimiTraceLog(line: String): String = "LOG $line"
