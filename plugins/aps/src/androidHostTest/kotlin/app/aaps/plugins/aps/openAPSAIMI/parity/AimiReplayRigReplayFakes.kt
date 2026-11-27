package app.aaps.plugins.aps.openAPSAIMI.parity

import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.AverageTDD
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.TDD
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.stats.TIR
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.stats.TirCalculator
import app.aaps.plugins.aps.openAPSAIMI.AimiBgFeatures
import app.aaps.plugins.aps.openAPSAIMI.GlucoseStatusCalculatorAimi
import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import org.mockito.invocation.InvocationOnMock
import java.util.Collections
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** Thrown by the replay fakes when the replayed code asks for something the capture cannot answer. */
internal class UnrecordedRead(val seam: String, val method: String, val arguments: List<String>) :
    IllegalStateException("The replay has no recorded answer for $seam.$method(${arguments.joinToString()})")

/**
 * One read the replay could not answer from the capture.
 *
 * @property onTickThread false when the read came from a background thread, so not from the tick itself.
 */
internal data class AimiUnrecordedRead(val seam: String, val method: String, val arguments: List<String>, val onTickThread: Boolean) {

    /** The seam and the function, without the arguments: the arguments hold times that change from tick to tick. */
    val place: String
        get() = "$seam.$method"
}

/** Reads a value of type [T] from JSON of the replay format. */
internal fun <T> replayDecode(serializer: KSerializer<T>, element: JsonElement): T = aimiReplayJson.decodeFromJsonElement(serializer, element)

/** Reads a list of transfer objects and turns each into its model with [toModel]. */
internal fun <D, M> replayDecodeList(serializer: KSerializer<D>, element: JsonElement, toModel: (D) -> M): List<M> =
    replayDecode(ListSerializer(serializer), element).map(toModel)

/** Reads one transfer object, or null for JSON `null`. */
internal fun <D, M> replayDecodeOrNull(serializer: KSerializer<D>, element: JsonElement, toModel: (D) -> M): M? =
    if (element is JsonNull) null else toModel(replayDecode(serializer, element))

/**
 * The recorded reads of one tick, ready to be asked again.
 *
 * A read is found by its seam, its function name and its argument texts. When the tick made the
 * same read more than once, the answers are given back in the recorded order.
 *
 * A read that is not in the capture is noted, see [drainUnrecorded], and then an [UnrecordedRead]
 * is thrown.
 */
internal class ReplayReads(private val gate: RigGate) {

    private val answers = mutableMapOf<String, ArrayDeque<JsonElement>>()
    private val missing = Collections.synchronizedList(mutableListOf<AimiUnrecordedRead>())

    private fun key(seam: String, method: String, arguments: List<String>): String = "$seam|$method|${arguments.joinToString("|")}"

    /** Forgets the reads of the tick before and takes the reads of [capture]. */
    @Synchronized
    fun load(capture: AimiReplayCapture) {
        answers.clear()
        for (read in capture.reads) answers.getOrPut(key(read.seam, read.method, read.arguments)) { ArrayDeque() }.addLast(read.result)
    }

    /** The recorded database and calculator reads the replayed tick did not ask for, each as `seam.method`. */
    @Synchronized
    fun unused(): List<String> = answers.entries
        .filter { (key, _) -> !key.startsWith("$AIMI_SEAM_CACHE|") && !key.startsWith("$AIMI_SEAM_INVOCATION_CACHE|") && !key.startsWith("$AIMI_SEAM_ARGUMENT|") }
        .flatMap { (key, left) -> List(left.size) { key.split("|").take(2).joinToString(".") } }
        .sorted()

    /** Gives the unrecorded reads noted so far and forgets them. */
    fun drainUnrecorded(): List<AimiUnrecordedRead> = synchronized(missing) {
        val result = missing.toList()
        missing.clear()
        result
    }

    @Synchronized
    private fun take(seam: String, method: String, arguments: List<String>): JsonElement? =
        answers[key(seam, method, arguments)]?.removeFirstOrNull()

