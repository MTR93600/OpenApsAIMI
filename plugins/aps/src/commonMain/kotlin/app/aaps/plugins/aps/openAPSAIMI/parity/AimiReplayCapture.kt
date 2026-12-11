package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.aimicontracts.AimiTickCapture
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.plugins.aps.openAPSAIMI.AimiGlucoseInput
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorInput
import app.aaps.plugins.aps.openAPSAIMI.AimiTherapyNotes
import app.aaps.plugins.aps.openAPSAIMI.AimiTickTime
import app.aaps.plugins.aps.openAPSAIMI.aimiCurrentThread
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectWire
import app.aaps.plugins.aps.openAPSAIMI.learning.AimiReactivityInput
import app.aaps.plugins.aps.openAPSAIMI.physio.AimiPhysioInput
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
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
 * @property arguments the arguments of `determine_basal`, in the version 1 shape. That shape loses
 * fields, so a replay must take [fullArguments].
 * @property preferencesBefore all preference values just before the tick.
 * @property preferencesAfter all preference values just after the tick. The tick can write preferences.
 * @property clockReads the wall-clock values the tick got, in milliseconds, in the order it asked.
 * @property reads the database and calculator reads of the tick, in the order they came back. A
 * glucose read that repeats an earlier one holds only a reference to it, see [shortenRepeatedReads].
 * @property effects the writes the tick asked for, in order.
 * @property result the full result of the tick.
 * @property dateUtilReads the values `DateUtil.now()` gave to the tick thread through the `dateUtil`
 * of the engine, in milliseconds, in the order the tick asked. Empty in a file written before this
 * field was added.
 * @property fullArguments the arguments of `determine_basal` with every field, as they were just
 * before the tick. Null in a file written before this field was added.
 * @property tickEffects the effects the tick gave back for the shell to apply, in order
 * (`AimiTickOutcome.effects`). Empty in a file written before this field was added.
 * The schema version stays 2 for it: the field has a default, so an old file still reads, as for
 * [dateUtilReads] and [fullArguments].
 * @property uamCalls the calls the tick made to the UAM model, in order: what it asked with and what
 * it got, see [AimiRecordedUamCall]. An empty list says the tick made no call. Null in a file written
 * before this field was added, and for a tick whose caller did not let the recorder see the model:
 * such a capture cannot give the answers of the model back, and a replay runs the shipped model. One
 * case is known all the same: when [AimiReplayArguments.uamModelPresent] is false, the phone had no
 * model, every answer was 0, and a replay answers 0.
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
    val dateUtilReads: List<Long> = emptyList(),
    val fullArguments: AimiReplayArguments? = null,
    val tickEffects: List<AimiTickEffectWire> = emptyList(),
    val uamCalls: List<AimiRecordedUamCall>? = null,
) {

    /** Writes this capture as JSON with [aimiReplayJson]. */
    fun encodeToString(): String = aimiReplayJson.encodeToString(serializer(), this)

    companion object {

        /** Reads a capture from JSON that [AimiReplayCapture.encodeToString] wrote. */
        fun decodeFromString(json: String): AimiReplayCapture = aimiReplayJson.decodeFromString(serializer(), json)
    }
}

/**
 * One call of the tick to the UAM model (`AimiUamHandler.predictSmbUam`).
 *
 * The model is not an input of the tick: the tick works out the features itself and then asks. So a
 * capture holds the call. A replay gives [output] and [reasonText] back, and checks that the replayed
 * tick asks with the same [features].
 *
 * @property features the feature vector the tick asked with, in the order of the model.
 * @property withReason true when the tick gave a text builder for the visible log lines of the model.
 * @property output the model SMB the tick got, in units: 0 when the predictor failed. In a file
 * written before 2026-12-09 it is also 0 when there was no predictor or no model file.
 * @property reasonText what the call added to the text builder of the tick (the status lines of the
 * model). Empty when it added nothing.
 */
@Serializable
data class AimiRecordedUamCall(
    val features: List<Float>,
    val withReason: Boolean,
    val output: Float,
    val reasonText: String = "",
)

/** The value of [AimiReplayCapture.schemaVersion] for the shape in this file. */
const val AIMI_REPLAY_SCHEMA_VERSION: Int = 2

