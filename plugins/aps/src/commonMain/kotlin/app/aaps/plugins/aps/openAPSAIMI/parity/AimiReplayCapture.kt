package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimicontracts.AimiTickCapture
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException

/**
 * Everything one AIMI tick took in and gave back, so the tick can be run again later and compared.
 *
 * Version 1 of the capture is [AimiTickCapture]: only the arguments of `determine_basal`. The tick
 * also reads the database, the calculators, the clock and the preferences. Version 2 adds those,
 * and keeps version 1 inside [arguments] so nothing that is recorded today is lost.
 *
 * A capture holds health data (glucose, insulin, notes). It must be stored and shared with the
 * same care as the database, and must not be put in an issue, a commit or a public file.
 *
 * @property schemaVersion always 2 for this shape. A reader must check it before it trusts the rest.
 * @property sessionId one random id per recording session. It is not an id of the person or the phone.
 * @property tickIndex position of this tick inside the session, starting at 0.
 * @property ticksSinceEngineCreated how many ticks the engine object had run before this one. The
 * engine keeps state between ticks, so a replay must start from an engine of the same age.
 * @property zoneId the time zone of the phone, for example `Europe/Paris`. The tick uses local time.
 * @property arguments the arguments of `determine_basal`, in the version 1 shape.
 * @property preferencesBefore all preference values just before the tick.
 * @property preferencesAfter all preference values just after the tick. The tick can write preferences.
 * @property clockReads the wall-clock values the tick got, in milliseconds, in the order it asked.
 * @property reads the database and calculator reads of the tick, in the order they came back.
 * @property effects the writes the tick asked for, in order.
 * @property result the full result of the tick.
 */
@Serializable
data class AimiReplayCapture(
    val schemaVersion: Int = AIMI_REPLAY_SCHEMA_VERSION,
    val sessionId: String,
    val tickIndex: Int,
    val ticksSinceEngineCreated: Int,
    val zoneId: String,
    val arguments: AimiTickCapture,
    val preferencesBefore: AimiPreferenceDump,
    val preferencesAfter: AimiPreferenceDump,
    val clockReads: List<Long>,
    val reads: List<AimiRecordedRead>,
    val effects: List<AimiRecordedEffect>,
    val result: RT,
) {

    /** Writes this capture as JSON with [aimiReplayJson]. */
    fun encodeToString(): String = aimiReplayJson.encodeToString(serializer(), this)

    companion object {

        /** Reads a capture from JSON that [AimiReplayCapture.encodeToString] wrote. */
        fun decodeFromString(json: String): AimiReplayCapture = aimiReplayJson.decodeFromString(serializer(), json)
    }
}

/** The value of [AimiReplayCapture.schemaVersion] for the shape in this file. */
const val AIMI_REPLAY_SCHEMA_VERSION: Int = 2

/**
 * One value the tick read through a seam (the database or a calculator).
 *
 * @property seam where the read went, for example [AIMI_SEAM_PERSISTENCE_LAYER].
 * @property method the name of the function. Two overloads have the same name; the number of
 * [arguments] tells them apart.
 * @property arguments the arguments as text, in the order of the function.
 * @property result the returned value as JSON, made with the types in `AimiReplayDtos.kt`. A null
 * result is JSON `null`. When the call threw, or the value could not be written, the result is an
 * object with the one key [AIMI_READ_THROWN_KEY] or [AIMI_READ_NOT_ENCODED_KEY].
 */
@Serializable
data class AimiRecordedRead(
    val seam: String,
    val method: String,
    val arguments: List<String>,
    val result: JsonElement,
)

/**
 * One write the tick asked for.
 *
 * @property target what was written to, for example the preferences or the database.
 * @property method the name of the function.
 * @property arguments the arguments as text, in the order of the function.
 */
@Serializable
data class AimiRecordedEffect(
    val target: String,
    val method: String,
    val arguments: List<String>,
)

