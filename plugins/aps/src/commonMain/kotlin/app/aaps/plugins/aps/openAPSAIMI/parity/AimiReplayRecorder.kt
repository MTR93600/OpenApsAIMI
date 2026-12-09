package app.aaps.plugins.aps.openAPSAIMI.parity

import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.AverageTDD
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.HR
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TDD
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.UE
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.stats.TIR
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.plugins.aps.openAPSAIMI.AimiClockSource
import app.aaps.plugins.aps.openAPSAIMI.AimiUamHandler
import app.aaps.plugins.aps.openAPSAIMI.AsyncDataState
import app.aaps.plugins.aps.openAPSAIMI.DetermineBasalInvocationCaches
import app.aaps.plugins.aps.openAPSAIMI.DetermineBasalaimiSMB2
import app.aaps.plugins.aps.openAPSAIMI.aimiCurrentThread
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiSingleFlightCache
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffectWire
import app.aaps.plugins.aps.openAPSAIMI.orchestration.EffectiveKinetics
import app.aaps.plugins.aps.openAPSAIMI.orchestration.InsulinKineticsView
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiTpo
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoOrchestrator
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoPersistence
import app.aaps.plugins.aps.openAPSAIMI.trajectory.PhaseSpaceState
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.random.Random

/**
 * The places of the dose engine a recorder needs for one tick.
 *
 * @property readLog the log the recording decorators of the engine write to.
 * @property caches the read-ahead caches of the engine. Each has a name.
 * @property invocationCaches the per-tick statistics caches of the engine.
 * @property ticksSinceEngineCreated how many times `determine_basal` ran on this engine so far.
 * @property tpoState gives the state of TPO just before the tick, by name, see
 * [AIMI_SEAM_TPO_STATE] and [aimiTpoStateBeforeTick]. The default gives nothing, for an engine with no TPO.
 */
internal class AimiReplaySeams(
    val readLog: AimiReadLog,
    val caches: List<AimiSingleFlightCache<*>>,
    val invocationCaches: DetermineBasalInvocationCaches,
    val ticksSinceEngineCreated: Int,
    val tpoState: () -> Map<String, JsonElement> = { emptyMap() },
)

/**
 * The state of TPO just before a tick, for the reads of [AIMI_SEAM_TPO_STATE]: the text of each of
 * its three files in [storage], and the "preferences changed" flag of [tpo].
 *
 * @param tpo the TPO of the engine, or null when the engine has none. Only the real
 * [TpoOrchestrator] has the flag. For another implementation the flag is not noted.
 */
internal fun aimiTpoStateBeforeTick(storage: AimiStorage, tpo: AimiTpo?): Map<String, JsonElement> = buildMap {
    for ((name, text) in TpoPersistence(storage).fileTexts()) put(name, if (text == null) JsonNull else JsonPrimitive(text))
    if (tpo is TpoOrchestrator) put(AIMI_TPO_PREFS_CHANGED_NAME, JsonPrimitive(tpo.prefsChangedThisTick))
}

/** A new session id: 16 hex digits from a random number. It says nothing about the person or the phone. */
internal fun newReplaySessionId(): String = Random.nextLong().toULong().toString(16).padStart(16, '0')