/**
 * The arguments of one `determine_basal` call with every field, for [AimiReplayCapture.fullArguments].
 *
 * The version 1 capture keeps only a part of them. Here each argument is stored in its own type,
 * so nothing is lost. Not held: `uiInteraction`, `mlTick`, and `kinetics_view` and `extraDebug`,
 * which are kept as reads with the seam [AIMI_SEAM_ARGUMENT].
 *
 * The property names are the names of the arguments in `OpenAPSAIMIPlugin.invoke`.
 *
 * @property therapyNotes the therapy events the shell read before the tick. Null in a file
 * written before this field was added: the tick then read the events itself, and such a capture
 * cannot give them back.
 * @property reactivity the copy of the reactivity learner state the shell took before the tick.
 * Null in a file written before this field was added: the tick then asked the learner itself, and
 * such a capture cannot give the factor back.
 * @property physio the physiology input the shell took before the tick. Null in a file written
 * before this field was added: the tick then asked the physiology adapter itself, and such a
 * capture cannot give the health data back.
 * @property currentTime the instant of the tick (`AimiTickTime.epochMs`), in milliseconds.
 * @property tickZoneId the id of the time zone of the tick (`AimiTickTime.zoneId`). Null in a file
 * written before this field was added: the tick then read the zone of the phone itself, and a
 * replay takes [AimiReplayCapture.zoneId].
 * @property glucose the copy of the bucketed glucose table the shell took before the tick. Null in
 * a file written before this field was added: the tick then read the table itself, and the reads
 * of such a capture hold the table under the seam [AIMI_SEAM_GLUCOSE_TABLE].
 * @property mealAdvisor the meal advisor command and estimate the shell read before the tick. Null in
 * a file written before this field was added: the tick then read the three preferences itself, and a
 * replay makes the input from [AimiReplayCapture.preferencesBefore], see [mealAdvisorOf].
 * @property uamModelPresent no longer an argument of the tick: since 2026-12-09 the UAM model is a
 * pure function inside the app and is always there. Kept so older captures still read; written as
 * null. In an older capture it is true when a UAM model could run on the phone, and false when the
 * model file was missing (the tick then counted itself as "model missing" in the report journal,
 * and every call to the model gave 0). A replay uses it only for a capture that holds no
 * [AimiReplayCapture.uamCalls]: when it is false there, the replay answers 0 for the model.
 * @property uamConfidence the UAM confidence, from 0 to 1, that the shell read before the tick
 * (`AimiUamHandler.confidenceOrZero`) and passed to it. Null in a file written before this field was
 * added: the tick then asked the handler itself at each use, and such a capture cannot give the
 * value back. The value changes the dose.
 * @property profileStaticIsfMgdl the ISF of the profile of the person in mg/dL per unit, as the shell
 * had noted it when the tick started (`IsfSourceTelemetry.lastProfileStaticMgdl`), or null when the
 * shell had noted none. It is not an argument of `determine_basal` yet: the tick reads it from
 * `IsfSourceTelemetry`, so a replay must put it back there before the tick. Null also in a file
 * written before this field was added: such a capture cannot give the value back.
 */