    /** Notes a read that the capture cannot answer, and throws [UnrecordedRead]. */
    fun unrecorded(seam: String, method: String, arguments: List<String>): Nothing {
        missing += AimiUnrecordedRead(seam, method, arguments, gate.onTickThread)
        throw UnrecordedRead(seam, method, arguments)
    }

    /** The recorded answer of a read, turned back into its value with [decode]. */
    fun <T> answer(seam: String, method: String, arguments: List<String>, decode: (JsonElement) -> T): T {
        val element = take(seam, method, arguments) ?: unrecorded(seam, method, arguments)
        if (element is JsonObject && element.containsKey(AIMI_READ_THROWN_KEY)) {
            // The real call threw while it was recorded, so the replayed call throws too.
            throw IllegalStateException("recorded read threw: ${element[AIMI_READ_THROWN_KEY]}")
        }
        return decode(element)
    }
}

/** How each recorded function of `RecordingPersistenceLayer` gets its value back from JSON. */
private val PERSISTENCE_DECODERS: Map<String, (JsonElement) -> Any?> = mapOf(
    "getNewestBolus" to { element -> replayDecodeOrNull(AimiBolusDto.serializer(), element) { it.toModel() } },
    "getNewestBolusOfType" to { element -> replayDecodeOrNull(AimiBolusDto.serializer(), element) { it.toModel() } },
    "getBolusesFromTime" to { element -> replayDecodeList(AimiBolusDto.serializer(), element) { it.toModel() } },
    "getBolusesFromTimeToTime" to { element -> replayDecodeList(AimiBolusDto.serializer(), element) { it.toModel() } },
    "getCarbsFromTimeToTimeExpanded" to { element -> replayDecodeList(AimiCarbsDto.serializer(), element) { it.toModel() } },
    "getBgReadingsDataFromTimeToTime" to { element -> replayDecodeList(AimiGlucoseValueDto.serializer(), element) { it.toModel() } },
    "getBgReadingsDataFromTime" to { element -> replayDecodeList(AimiGlucoseValueDto.serializer(), element) { it.toModel() } },
    "getTemporaryBasalsStartingFromTime" to { element -> replayDecodeList(AimiTemporaryBasalDto.serializer(), element) { it.toModel() } },
    "getTherapyEventDataFromTime" to { element -> replayDecodeList(AimiTherapyEventDto.serializer(), element) { it.toModel() } },
    "getHeartRatesFromTimeToTime" to { element -> replayDecodeList(AimiHeartRateDto.serializer(), element) { it.toModel() } },
    "getUserEntryDataFromTime" to { element -> replayDecodeList(AimiUserEntryDto.serializer(), element) { it.toModel() } },
    "getStepsCountFromTimeToTime" to { element -> replayDecodeList(AimiStepsCountDto.serializer(), element) { it.toModel() } },
    "getLastStepsCountFromTimeToTime" to { element -> replayDecodeOrNull(AimiStepsCountDto.serializer(), element) { it.toModel() } },
    "getMostRecentCarbByDate" to { element -> replayDecode(Long.serializer().nullable, element) },
    "getMostRecentCarbAmount" to { element -> replayDecode(Double.serializer().nullable, element) },
    "getFutureCob" to { element -> replayDecode(Double.serializer(), element) },
)

/** The four writes `RecordingPersistenceLayer` records, each with the same argument texts as there. */
private fun persistenceEffectArguments(method: String, arguments: List<Any?>): List<String>? =
    when (method) {
        "deleteLastEventMatchingKeyword"  -> listOf(arguments[0].toString())
        "invalidateTherapyEventsWithNote" -> arguments.map { if (it is Enum<*>) it.name else it.toString() }
        "insertOrUpdateTherapyEvent"      -> listOf(aimiReplayJson.encodeToString(AimiTherapyEventDto.serializer(), (arguments[0] as TE).toReplayDto()))
        "insertOrUpdateStepsCount"        -> listOf(aimiReplayJson.encodeToString(AimiStepsCountDto.serializer(), (arguments[0] as SC).toReplayDto()))
        else                              -> null
    }