/**
 * Records one [AimiReplayCapture] per tick while the expert preference
 * `BooleanKey.AimiParityCaptureEnable` is on.
 *
 * One recorder is one session: it has one [sessionId], made when the app starts, and it numbers
 * its ticks from 0. It stops after [maxTicks] ticks.
 *
 * Use [recordTick] around the `determine_basal` call and [endTick] right after it, on the same
 * thread, with no other work in between:
 * - [beginTick] copies the preferences, opens the read log, notes the state of TPO, sets an observer
 *   on every cache and starts to record the clock;
 * - [recordTick] then keeps a copy of the arguments of the tick, as they are before the tick;
 * - [endTick] stops all of that, copies the preferences again and builds the capture;
 * - [abortTick] stops all of that and builds nothing. [recordTick] calls it when the tick throws.
 *
 * When the preference is off, [beginTick] reads that one preference and returns, and [endTick]
 * and [abortTick] do one volatile read. The engine is not asked for its seams, so nothing of the
 * dose path is touched.
 *
 * The recorder never throws into the dose path. When one of its own steps fails, the capture of
 * that tick is dropped and the failure is counted in [failedTicks].
 *
 * Whenever the clock is recorded an observer is also set on [DetermineBasalInvocationCaches].
 * That observer makes the caches keep their own clock reads out of the recording. A replay does
 * not make those reads, so without the observer the number of clock reads would differ.
 *
 * The calls of the tick to the UAM model are recorded when the caller passes the predictor of the tick
 * through [uamPredictorForTick], see [AimiReplayCapture.uamCalls].
 *
 * Not recorded: the `mlTick` argument of `determine_basal`, the parts of `kinetics_view` named in
 * [kineticsViewElement], and the `DateUtil.now()` reads of the classes that have their own
 * `DateUtil` (see [RecordingDateUtil] for what is recorded).
 *
 * @param seams gives the seams of the engine. Called once per recorded tick, never when recording is off.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class AimiReplayRecorder(
    private val seams: () -> AimiReplaySeams,
    private val maxTicks: Int = AimiParityCaptureBuilder.DEFAULT_MAX_TICKS,
    val sessionId: String = newReplaySessionId(),
) {

    private val failures = AtomicInt(0)

    @Volatile
    private var tickIndex = 0

    @Volatile
    private var openTick: OpenTick? = null

    /** Number of ticks whose capture was dropped because a step of the recorder failed. */
    val failedTicks: Int
        get() = failures.load()

    /** Number of captures this session has built so far. */
    val recordedTicks: Int
        get() = tickIndex

    /** The state of the tick that is being recorded. */
    private class OpenTick(
        val thread: Any,
        val seams: AimiReplaySeams,
        val preferencesBefore: AimiPreferenceDump,
        val today: LocalDate,
        val zoneId: String,
    ) {

        /** True once the clock recording was started, so that only a started recording is ended. */
        @Volatile
        var clockRecording = false

        /** True when a step of the recorder failed. The capture of this tick is then dropped. */
        @Volatile
        var failed = false

        /** The arguments of the tick as they were before it. Null until [keepArguments] ran. */
        var arguments: AimiReplayArguments? = null

        /** The calls of the tick to the UAM model, in order. Null until [uamPredictorForTick] ran for this tick. */
        var uamCalls: MutableList<AimiRecordedUamCall>? = null

        /**
         * Asks [real] as the tick did before (`AimiUamHandler.predictSmbUam`) and notes the call. The
         * answer is passed on unchanged. Never throws: it runs inside the dose path. A call from
         * another thread than the tick thread is answered and not noted, and the capture is dropped.
         */
        fun recordUamCall(real: AimiUamHandler.AimiUamPredictor?, features: FloatArray, reason: StringBuilder?, rh: TextResolver): Float {
            val lengthBefore = reason?.length ?: 0
            val output = AimiUamHandler.predictSmbUam(real, features, reason, rh)
            try {
                val calls = uamCalls
                if (calls == null || aimiCurrentThread() != thread) {
                    failed = true
                } else {
                    calls += AimiRecordedUamCall(
                        features = features.toList(),
                        withReason = reason != null,
                        output = output,
                        reasonText = reason?.substring(lengthBefore).orEmpty(),
                    )
                }
            } catch (_: Exception) {
                failed = true
            }
            return output
        }

        /** Adds one observed value to the read log. Never throws: it runs inside the dose path. */
        fun addRead(seam: String, method: String, encode: () -> JsonElement) {
            try {
                val result = try {
                    encode()
                } catch (notEncoded: Exception) {
                    failureElement(AIMI_READ_NOT_ENCODED_KEY, failureText(notEncoded))
                }
                seams.readLog.add(AimiRecordedRead(seam, method, emptyList(), result))
            } catch (_: Exception) {
                failed = true
            }
        }
    }

    /** What [detach] took back from the engine. [log] is null when the read log could not be closed. */
    private class DetachedTick(val tick: OpenTick, val clockReads: List<Long>, val log: AimiTickLog?)

    /**
     * Keeps [arguments] for the capture of the open tick. Does nothing when no tick is being
     * recorded. Not private only because the inline [recordTick] calls it.
     */
    fun keepArguments(arguments: AimiReplayArguments) {
        openTick?.arguments = arguments
    }

    /**
     * The predictor to pass to `determine_basal` for [real], the UAM predictor of this tick. Call it
     * inside the block of [recordTick], as the argument of the tick.
     *
     * When no tick is being recorded this is [real] itself. When a tick is being recorded, it is a
     * predictor that asks [real] in the same way the tick would (`AimiUamHandler.predictSmbUam`, so
     * also with no predictor) and notes each call for [AimiReplayCapture.uamCalls]. The tick gets
     * the same number and the same text lines in both cases.
     */
    fun uamPredictorForTick(real: AimiUamHandler.AimiUamPredictor?): AimiUamHandler.AimiUamPredictor? {
        val tick = openTick ?: return real
        tick.uamCalls = mutableListOf()
        return AimiUamHandler.AimiUamPredictor { features, reason, rh -> tick.recordUamCall(real, features, reason, rh) }
    }

    /** True between a [beginTick] that started to record and the [endTick] or [abortTick] after it. */
    val isRecording: Boolean
        get() = openTick != null

    /**
     * Runs [tick], which must be the `determine_basal` call, as a recorded tick: [beginTick]
     * before it, and [abortTick] when it throws. The result and the exception of [tick] are passed
     * on unchanged. Call [endTick] with the result right after.
     *
     * [argumentsBeforeTick] runs after [beginTick] and before [tick], and only when this tick is
     * recorded. It must give a copy of the arguments of the tick, made with
     * [AimiReplayArguments.copyOf]: the tick changes some of its arguments in place (the profile,
     * the meal data), and a replay needs them as they were before. With recording off it does not
     * run, so no copy is made. When it throws, the capture of this tick is dropped and [tick]
     * still runs.
     */
    inline fun <T> recordTick(preferences: Preferences, today: LocalDate, argumentsBeforeTick: () -> AimiReplayArguments, tick: () -> T): T {
        beginTick(preferences, today)
        if (isRecording) {
            try {
                keepArguments(argumentsBeforeTick())
            } catch (_: Exception) {
                dropTick()
            }
        }
        try {
            return tick()
        } catch (thrown: Throwable) {
            abortTick()
            throw thrown
        }
    }

    /**
     * Starts to record a tick. Returns at once when recording is off or the session is full.
     *
     * @param today the local date of the tick (`AimiTickTime.localDate`). The preference dumps of the
     * tick count the days to the pregnancy due date from it.
     */
    fun beginTick(preferences: Preferences, today: LocalDate) {
        try {
            val leftOpen = openTick
            if (leftOpen != null) {
                if (leftOpen.thread != aimiCurrentThread()) {
                    // Another tick is running on another thread and shares the caches with this
                    // one. Its reads are now mixed, so it is dropped, and this tick is not recorded.
                    leftOpen.failed = true
                    return
                }
                dropTick()
            }
            if (!preferences.get(BooleanKey.AimiParityCaptureEnable)) return
            if (tickIndex >= maxTicks) return
            val tickSeams = seams()
            val tick = OpenTick(
                thread = aimiCurrentThread(),
                seams = tickSeams,
                preferencesBefore = dumpAimiPreferences(preferences, today),
                today = today,
                zoneId = TimeZone.currentSystemDefault().id,
            )
            openTick = tick
            tickSeams.readLog.begin()
            for ((name, value) in tickSeams.tpoState()) tick.addRead(AIMI_SEAM_TPO_STATE, name) { value }
            for (cache in tickSeams.caches) observeCache(cache, tick)
            tickSeams.invocationCaches.observe { name, state ->
                tick.addRead(AIMI_SEAM_INVOCATION_CACHE, name) { replayStateElement(state) }
            }
            AimiClockSource.beginRecording()
            tick.clockRecording = true
        } catch (_: Exception) {
            dropTick()
        }
    }

    /**
     * Ends the tick [beginTick] started and gives back its capture. Returns null when no tick is
     * being recorded, or when the capture had to be dropped.
     *
     * [rt] is the value `determine_basal` returned. The arguments of the tick are the copy that
     * [recordTick] kept before the tick. They go into [AimiReplayCapture.fullArguments] with every
     * field, and into [AimiReplayCapture.arguments] in the version 1 shape.
     * [kineticsView] and [extraDebug] are the values that were passed to `determine_basal`. They
     * are kept as reads with the seam [AIMI_SEAM_ARGUMENT], at the start of [AimiReplayCapture.reads].
     * [tickEffects] is the list of effects `determine_basal` returned for this tick (`AimiTickOutcome.effects`).
     */
    fun endTick(
        preferences: Preferences,
        kineticsView: InsulinKineticsView?,
        extraDebug: String,
        rt: RT,
        tickEffects: List<AimiTickEffectWire>,
    ): AimiReplayCapture? {
        if (openTick == null) return null
        try {
            val detached = detach() ?: return null
            val log = detached.log
            val arguments = detached.tick.arguments
            if (log == null || arguments == null || detached.tick.failed || detached.tick.thread != aimiCurrentThread()) {
                failures.fetchAndAdd(1)
                return null
            }
            val index = tickIndex
            val capture = AimiReplayCapture(
                sessionId = sessionId,
                tickIndex = index,
                ticksSinceEngineCreated = detached.tick.seams.ticksSinceEngineCreated,
                zoneId = detached.tick.zoneId,
                arguments = AimiParityCaptureBuilder.buildCapture(
                    generation = index.toLong(),
                    glucoseStatusAimi = arguments.glucoseStatus,
                    currentTemp = arguments.currentTemp,
                    iobArray = arguments.iobArray.toTypedArray(),
                    profile = arguments.profile,
                    autosensResult = arguments.autosens,
                    mealData = arguments.mealData,
                    microBolusAllowed = arguments.microBolusAllowed,
                    currentTime = arguments.currentTime,
                    flatBGsDetected = arguments.flatBGsDetected,
                    dynIsfMode = arguments.dynIsfMode,
                    pkpdIobDataArray = arguments.pkpdIobArray?.toTypedArray(),
                    effectiveDiaHours = arguments.effectiveDiaHours,
                    effectivePeakMinutes = arguments.effectivePeakMinutes,
                    rt = rt,
                    tickIndex = index,
                ),
                preferencesBefore = detached.tick.preferencesBefore,
                preferencesAfter = dumpAimiPreferences(preferences, detached.tick.today),
                clockReads = detached.clockReads,
                reads = shortenRepeatedReads(argumentReads(kineticsView, extraDebug) + log.reads),
                effects = log.effects,
                result = rt,
                dateUtilReads = log.dateUtilReads,
                fullArguments = arguments,
                tickEffects = tickEffects,
                uamCalls = detached.tick.uamCalls?.toList(),
            )
            tickIndex = index + 1
            return capture
        } catch (_: Exception) {
            dropTick()
            return null
        }
    }

    /**
     * Stops the recording of a tick that did not end well, and builds nothing. Does nothing when
     * no tick is being recorded. Never throws.
     */
    fun abortTick() {
        if (openTick == null) return
        try {
            detach()
        } catch (_: Exception) {
            // Nothing more can be done here, and the dose path must not see this.
        }
    }

    /**
     * Counts one failure of the recorder and stops the recording of the open tick, if there is one.
     * Not private only because the inline [recordTick] calls it.
     */
    fun dropTick() {
        failures.fetchAndAdd(1)
        abortTick()
    }

    /**
     * Takes everything back from the engine: ends the clock recording, removes every observer and
     * closes the read log. Each step runs even when a step before it failed, so a failure cannot
     * leave the recording on.
     */
    private fun detach(): DetachedTick? {
        val tick = openTick ?: return null
        openTick = null
        val clockReads = attempt(tick, emptyList()) {
            if (tick.clockRecording) AimiClockSource.endRecording() else emptyList()
        }
        for (cache in tick.seams.caches) attempt(tick, Unit) { cache.observe(null) }
        attempt(tick, Unit) { tick.seams.invocationCaches.observe(null) }
        val log = attempt<AimiTickLog?>(tick, null) { tick.seams.readLog.endTick() }
        return DetachedTick(tick, clockReads, log)
    }

    /** Runs [step]. When it throws, marks [tick] as failed and gives [fallback]. */
    private inline fun <T> attempt(tick: OpenTick, fallback: T, step: () -> T): T =
        try {
            step()
        } catch (_: Exception) {
            tick.failed = true
            fallback
        }

    /** A function with its own type parameter, so that it can be called with a cache of any value type. */
    private fun <T> observeCache(cache: AimiSingleFlightCache<T>, tick: OpenTick) {
        cache.observe { name, value -> tick.addRead(AIMI_SEAM_CACHE, name) { replayValueElement(value) } }
    }

    private fun argumentReads(kineticsView: InsulinKineticsView?, extraDebug: String): List<AimiRecordedRead> = listOf(
        AimiRecordedRead(AIMI_SEAM_ARGUMENT, "extraDebug", emptyList(), JsonPrimitive(extraDebug)),
        AimiRecordedRead(AIMI_SEAM_ARGUMENT, "kinetics_view", emptyList(), kineticsViewElement(kineticsView)),
    )
}