/** [AimiRecordedRead.seam] of a `PersistenceLayer` read, and [AimiRecordedEffect.target] of a `PersistenceLayer` write. */
const val AIMI_SEAM_PERSISTENCE_LAYER: String = "persistenceLayer"

/**
 * [AimiRecordedRead.seam] of a value one of the read-ahead caches of the tick handed out. The
 * method is the name of the cache and there are no arguments.
 */
const val AIMI_SEAM_CACHE: String = "cache"

/**
 * [AimiRecordedRead.seam] of a state the per-tick statistics caches handed out. The method is one
 * of the `NAME_` constants of `DetermineBasalInvocationCaches` and there are no arguments.
 */
const val AIMI_SEAM_INVOCATION_CACHE: String = "invocationCache"

/**
 * [AimiRecordedRead.seam] of an argument of `determine_basal` that the version 1 capture does not
 * hold. The method is the name of the argument, or of one part of it.
 */
const val AIMI_SEAM_ARGUMENT: String = "argument"

/** [AimiRecordedRead.seam] of a `TddCalculator` read. */
const val AIMI_SEAM_TDD_CALCULATOR: String = "tddCalculator"

/** [AimiRecordedRead.seam] of a `TirCalculator` read. */
const val AIMI_SEAM_TIR_CALCULATOR: String = "tirCalculator"

/** Key of the [AimiRecordedRead.result] object when the real call threw. The value is the error text. */
const val AIMI_READ_THROWN_KEY: String = "aimiReadThrown"

/** Key of the [AimiRecordedRead.result] object when the value could not be written as JSON. */
const val AIMI_READ_NOT_ENCODED_KEY: String = "aimiReadNotEncoded"

/**
 * The JSON format of a replay capture.
 *
 * - `allowSpecialFloatingPointValues`: NaN and the infinities are written as `NaN`, `Infinity` and
 *   `-Infinity`. The tick does produce them, and a capture that fails on one NaN is of no use.
 * - `encodeDefaults`: a field that has its default value is written too. Without it
 *   `schemaVersion` would be missing from every file.
 *
 * A finite `Double` is written with the shortest text that reads back to the same bits, and
 * `-0.0` keeps its sign. Unknown keys are an error on reading: a file with another shape must
 * not be read as if it were this one.
 */
val aimiReplayJson: Json = Json {
    allowSpecialFloatingPointValues = true
    encodeDefaults = true
}

/** Writes [value] as a JSON element in the replay format. */
internal fun <T> replayJsonElement(serializer: SerializationStrategy<T>, value: T): JsonElement =
    aimiReplayJson.encodeToJsonElement(serializer, value)

/**
 * What an [AimiReadLog] collected for one tick.
 *
 * @property reads the reads, in the order they came back.
 * @property effects the writes, in the order the tick asked for them.
 */
class AimiTickLog(
    val reads: List<AimiRecordedRead>,
    val effects: List<AimiRecordedEffect>,
)

/**
 * Collects the reads and the writes of one tick.
 *
 * The recording decorators call [recordRead] on every read and [recordEffect] on every write. The
 * recorder of the tick calls [begin] before `determine_basal` and [endTick] after it. Between two
 * ticks no tick is open, and then nothing is recorded and nothing is kept, so the decorators cost
 * almost nothing when recording is off.
 *
 * Thread safety: the tick itself runs on one thread, but several of its reads do not. The caches
 * of the tick load their values in coroutines on the IO dispatcher, so a read can come back on
 * another thread while the tick thread is also reading. For that reason the list is guarded by an
 * [AapsLock], the lock of this code base that works on Android and on iOS, and not left to the
 * "one thread" rule. `kotlinx.atomicfu` is not a dependency of this module and is not needed.
 * The open flag is [Volatile], so the check "is a tick open" needs no lock.
 *
 * A read that comes back after the tick was closed is not recorded: it was not part of what the
 * tick saw. It is counted in [lateReads].
 */
class AimiReadLog {

    private val lock = AapsLock()
    private val reads = mutableListOf<AimiRecordedRead>()
    private val effects = mutableListOf<AimiRecordedEffect>()
    private var lateReadCount = 0