@Serializable
data class AimiReplayArguments(
    val glucoseStatus: GlucoseStatusAIMI,
    val currentTemp: CurrentTemp,
    val iobArray: List<IobTotal>,
    val pkpdIobArray: List<IobTotal>?,
    val profile: OapsProfileAimi,
    val autosens: AutosensResult,
    val mealData: MealData,
    val microBolusAllowed: Boolean,
    val currentTime: Long,
    val flatBGsDetected: Boolean,
    val dynIsfMode: Boolean,
    val effectiveDiaHours: Double?,
    val effectivePeakMinutes: Double?,
    val therapyNotes: AimiTherapyNotesDto? = null,
    val reactivity: AimiReactivityInput? = null,
    val physio: AimiPhysioInputDto? = null,
    val tickZoneId: String? = null,
    val glucose: AimiGlucoseInputDto? = null,
    val mealAdvisor: AimiMealAdvisorInput? = null,
    val uamModelPresent: Boolean? = null,
    val profileStaticIsfMgdl: Double? = null,
    val uamConfidence: Double? = null,
) {

    companion object {

        /**
         * Makes the arguments of a capture from the values that are about to be passed to
         * `determine_basal`. Every object the tick can change in place is copied, so the result
         * stays as the arguments were before the tick.
         *
         * @param profileStaticIsfMgdl see [AimiReplayArguments.profileStaticIsfMgdl]. The shell
         * passes what `IsfSourceTelemetry.lastProfileStaticMgdl` holds right before the tick.
         */
        fun copyOf(
            glucoseStatusAimi: GlucoseStatusAIMI,
            currentTemp: CurrentTemp,
            iobArray: Array<IobTotal>,
            pkpdIobDataArray: Array<IobTotal>?,
            profile: OapsProfileAimi,
            autosensResult: AutosensResult,
            mealData: MealData,
            microBolusAllowed: Boolean,
            tickTime: AimiTickTime,
            flatBGsDetected: Boolean,
            dynIsfMode: Boolean,
            effectiveDiaHours: Double?,
            effectivePeakMinutes: Double?,
            therapyNotes: AimiTherapyNotes,
            reactivity: AimiReactivityInput,
            physio: AimiPhysioInput,
            glucose: AimiGlucoseInput,
            mealAdvisor: AimiMealAdvisorInput,
            uamConfidence: Double,
            profileStaticIsfMgdl: Double?,
        ): AimiReplayArguments = AimiReplayArguments(
            // All properties of the glucose status are `val`, so it needs no copy.
            glucoseStatus = glucoseStatusAimi,
            currentTemp = currentTemp.copy(),
            iobArray = iobArray.map { it.deepCopy() },
            pkpdIobArray = pkpdIobDataArray?.map { it.deepCopy() },
            profile = profile.copy(),
            autosens = autosensResult.copy(),
            mealData = mealData.copy(),
            microBolusAllowed = microBolusAllowed,
            currentTime = tickTime.epochMs,
            flatBGsDetected = flatBGsDetected,
            dynIsfMode = dynIsfMode,
            effectiveDiaHours = effectiveDiaHours,
            effectivePeakMinutes = effectivePeakMinutes,
            // The notes value cannot be changed, so it needs no copy.
            therapyNotes = therapyNotes.toReplayDto(),
            // The reactivity input cannot be changed and can be written as it is, so it needs no copy and no transfer type.
            reactivity = reactivity,
            // The physiology input cannot be changed, so it needs no copy.
            physio = physio.toReplayDto(),
            tickZoneId = tickTime.zoneId,
            // The rows of the glucose input are copies already, and the tick does not change them.
            glucose = glucose.toReplayDto(),
            // The meal advisor input cannot be changed and can be written as it is.
            mealAdvisor = mealAdvisor,
            uamConfidence = uamConfidence,
            profileStaticIsfMgdl = profileStaticIsfMgdl,
        )

        /** A copy of this IOB point and of the IOB points inside it. */
        private fun IobTotal.deepCopy(): IobTotal = copy(iobWithZeroTemp = iobWithZeroTemp?.deepCopy())

        /**
         * The meal advisor input of the tick of [capture]: the recorded one. For a capture written
         * before it was recorded, the input is made from the three preferences of
         * [AimiReplayCapture.preferencesBefore]: the old tick read them itself, the first time at its
         * start. A preference the dump does not hold counts as its default value.
         */
        fun mealAdvisorOf(capture: AimiReplayCapture): AimiMealAdvisorInput {
            capture.fullArguments?.mealAdvisor?.let { return it }
            val before = capture.preferencesBefore
            return AimiMealAdvisorInput.of(
                triggerPending = before.booleans[BooleanKey.OApsAIMIMealAdvisorTrigger.key] ?: BooleanKey.OApsAIMIMealAdvisorTrigger.defaultValue,
                estimatedCarbsG = before.doubles[DoubleKey.OApsAIMILastEstimatedCarbs.key] ?: DoubleKey.OApsAIMILastEstimatedCarbs.defaultValue,
                estimatedAtRaw = before.doubles[DoubleKey.OApsAIMILastEstimatedCarbTime.key] ?: DoubleKey.OApsAIMILastEstimatedCarbTime.defaultValue,
            )
        }
    }
}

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

/**
 * [AimiRecordedRead.seam] of a read of the bucketed glucose table that the tick makes itself,
 * through the `iobCobCalculator` of the engine. The method is `getBucketedDataTableCopy`.
 *
 * A tick of today makes no such read: the rows are in [AimiReplayArguments.glucose]. An old capture
 * file holds these reads.
 */
const val AIMI_SEAM_GLUCOSE_TABLE: String = "iobCobCalculator.ads"

/**
 * [AimiRecordedRead.seam] of a value the tick got from its glucose calculator. The method is the
 * name of the function of `GlucoseStatusCalculatorAimi`.
 *
 * Only an old capture file holds these reads: the tick does not ask the calculator any more.
 */
const val AIMI_SEAM_GLUCOSE_CALCULATOR: String = "glucoseStatusCalculatorAimi"

/**
 * Seam name of the state of TPO just before the tick. It is not a read of the tick: the recorder
 * notes it one time, when the tick starts. There are four reads, by [AimiRecordedRead.method]:
 * - the three files of TPO (session, episode ledger, revert times), each by its file name. The
 *   result is the text of the file, or JSON `null` when the file does not exist;
 * - [AIMI_TPO_PREFS_CHANGED_NAME]: true when TPO changed preferences and no tick has asked about
 *   it yet.
 *
 * The tick reads all four through TPO, and a session can start between two ticks (the manual Boost
 * is started from a screen). So a replay puts them back before each tick. A capture written
 * before this seam has no such read: its replay keeps what its own ticks left.
 */