/**
 * A value a cache handed out, as JSON.
 *
 * Numbers, booleans and texts are written as they are. A database or statistics record is written
 * with its type of `AimiReplayDtos.kt`. A list is written item by item, and a `LongSparseArray` as
 * a list of `key` and `value` pairs, the same shape as [AimiTddEntryDto] and [AimiTirEntryDto].
 *
 * A value of any other type has no transfer type yet. It is written as its `toString()` text
 * inside a JSON string, which can be read by a person but cannot be turned back into the value.
 * Of the cache values of the tick only the effective profile is still written this way.
 */
internal fun replayValueElement(value: Any?): JsonElement =
    when (value) {
        null                 -> JsonNull
        is Boolean           -> JsonPrimitive(value)
        is Number            -> JsonPrimitive(value)
        is String            -> JsonPrimitive(value)
        is BS                -> replayJsonElement(AimiBolusDto.serializer(), value.toReplayDto())
        is TB                -> replayJsonElement(AimiTemporaryBasalDto.serializer(), value.toReplayDto())
        is CA                -> replayJsonElement(AimiCarbsDto.serializer(), value.toReplayDto())
        is TE                -> replayJsonElement(AimiTherapyEventDto.serializer(), value.toReplayDto())
        is UE                -> replayJsonElement(AimiUserEntryDto.serializer(), value.toReplayDto())
        is HR                -> replayJsonElement(AimiHeartRateDto.serializer(), value.toReplayDto())
        is SC                -> replayJsonElement(AimiStepsCountDto.serializer(), value.toReplayDto())
        is GV                -> replayJsonElement(AimiGlucoseValueDto.serializer(), value.toReplayDto())
        is TDD               -> replayJsonElement(AimiTotalDailyDoseDto.serializer(), value.toReplayDto())
        is AverageTDD        -> replayJsonElement(AimiAverageTddDto.serializer(), value.toReplayDto())
        is TIR               -> replayJsonElement(AimiTirDto.serializer(), value.toReplayDto())
        is DetermineBasalaimiSMB2.TirWarmupSnapshot -> replayJsonElement(AimiTirWarmupDto.serializer(), value.toReplayDto())
        is DetermineBasalaimiSMB2.CarbContextSnapshot -> replayJsonElement(AimiCarbContextDto.serializer(), value.toReplayDto())
        is PhaseSpaceState   -> replayJsonElement(AimiPhaseSpaceStateDto.serializer(), value.toReplayDto())
        is List<*>         -> JsonArray(value.map { replayValueElement(it) })
        is LongSparseArray<*> -> JsonArray(
            (0 until value.size()).map { index ->
                JsonObject(mapOf("key" to JsonPrimitive(value.keyAt(index)), "value" to replayValueElement(value.valueAt(index))))
            }
        )

        else                 -> JsonPrimitive(value.toString())
    }