/**
 * The database of a replay. It reads nothing: every read is answered from [reads], by function
 * name and arguments, and a read that the capture does not hold is an unrecorded read. The four
 * recorded writes are noted, see [drainEffects], and do nothing more.
 */
internal class ReplayPersistenceLayer(private val reads: ReplayReads, gate: RigGate) {

    private val writes = Collections.synchronizedList(mutableListOf<AimiRecordedEffect>())

    val layer: PersistenceLayer = rigFake(PersistenceLayer::class.java, gate) { invocation -> answer(invocation) }

    /** Gives the writes noted so far, in order, and forgets them. */
    fun drainEffects(): List<AimiRecordedEffect> = synchronized(writes) {
        val result = writes.toList()
        writes.clear()
        result
    }

    private fun answer(invocation: InvocationOnMock): Any? {
        val method = invocation.method.name
        val arguments = invocation.callArguments()
        val effectArguments = persistenceEffectArguments(method, arguments)
        if (effectArguments != null) {
            writes += AimiRecordedEffect(AIMI_SEAM_PERSISTENCE_LAYER, method, effectArguments)
            return NO_RIG_ANSWER
        }
        val texts = arguments.map { if (it is Enum<*>) it.name else it.toString() }
        val decode = PERSISTENCE_DECODERS[method] ?: reads.unrecorded(AIMI_SEAM_PERSISTENCE_LAYER, method, texts)
        return reads.answer(AIMI_SEAM_PERSISTENCE_LAYER, method, texts, decode)
    }
}

/**
 * The glucose calculator of a replay. It calculates nothing: the four functions the tick calls are
 * answered from [reads], and any other call is an unrecorded read. See [ReplayPersistenceLayer].
 */
internal class ReplayGlucoseCalculator(private val reads: ReplayReads, gate: RigGate) {

    val calculator: GlucoseStatusCalculatorAimi = rigFake(GlucoseStatusCalculatorAimi::class.java, gate) { invocation -> answer(invocation) }

    private fun answer(invocation: InvocationOnMock): Any? {
        val method = invocation.method.name
        val arguments = invocation.callArguments().map { it.toString() }
        return when (method) {
            "compute"                        -> reads.answer(AIMI_SEAM_GLUCOSE_CALCULATOR, method, arguments) { element ->
                replayDecode(AimiGlucosePackDto.serializer(), element).toModel()
            }

            "getAimiFeatures"                -> reads.answer<AimiBgFeatures?>(AIMI_SEAM_GLUCOSE_CALCULATOR, method, arguments) { element ->
                replayDecodeOrNull(AimiBgFeaturesDto.serializer(), element) { it.toModel() }
            }

            "getRecentGlucose"               -> reads.answer(AIMI_SEAM_GLUCOSE_CALCULATOR, method, arguments) { element ->
                replayDecode(ListSerializer(Float.serializer()), element)
            }

            "getBucketedGlucoseSinceMinutes" -> reads.answer<List<TimestampedBgSample>>(AIMI_SEAM_GLUCOSE_CALCULATOR, method, arguments) { element ->
                replayDecodeList(AimiTimedGlucoseDto.serializer(), element) { it.toModel() }
            }

            else                             -> reads.unrecorded(AIMI_SEAM_GLUCOSE_CALCULATOR, method, arguments)
        }
    }
}

/** The dose statistics of a replay, answered from the capture. See [ReplayPersistenceLayer]. */
internal class ReplayTddCalculator(private val reads: ReplayReads, private val gate: RigGate) : TddCalculator {

    private fun arrayOrNull(element: JsonElement): LongSparseArray<TDD>? =
        if (element is JsonNull) null else replayDecode(ListSerializer(AimiTddEntryDto.serializer()), element).toTddSparseArray()

    private fun doseOrNull(element: JsonElement): TDD? = replayDecodeOrNull(AimiTotalDailyDoseDto.serializer(), element) { it.toModel() }

    private fun <T> read(context: CoroutineContext?, method: String, arguments: List<String>, decode: (JsonElement) -> T?): T? =
        gate.pass(context) { reads.answer(AIMI_SEAM_TDD_CALCULATOR, method, arguments, decode) }