const val AIMI_SEAM_TPO_STATE: String = "tpoState"

/** The name of the "preferences changed" flag of TPO in the reads of [AIMI_SEAM_TPO_STATE]. */
const val AIMI_TPO_PREFS_CHANGED_NAME: String = "prefsChangedThisTick"

/**
 * Key of the [AimiRecordedRead.result] object of a read that repeats an earlier read of the same
 * tick. The value is the position of that earlier read in [AimiReplayCapture.reads].
 */
const val AIMI_READ_SAME_AS_KEY: String = "aimiReadSameAs"

private val SHORTENED_SEAMS: Set<String> = setOf(AIMI_SEAM_GLUCOSE_TABLE, AIMI_SEAM_GLUCOSE_CALCULATOR)

/**
 * Makes the reads of one tick smaller for the file. The tick reads the glucose table several
 * times and mostly gets the same rows each time. A glucose read with the same seam, function,
 * arguments and result as an earlier read of the list keeps only a reference to the first such
 * read: an object with the one key [AIMI_READ_SAME_AS_KEY].
 *
 * Results are compared by content, as JSON. The order and the number of the reads do not change.
 * Only a result that is a JSON list or object is replaced. [expandRepeatedReads] gives the
 * full list back.
 */
internal fun shortenRepeatedReads(reads: List<AimiRecordedRead>): List<AimiRecordedRead> {
    val firstPositions = mutableMapOf<AimiRecordedRead, Int>()
    return reads.mapIndexed { position, read ->
        if (read.seam !in SHORTENED_SEAMS || (read.result !is JsonArray && read.result !is JsonObject)) return@mapIndexed read
        val first = firstPositions.getOrPut(read) { position }
        if (first == position) read else read.copy(result = JsonObject(mapOf(AIMI_READ_SAME_AS_KEY to JsonPrimitive(first))))
    }
}

/**
 * Gives every read its full result back: the opposite of [shortenRepeatedReads]. A list with no
 * reference in it comes back equal. Throws when a reference does not point to an earlier full read.
 */
fun expandRepeatedReads(reads: List<AimiRecordedRead>): List<AimiRecordedRead> =
    reads.mapIndexed { position, read ->
        val result = read.result
        val reference = if (result is JsonObject && result.size == 1) result[AIMI_READ_SAME_AS_KEY] else null
        if (reference == null) return@mapIndexed read
        val first = reference.jsonPrimitive.int
        require(first in 0 until position) { "read $position points to read $first, which is not before it" }
        val full = reads[first].result
        require(!(full is JsonObject && full.containsKey(AIMI_READ_SAME_AS_KEY))) { "read $position points to read $first, which is a reference too" }
        read.copy(result = full)
    }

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
 * @property dateUtilReads the values `DateUtil.now()` gave to the tick thread, in the order it asked.
 */
class AimiTickLog(
    val reads: List<AimiRecordedRead>,
    val effects: List<AimiRecordedEffect>,
    val dateUtilReads: List<Long>,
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
 *
 * The `DateUtil.now()` values are kept in their own list, see [addDateUtilNow]. Only the values
 * of the tick thread are kept. The tick thread is the thread that called [begin].
 */
class AimiReadLog {

    private val lock = AapsLock()
    private val reads = mutableListOf<AimiRecordedRead>()
    private val effects = mutableListOf<AimiRecordedEffect>()
    private val dateUtilReads = mutableListOf<Long>()
    private var lateReadCount = 0

    @Volatile
    private var open = false

    /** The thread that called [begin] last. Compared with `==`, see [aimiCurrentThread]. */
    @Volatile
    private var tickThread: Any? = null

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
            dateUtilReads.clear()
            tickThread = aimiCurrentThread()
            open = true
        }
    }

    /**
     * Adds one value that `DateUtil.now()` gave. Does nothing when no tick is open, and nothing on
     * a thread that is not the tick thread: the number and the order of the reads of other threads
     * change from run to run, as for the wall clock (see `AimiClockSource`).
     */
    fun addDateUtilNow(value: Long) {
        if (!open) return
        if (aimiCurrentThread() != tickThread) return
        lock.withLock {
            if (open) dateUtilReads.add(value)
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

    /** Closes the tick and gives back its reads, its writes and its `DateUtil.now()` values, each in the order they were added. */
    fun endTick(): AimiTickLog =
        lock.withLock {
            open = false
            val result = AimiTickLog(reads.toList(), effects.toList(), dateUtilReads.toList())
            reads.clear()
            effects.clear()
            dateUtilReads.clear()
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