/**
 * A state the per-tick statistics caches handed out, as a JSON object. `state` is `Fresh`, `Stale`
 * or `Missing`. A fresh or stale state has `ageMs` and `value` (see [replayValueElement]); a
 * missing state has `reason`.
 */
internal fun replayStateElement(state: AsyncDataState<*>): JsonElement =
    when (state) {
        is AsyncDataState.Fresh<*> -> stateWithValue("Fresh", state.ageMs, state.value)
        is AsyncDataState.Stale<*> -> stateWithValue("Stale", state.ageMs, state.value)
        is AsyncDataState.Missing  -> JsonObject(mapOf("state" to JsonPrimitive("Missing"), "reason" to JsonPrimitive(state.reason)))
    }

private fun stateWithValue(name: String, ageMs: Long, value: Any?): JsonElement =
    JsonObject(mapOf("state" to JsonPrimitive(name), "ageMs" to JsonPrimitive(ageMs), "value" to replayValueElement(value)))

/**
 * The `kinetics_view` argument of `determine_basal` as a JSON object, or JSON `null` when the
 * caller passed none.
 *
 * Written are the parts that are plain numbers, texts or IOB arrays: `effective`,
 * `targetEffective`, `noContextEffective`, `contextReason`, `activity`,
 * `predictionUsesLearnedKinetics`, `governorsDosed`, `accountingIobArray` and
 * `predictionIobArray`.
 *
 * Not written, because they have no transfer type yet: `structural`, `learning`, `peakGovernor`,
 * `diaGovernor` and `learningTrace`.
 */