    @Volatile
    private var open = false

    /** True between [begin] and [endTick]. */
    val isOpen: Boolean
        get() = open

    /**
     * Number of reads that were handed to [add] while no tick was open, since this log was made.
     * A decorator only calls [add] for a read that started inside a tick, so this counts the reads
     * that started inside a tick and came back after it was closed.
     */
    val lateReads: Int
        get() = lock.withLock { lateReadCount }

    /** Opens a tick. Reads and writes left from a tick that was never ended are dropped. */
    fun begin() {
        lock.withLock {
            reads.clear()
            effects.clear()
            open = true
        }
    }

    /** Adds one read. When no tick is open the read is not kept, only counted in [lateReads]. */
    fun add(read: AimiRecordedRead) {
        lock.withLock {
            if (open) reads.add(read) else lateReadCount += 1
        }
    }

    /** Adds one write. Does nothing when no tick is open. */
    fun addEffect(effect: AimiRecordedEffect) {
        if (!open) return
        lock.withLock {
            if (open) effects.add(effect)
        }
    }

    /** Closes the tick and gives back its reads and its writes, each in the order they were added. */
    fun endTick(): AimiTickLog =
        lock.withLock {
            open = false
            val result = AimiTickLog(reads.toList(), effects.toList())
            reads.clear()
            effects.clear()
            result
        }

    /** Closes the tick and gives back its reads in the order they were added. The writes are dropped. */
    fun end(): List<AimiRecordedRead> = endTick().reads
}

/**
 * Adds one [AimiRecordedEffect] to this log, for a write the tick is about to make. Never throws:
 * when [arguments] fails, the failure text is recorded in place of the arguments. Does nothing
 * when no tick is open.
 */
internal inline fun AimiReadLog.recordEffect(target: String, method: String, arguments: () -> List<String>) {
    if (!isOpen) return
    addEffect(AimiRecordedEffect(target, method, argumentsOrFailure(arguments)))
}

/**
 * Runs [call], which is the real read, and adds one [AimiRecordedRead] for it to this log.
 *
 * The result of [call] is always given back unchanged, and an exception of [call] is always thrown
 * on unchanged. Recording can never change either: when [arguments] or [encode] fails, the failure
 * text is recorded in place of the value. When no tick is open only [call] runs.
 *
 * A cancelled coroutine is not recorded as a thrown read, because the tick did not get an answer.
 *
 * Inline, so that [call] may be a suspend call when the caller is a suspend function.
 */
internal inline fun <T> AimiReadLog.recordRead(
    seam: String,
    method: String,
    arguments: () -> List<String>,
    encode: (T) -> JsonElement,
    call: () -> T,
): T {
    if (!isOpen) return call()
    val value = try {
        call()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (thrown: Exception) {
        val text = failureText(thrown)
        add(AimiRecordedRead(seam, method, argumentsOrFailure(arguments), failureElement(AIMI_READ_THROWN_KEY, text)))
        throw thrown
    }
    val result = try {
        encode(value)
    } catch (failed: Exception) {
        failureElement(AIMI_READ_NOT_ENCODED_KEY, failureText(failed))
    }
    add(AimiRecordedRead(seam, method, argumentsOrFailure(arguments), result))
    return value
}

/** The argument texts, or one text that says why they could not be made. */
internal inline fun argumentsOrFailure(arguments: () -> List<String>): List<String> =
    try {
        arguments()
    } catch (failed: Exception) {
        listOf("$AIMI_READ_NOT_ENCODED_KEY: ${failureText(failed)}")
    }

/** The class name and the message of [failure], as one line of text. */
internal fun failureText(failure: Exception): String =
    "${failure::class.simpleName ?: "Exception"}: ${failure.message ?: ""}"

/** The JSON object that stands in for a result that does not exist. */
internal fun failureElement(key: String, text: String): JsonElement =
    JsonObject(mapOf(key to JsonPrimitive(text)))