    private fun notRecorded(context: CoroutineContext?, method: String, arguments: List<String>): Nothing =
        gate.pass(context) { reads.unrecorded(AIMI_SEAM_TDD_CALCULATOR, method, arguments) }

    override suspend fun calculate(days: Long, allowMissingDays: Boolean): LongSparseArray<TDD>? =
        read(coroutineContext, "calculate", listOf(days.toString(), allowMissingDays.toString())) { arrayOrNull(it) }

    override suspend fun calculateToday(): TDD? = read(coroutineContext, "calculateToday", emptyList()) { doseOrNull(it) }

    override suspend fun calculateDaily(startHours: Long, endHours: Long): TDD? =
        read(coroutineContext, "calculateDaily", listOf(startHours.toString(), endHours.toString())) { doseOrNull(it) }

    override fun averageTDD(tdds: LongSparseArray<TDD>?): AverageTDD? {
        val argument = if (tdds == null) JsonNull else replayJsonElement(ListSerializer(AimiTddEntryDto.serializer()), tdds.toTddEntryDtos())
        return read(null, "averageTDD", listOf(argument.toString())) { element ->
            replayDecodeOrNull(AimiAverageTddDto.serializer(), element) { it.toModel() }
        }
    }

    // The recorder does not record the four functions below, because the AIMI package does not call them.

    override suspend fun calculate(timestamp: Long, days: Long, allowMissingDays: Boolean): LongSparseArray<TDD>? =
        notRecorded(coroutineContext, "calculate", listOf(timestamp.toString(), days.toString(), allowMissingDays.toString()))

    override suspend fun calculateDaily(timestamp: Long, startHours: Long, endHours: Long): TDD? =
        notRecorded(coroutineContext, "calculateDaily", listOf(timestamp.toString(), startHours.toString(), endHours.toString()))

    override suspend fun calculateInterval(startTime: Long, endTime: Long, allowMissingData: Boolean): TDD? =
        notRecorded(coroutineContext, "calculateInterval", listOf(startTime.toString(), endTime.toString(), allowMissingData.toString()))

    override suspend fun calculateIntervalWithCachedDays(startTime: Long, endTime: Long, allowMissingData: Boolean): TDD? =
        notRecorded(coroutineContext, "calculateIntervalWithCachedDays", listOf(startTime.toString(), endTime.toString(), allowMissingData.toString()))
}

/** The time-in-range statistics of a replay, answered from the capture. See [ReplayPersistenceLayer]. */
internal class ReplayTirCalculator(private val reads: ReplayReads, private val gate: RigGate) : TirCalculator {

    private fun array(element: JsonElement): LongSparseArray<TIR> =
        replayDecode(ListSerializer(AimiTirEntryDto.serializer()), element).toTirSparseArray()

    private fun arrayText(tirs: LongSparseArray<TIR>): String =
        replayJsonElement(ListSerializer(AimiTirEntryDto.serializer()), tirs.toTirEntryDtos()).toString()

    private fun readArray(context: CoroutineContext?, method: String, arguments: List<String>): LongSparseArray<TIR> =
        gate.pass(context) { reads.answer(AIMI_SEAM_TIR_CALCULATOR, method, arguments) { array(it) } }

    override suspend fun calculate(days: Long, lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> =
        readArray(coroutineContext, "calculate", listOf(days.toString(), lowMgdl.toString(), highMgdl.toString()))

    override fun averageTIR(tirs: LongSparseArray<TIR>): TIR = gate.pass(null) {
        reads.answer<TIR>(AIMI_SEAM_TIR_CALCULATOR, "averageTIR", listOf(arrayText(tirs))) { element ->
            replayDecode(AimiTirDto.serializer(), element).toModel()
        }
    }

    override fun calculateHour(lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> =
        readArray(null, "calculateHour", listOf(lowMgdl.toString(), highMgdl.toString()))

    override fun calculateDaily(lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> =
        readArray(null, "calculateDaily", listOf(lowMgdl.toString(), highMgdl.toString()))
}