internal fun kineticsViewElement(view: InsulinKineticsView?): JsonElement {
    if (view == null) return JsonNull
    return JsonObject(
        mapOf(
            "effective" to kineticsElement(view.effective),
            "targetEffective" to kineticsElement(view.targetEffective),
            "noContextEffective" to kineticsElement(view.noContextEffective),
            "contextReason" to JsonPrimitive(view.contextReason),
            "activity" to JsonObject(
                mapOf(
                    "tailFraction" to JsonPrimitive(view.activity.tailFraction),
                    "stage" to JsonPrimitive(view.activity.stage),
                    "relativeActivity" to JsonPrimitive(view.activity.relativeActivity),
                )
            ),
            "predictionUsesLearnedKinetics" to JsonPrimitive(view.predictionUsesLearnedKinetics),
            "governorsDosed" to JsonPrimitive(view.governorsDosed),
            "accountingIobArray" to replayJsonElement(ListSerializer(IobTotal.serializer()), view.accountingIobArray.toList()),
            "predictionIobArray" to replayJsonElement(ListSerializer(IobTotal.serializer()), view.predictionIobArray.toList()),
        )
    )
}

private fun kineticsElement(kinetics: EffectiveKinetics): JsonElement =
    JsonObject(
        mapOf(
            "diaHours" to JsonPrimitive(kinetics.diaHours),
            "peakMinutes" to JsonPrimitive(kinetics.peakMinutes),
            "profileDiaHours" to JsonPrimitive(kinetics.profileDiaHours),
            "profilePeakMinutes" to JsonPrimitive(kinetics.profilePeakMinutes),
        )
    )
