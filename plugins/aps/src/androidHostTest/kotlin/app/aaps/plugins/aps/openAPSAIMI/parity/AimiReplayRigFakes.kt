package app.aaps.plugins.aps.openAPSAIMI.parity

import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.AverageTDD
import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.TDD
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.db.PersistenceLayer.TransactionResult
import app.aaps.core.interfaces.stats.TIR
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.stats.TirCalculator
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoOrchestrator
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoSessionStatus
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiKeyValueCache
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import org.mockito.Mockito.mock
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import java.lang.reflect.Method
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.reflect.jvm.kotlinFunction

/**
 * Keeps the background reads of a tick apart from the tick itself, so that two runs of one
 * scenario do the same thing.
 *
 * The caches of the engine load their values on background threads, and the tick never waits for
 * them: it takes the value of an earlier load. On a phone a load ends long before the next tick,
 * 5 minutes later. In a test the next tick starts at once, and a load could end before, during or
 * after it. So every fake of the rig goes through [pass]: while a tick runs, a call from another
 * thread waits there until the tick is over. The rig then lets the loads finish before it starts
 * the next tick. A value loaded during tick N is so always seen first by tick N + 1, as on a phone.
 */
internal class RigGate {

    private val lock = ReentrantLock()
    private val opened = lock.newCondition()
    private val busy = AtomicInteger(0)

    /** The thread of the running tick, or null between two ticks. */
    @Volatile
    private var tickThread: Thread? = null

    /**
     * Set when a tick waited for one of its own background reads, with the place where the tick
     * stood. The rig cannot keep such a read apart from the tick, so it stops the session.
     */
    @Volatile
    var blockedTick: String? = null
        private set

    /** Number of fake calls that are waiting or being answered right now. */
    val busyCalls: Int
        get() = busy.get()

    /** True on a thread that answers a call the tick waits for, see [waitedForByTick]. */
    private val answeringForTick = ThreadLocal<Boolean>()

    /**
     * True when the calling thread runs the tick, or answers a call that the tick waits for on
     * another thread.
     */
    val onTickThread: Boolean
        get() = tickThread === Thread.currentThread() || answeringForTick.get() == true

    fun closeForTickOn(thread: Thread) {
        lock.withLock { tickThread = thread }
    }

    fun open() {
        lock.withLock {
            tickThread = null
            opened.signalAll()
        }
    }

    /**
     * True when the coroutine of [context] was started by a `runBlocking` call of the tick thread.
     * The tick waits for such a coroutine, also when it runs on another thread, so its calls are
     * calls of the tick. The deletes after a stop note are such calls
     * (`DetermineBasalaimiSMB2.deleteModeNotesOnStop`): `runBlocking(aapsIoDispatcher)`.
     *
     * The thread a `runBlocking` call blocks is a private field of the coroutines library, so it
     * is read by reflection. When the library changes that, this answers false, and the gate then
     * reports a blocked tick instead of going wrong without a word.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun waitedForByTick(context: CoroutineContext, tick: Thread): Boolean {
        var job = context[Job] ?: return false
        while (true) job = job.parent ?: break
        if (job.javaClass.name != BLOCKING_COROUTINE_CLASS) return false
        return try {
            val field = job.javaClass.getDeclaredField("blockedThread")
            field.isAccessible = true
            field.get(job) === tick
        } catch (_: ReflectiveOperationException) {
            false
        }
    }

    /**
     * Runs [answer] at once when the call belongs to the tick, and after the end of the tick when
     * it comes from a background load.
     *
     * A call belongs to the tick when it is made on the tick thread or in a coroutine the tick
     * waits for. A call with no [context] is a call of a function that does not suspend. On
     * another thread the gate cannot tell where such a call comes from, so it is let through.
     *
     * @param context the coroutine context of a suspend call, or null for a function that does not suspend.
     */
    fun <T> pass(context: CoroutineContext?, answer: () -> T): T {
        busy.incrementAndGet()
        try {
            val forTick = lock.withLock {
                var leftNanos = TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
                var belongsToTick = false
                while (true) {
                    val tick = tickThread ?: break
                    if (tick === Thread.currentThread() || context == null) break
                    if (waitedForByTick(context, tick)) {
                        belongsToTick = true
                        break
                    }
                    if (leftNanos <= 0) {
                        val message = "replay rig: a background read waited $WAIT_SECONDS s for the tick to end, so the tick waits for a background read. " +
                            "The tick is at:\n" + tick.stackTrace.take(STACK_FRAMES).joinToString("\n") { "    $it" }
                        if (blockedTick == null) blockedTick = message
                        error(message)
                    }
                    leftNanos = opened.awaitNanos(leftNanos)
                }
                belongsToTick
            }
            if (!forTick) return answer()
            answeringForTick.set(true)
            try {
                return answer()
            } finally {
                answeringForTick.remove()
            }
        } finally {
            busy.decrementAndGet()
        }
    }

    private companion object {

        const val WAIT_SECONDS = 5L
        const val STACK_FRAMES = 16
        const val BLOCKING_COROUTINE_CLASS = "kotlinx.coroutines.BlockingCoroutine"
    }
}

/**
 * The wall clock of a recorded scenario, for `AimiClockSource.overrideSource`.
 *
 * The tick thread gets the time of the tick plus one millisecond per read, so time moves a little
 * inside a tick and two runs get the same values. Every other thread gets the time of the tick.
 */
internal class RigClock {

    @Volatile
    private var tickThread: Thread? = null

    /** The time of the tick that runs now, or of the last one. */
    @Volatile
    var tickTimeMs: Long = 0L
        private set

    private var readsInTick = 0
    private var dateUtilReadsInTick = 0
    private val callersInTick = mutableListOf<String>()
    private val wallClockCallersWithLine = mutableListOf<String>()
    private val dateUtilCallersInTick = mutableListOf<String>()
    private val collaboratorNowCallersInTick = mutableListOf<String>()

    fun startTick(timeMs: Long) {
        tickThread = Thread.currentThread()
        tickTimeMs = timeMs
        readsInTick = 0
        dateUtilReadsInTick = 0
        callersInTick.clear()
        wallClockCallersWithLine.clear()
        dateUtilCallersInTick.clear()
        collaboratorNowCallersInTick.clear()
    }

    /**
     * What `DateUtil.now()` answers to the engine itself. Like [read]: the tick thread gets the
     * time of the tick plus one millisecond per read, every other thread gets the time of the tick.
     */
    fun readDateUtil(): Long {
        if (Thread.currentThread() !== tickThread) return tickTimeMs
        rigClockCaller(withLine = true)?.let { dateUtilCallersInTick += it }
        return tickTimeMs + dateUtilReadsInTick++
    }

    /**
     * What `DateUtil.now()` answers to a collaborator of the engine: the time of the tick, on every
     * thread. A read on the tick thread is noted for [timeReads].
     */
    fun readCollaboratorDateUtil(): Long {
        if (Thread.currentThread() === tickThread) rigClockCaller(withLine = true)?.let { collaboratorNowCallersInTick += it }
        return tickTimeMs
    }

    /** The places that asked for the clock on the tick thread since [startTick], in order. See [rigClockCaller]. */
    fun callers(): List<String> = callersInTick.toList()

    /** Every time read of the tick thread since [startTick], with the line of the caller. */
    fun timeReads(): RigTimeReads = RigTimeReads(
        wallClock = wallClockCallersWithLine.toList(),
        engineDateUtil = dateUtilCallersInTick.toList(),
        collaboratorDateUtil = collaboratorNowCallersInTick.toList(),
    )

    fun read(): Long {
        if (Thread.currentThread() !== tickThread) return tickTimeMs
        rigClockCaller()?.let { callersInTick += it }
        rigClockCaller(withLine = true)?.let { wallClockCallersWithLine += it }
        return tickTimeMs + readsInTick++
    }
}

/**
 * The `DateUtil` the rig gives to the engine itself. Every call goes to [shared], the `DateUtil`
 * of the collaborators, but [now]: the engine gets its own values, which the recorder records.
 */
internal class RigEngineDateUtil(shared: DateUtil, private val nowOfEngine: () -> Long) : DateUtil by shared {

    override fun now(): Long = nowOfEngine()
}

/**
 * What `DateUtil.now()` answers to the engine in a replay: on the tick thread the recorded values,
 * in order. When the list runs out the last value is given again and the read is counted in
 * [extraReads]. Another thread gets the time of the tick and is counted in [otherThreadReads].
 */
internal class ReplayDateUtilClock(firstTickTimeMs: Long) {

    @Volatile
    private var tickThread: Thread? = null

    @Volatile
    private var values: List<Long> = emptyList()
    private var next = 0
    private val otherThreads = AtomicInteger(0)

    /** The time of the tick that runs now, or of the last one. */
    @Volatile
    var tickTimeMs: Long = firstTickTimeMs
        private set

    /** Reads of the tick thread after the recorded list ran out, since [startTick]. */
    @Volatile
    var extraReads = 0
        private set

    /** All reads of the tick thread since [startTick]. */
    val tickThreadReads: Int
        get() = next + extraReads

    /** Reads other threads made between [startTick] and [endTick]. */
    val otherThreadReads: Int
        get() = otherThreads.get()

    fun startTick(recorded: List<Long>, timeMs: Long) {
        values = recorded
        next = 0
        extraReads = 0
        otherThreads.set(0)
        tickTimeMs = timeMs
        tickThread = Thread.currentThread()
    }

    fun endTick() {
        tickThread = null
    }

    fun read(): Long {
        val tick = tickThread ?: return tickTimeMs
        if (Thread.currentThread() !== tick) {
            otherThreads.incrementAndGet()
            return tickTimeMs
        }
        if (next < values.size) return values[next++]
        extraReads += 1
        return values.lastOrNull() ?: tickTimeMs
    }
}

private const val AIMI_PACKAGE = "app.aaps.plugins.aps.openAPSAIMI"

/**
 * The place in the AIMI code that asks for the wall clock right now, as `Class.function`: the
 * first frame of the call stack that is in the AIMI package and is not the clock or the rig.
 *
 * Null for a read inside `AimiClockSource.untracked`: a clock recording does not keep such a read.
 * Only for telling which read differs when a replay reads the clock more or less often.
 */
internal fun rigClockCaller(withLine: Boolean = false): String? {
    val frames = Throwable().stackTrace
    if (frames.any { it.className.endsWith(".AimiClockSource") && it.methodName == "untracked" }) return null
    val callers = frames.filter { frame ->
        frame.className.startsWith(AIMI_PACKAGE) && !frame.className.startsWith("$AIMI_PACKAGE.parity.") &&
            !frame.className.contains("AimiWallClock") && !frame.className.contains("AimiClockSource")
    }
    val caller = callers.firstOrNull() ?: return "(outside AIMI)"
    fun name(frame: StackTraceElement): String = "${frame.className.substringAfterLast('.')}.${frame.methodName.substringBefore('$')}"
    if (!withLine) return name(caller)
    // With the line, and with the caller of the caller: a read is often made by a small helper.
    return callers.take(2).joinToString(" < ") { "${name(it)}:${it.lineNumber}" }
}

/**
 * The time reads the tick thread made in one tick, each as the place that asked, with its line and
 * the place that called it (`Class.function:line < Class.function:line`), in order.
 *
 * @property wallClock reads of `aimiWallClockMs()`.
 * @property engineDateUtil reads of `DateUtil.now()` through the `dateUtil` of the engine.
 * @property collaboratorDateUtil reads of `DateUtil.now()` through the `DateUtil` of a collaborator.
 */
internal class RigTimeReads(
    val wallClock: List<String>,
    val engineDateUtil: List<String>,
    val collaboratorDateUtil: List<String>,
)

/** A fake gives this back when it has no own answer for a call. The call then gets [rigDefault]. */
internal val NO_RIG_ANSWER = Any()

/**
 * A neutral answer for [method], from its Kotlin return type: null when the type allows null, else
 * false, zero, an empty text or an empty collection. A function that returns another type that
 * cannot be null gets null all the same, and the caller then fails loudly at that place.
 */
internal fun rigDefault(method: Method): Any? {
    // A function that returns nothing and does not suspend: Mockito takes no value for it.
    if (method.returnType == Void.TYPE) return null
    val kotlinType = try {
        method.kotlinFunction?.returnType
    } catch (_: Throwable) {
        null
    }
    if (kotlinType != null) {
        if (kotlinType.isMarkedNullable) return null
        return when (kotlinType.classifier) {
            Boolean::class           -> false
            Int::class               -> 0
            Long::class              -> 0L
            Double::class            -> 0.0
            Float::class             -> 0f
            String::class            -> ""
            Unit::class              -> Unit
            List::class, Collection::class, Iterable::class -> emptyList<Any>()
            Set::class               -> emptySet<Any>()
            Map::class               -> emptyMap<Any, Any>()
            TransactionResult::class -> TransactionResult<Any>()
            else                     -> null
        }
    }
    return when (method.returnType) {
        java.lang.Boolean.TYPE -> false
        Integer.TYPE           -> 0
        java.lang.Long.TYPE    -> 0L
        java.lang.Double.TYPE  -> 0.0
        java.lang.Float.TYPE   -> 0f
        String::class.java     -> ""
        List::class.java       -> emptyList<Any>()
        else                   -> null
    }
}

/** The arguments of a call without the hidden last argument of a suspend function. */
internal fun InvocationOnMock.callArguments(): List<Any?> = arguments.filterNot { it is Continuation<*> }

/**
 * The coroutine context of a call to a suspend function of a fake, or null for a function that
 * does not suspend. Fails loudly when a suspend call shows no continuation: the gate would then
 * let a background load through without a word.
 */
private fun suspendContext(invocation: InvocationOnMock): CoroutineContext? {
    val continuation = (invocation.rawArguments.asList() + invocation.arguments.asList()).filterIsInstance<Continuation<*>>().lastOrNull()
    if (continuation != null) return continuation.context
    val suspends = invocation.method.parameterTypes.lastOrNull() == Continuation::class.java
    check(!suspends) { "replay rig: no continuation in the call of the suspend function ${invocation.method.name}" }
    return null
}

/**
 * A fake of [type] made with Mockito. Every call first goes through [gate], then to [answer]. When
 * [answer] gives [NO_RIG_ANSWER] the call gets [rigDefault].
 */
internal fun <T : Any> rigFake(type: Class<T>, gate: RigGate, answer: (InvocationOnMock) -> Any? = { NO_RIG_ANSWER }): T =
    mock(
        type,
        Answer { invocation ->
            when (invocation.method.name) {
                "equals"   -> invocation.arguments[0] === invocation.mock
                "hashCode" -> System.identityHashCode(invocation.mock)
                "toString" -> "rig fake of ${type.simpleName}"
                else       -> gate.pass(suspendContext(invocation)) {
                    val own = answer(invocation)
                    if (own === NO_RIG_ANSWER) rigDefault(invocation.method) else own
                }
            }
        },
    )

/**
 * A fake of [type] that must never be called: every call is noted in [calls] and then throws.
 *
 * The caller may catch the exception (the LLM check of TPO does), so the rig also looks at [calls]
 * after each tick and stops the session when the list is not empty.
 */
internal fun <T : Any> rigForbidden(type: Class<T>, calls: MutableList<String>): T =
    mock(
        type,
        Answer { invocation ->
            when (invocation.method.name) {
                "equals"   -> invocation.arguments[0] === invocation.mock
                "hashCode" -> System.identityHashCode(invocation.mock)
                "toString" -> "forbidden rig fake of ${type.simpleName}"
                else       -> {
                    calls += "${type.simpleName}.${invocation.method.name}"
                    error("replay rig: ${type.simpleName}.${invocation.method.name} must not be called, it needs a network")
                }
            }
        },
    )

/**
 * An [AimiKeyValueCache] in memory. The real TPO of the rig keeps its action history here. The tick
 * never reads that history back into a dose: it is for the screens.
 */
internal class RigKeyValueCache : AimiKeyValueCache {

    private val values = ConcurrentHashMap<String, Any>()

    private fun name(store: String, key: String): String = "$store/$key"

    /** Every text value of the cache, joined, for a check that looks for a word in it. */
    fun allText(): String = values.values.filterIsInstance<String>().joinToString("\n")

    override fun getString(store: String, key: String): String? = values[name(store, key)] as? String

    override fun putString(store: String, key: String, value: String): Boolean {
        values[name(store, key)] = value
        return true
    }

    override fun getLong(store: String, key: String, default: Long): Long = values[name(store, key)] as? Long ?: default

    override fun putLong(store: String, key: String, value: Long): Boolean {
        values[name(store, key)] = value
        return true
    }

    // An age test needs a clock. Nothing on the dose path asks for it, so it fails loudly.
    override fun isFresh(store: String, key: String, ttlMs: Long): Boolean = error("replay rig: AimiKeyValueCache.isFresh($store, $key) is not answered")
}

/**
 * The real TPO of a rig engine, with what the rig needs to watch it.
 *
 * @property orchestrator the real [TpoOrchestrator], built on the preferences and the storage of the session.
 */
internal class RigTpo(
    val orchestrator: TpoOrchestrator,
    private val history: RigKeyValueCache,
    private val aiServiceCalls: List<String>,
) {

    /**
     * The session TPO holds now, as one line for a report, or `no session`. The times are given as a
     * distance from [tickTimeMs], so the line is the same for every start time of a scenario.
     */
    fun sessionText(tickTimeMs: Long): String {
        val session = orchestrator.currentSession() ?: return "no session"
        val changes = session.overlay.entries.joinToString(", ") { (key, value) -> "$key ${session.baseline[key]} -> $value" }
        return "${session.packId.name} ${session.tier.name} ${session.status.name}, started at tick time ${signed(session.startedAtMs - tickTimeMs)} ms, " +
            "ends at tick time ${signed(session.expiresAtMs - tickTimeMs)} ms, reasons ${session.triggerReasonCodes}, changes [$changes], " +
            "keys of the user ${session.userOwnedKeys.sorted()}"
    }

    private fun signed(value: Long): String = if (value >= 0) "+$value" else value.toString()

    /**
     * Stops the session when TPO took the way of the LLM confirmation. That way ends on another
     * thread, some time after the tick, so two runs of one scenario would not give the same result.
     * A scenario in which a session may start must set `OApsAIMITpoLlmConfirmEnabled` to false.
     *
     * The way leaves one of three marks: a call of the AI service, a session that waits for the LLM,
     * or a line of the action history that the LLM branch writes.
     */
    fun checkNoLlmPath(where: String) {
        val calls = synchronized(aiServiceCalls) { aiServiceCalls.toList() }
        check(calls.isEmpty()) { "replay rig: $where called the AI service: $calls" }
        check(orchestrator.currentSession()?.status != TpoSessionStatus.PENDING_LLM) { "replay rig: $where left a TPO session that waits for the LLM. $HOW_TO_AVOID" }
        val historyText = history.allText()
        check(!historyText.contains("LLM confirmed") && !historyText.contains("TPO_LLM_VETO")) { "replay rig: in $where TPO asked for the LLM confirmation. $HOW_TO_AVOID" }
    }

    private companion object {

        const val HOW_TO_AVOID = "Set OApsAIMITpoLlmConfirmEnabled to false in the scenario."
    }
}

/** Notes the calls to the services that only have an effect outside the tick (notifications, alarms, reports). */
internal class RigSideEffects {

    private val calls = Collections.synchronizedList(mutableListOf<String>())

    fun add(service: String, method: String) {
        calls += "$service.$method"
    }

    /** Gives the calls noted so far, in order, and forgets them. */
    fun drain(): List<String> = synchronized(calls) {
        val result = calls.toList()
        calls.clear()
        result
    }
}

/** Answers the database reads of a recorded scenario. Only shows what exists at the time of the tick. */
internal class ScenarioDatabase(private val scenario: AimiReplayScenario, private val clock: RigClock) {

    private fun <T> ordered(items: List<T>, ascending: Boolean, time: (T) -> Long): List<T> =
        if (ascending) items.sortedBy(time) else items.sortedByDescending(time)

    private fun visibleBoluses(): List<BS> = scenario.boluses.filter { it.timestamp <= clock.tickTimeMs }

    private fun visibleEvents(): List<TE> = scenario.therapyEvents.filter { it.timestamp <= clock.tickTimeMs }

    /**
     * The glucose table of the IOB calculator at the time of the tick, newest first: the rows the
     * scenario gives, or else one row per reading.
     */
    fun bucketedGlucose(): List<InMemoryGlucoseValue> {
        val rows = scenario.bucketedRows
        if (rows != null) return rows.filter { it.timestamp <= clock.tickTimeMs }.sortedByDescending { it.timestamp }
        return scenario.glucose.filter { it.timestamp <= clock.tickTimeMs }.sortedByDescending { it.timestamp }
            .map { InMemoryGlucoseValue(timestamp = it.timestamp, value = it.value, trendArrow = it.trendArrow, sourceSensor = it.sourceSensor) }
    }

    fun answer(invocation: InvocationOnMock): Any? {
        val arguments = invocation.callArguments()
        return when (invocation.method.name) {
            "getBgReadingsDataFromTimeToTime" -> {
                val from = arguments[0] as Long
                val to = minOf(arguments[1] as Long, clock.tickTimeMs)
                ordered(scenario.glucose.filter { it.timestamp in from..to }, arguments[2] as Boolean) { it.timestamp }
            }

            "getBgReadingsDataFromTime"       -> {
                val from = arguments[0] as Long
                ordered(scenario.glucose.filter { it.timestamp in from..clock.tickTimeMs }, arguments[1] as Boolean) { it.timestamp }
            }

            "getBolusesFromTime"              ->
                ordered(visibleBoluses().filter { it.timestamp >= arguments[0] as Long }, arguments[1] as Boolean) { it.timestamp }

            "getBolusesFromTimeToTime"        ->
                ordered(visibleBoluses().filter { it.timestamp in (arguments[0] as Long)..(arguments[1] as Long) }, arguments[2] as Boolean) { it.timestamp }

            "getNewestBolus"                  -> visibleBoluses().maxByOrNull { it.timestamp }
            "getNewestBolusOfType"            -> visibleBoluses().filter { it.type == arguments[0] }.maxByOrNull { it.timestamp }
            "getTherapyEventDataFromTime"     -> {
                val from = arguments[0] as Long
                val type = arguments[1] as? TE.Type
                val ascending = arguments.last() as Boolean
                ordered(visibleEvents().filter { it.timestamp >= from && (type == null || it.type == type) }, ascending) { it.timestamp }
            }

            "getStepsCountFromTimeToTime"     -> visibleSteps(arguments[0] as Long, arguments[1] as Long)
            "getLastStepsCountFromTimeToTime" -> visibleSteps(arguments[0] as Long, arguments[1] as Long).maxByOrNull { it.timestamp }
            "getHeartRatesFromTimeToTime"     -> {
                val from = arguments[0] as Long
                val to = minOf(arguments[1] as Long, clock.tickTimeMs)
                scenario.heartRates.filter { it.timestamp in from..to }.sortedBy { it.timestamp }
            }

            else                              -> NO_RIG_ANSWER
        }
    }

    private fun visibleSteps(from: Long, to: Long): List<SC> =
        scenario.steps.filter { it.timestamp in from..minOf(to, clock.tickTimeMs) }.sortedBy { it.timestamp }
}

/** Answers the dose statistics of a recorded scenario: the same total for every day. */
internal class ScenarioTddCalculator(
    private val scenario: AimiReplayScenario,
    private val clock: RigClock,
    private val gate: RigGate,
) : TddCalculator {

    private fun days(days: Long): LongSparseArray<TDD> {
        val result = LongSparseArray<TDD>()
        for (day in 1..days) {
            val timestamp = clock.tickTimeMs - day * DAY_MS
            result.put(timestamp, AimiReplayScenarios.dailyDose(timestamp, scenario.dailyDoseU))
        }
        return result
    }

    private fun share(startHours: Long, endHours: Long): TDD =
        AimiReplayScenarios.dailyDose(clock.tickTimeMs, scenario.dailyDoseU * (endHours - startHours) / 24.0)

    override suspend fun calculate(timestamp: Long, days: Long, allowMissingDays: Boolean): LongSparseArray<TDD>? = gate.pass(coroutineContext) { days(days) }
    override suspend fun calculate(days: Long, allowMissingDays: Boolean): LongSparseArray<TDD>? = gate.pass(coroutineContext) { days(days) }
    override suspend fun calculateToday(): TDD? = gate.pass(coroutineContext) { share(-10, 0) }
    override suspend fun calculateDaily(startHours: Long, endHours: Long): TDD? = gate.pass(coroutineContext) { share(startHours, endHours) }
    override suspend fun calculateDaily(timestamp: Long, startHours: Long, endHours: Long): TDD? = gate.pass(coroutineContext) { share(startHours, endHours) }
    override suspend fun calculateInterval(startTime: Long, endTime: Long, allowMissingData: Boolean): TDD? =
        gate.pass(coroutineContext) { AimiReplayScenarios.dailyDose(startTime, scenario.dailyDoseU * (endTime - startTime) / DAY_MS) }

    override suspend fun calculateIntervalWithCachedDays(startTime: Long, endTime: Long, allowMissingData: Boolean): TDD? =
        calculateInterval(startTime, endTime, allowMissingData)

    override fun averageTDD(tdds: LongSparseArray<TDD>?): AverageTDD? = gate.pass(null) {
        if (tdds == null || tdds.size() == 0) {
            null
        } else {
            val total = (0 until tdds.size()).sumOf { tdds.valueAt(it).totalAmount } / tdds.size()
            AverageTDD(data = AimiReplayScenarios.dailyDose(clock.tickTimeMs, total), allDaysHaveCarbs = false)
        }
    }

    private companion object {

        const val DAY_MS = 86_400_000L
    }
}

/** Answers the time-in-range statistics of a recorded scenario: the same counts for every window. */
internal class ScenarioTirCalculator(private val clock: RigClock, private val gate: RigGate) : TirCalculator {

    private fun window(lowMgdl: Double, highMgdl: Double, readings: Int): TIR {
        val tir = AimiReplayTir(date = clock.tickTimeMs, lowThreshold = lowMgdl, highThreshold = highMgdl)
        tir.below = readings / 24
        tir.above = readings / 6
        tir.inRange = readings - tir.below - tir.above
        tir.count = readings
        return tir
    }

    private fun windows(count: Long, lowMgdl: Double, highMgdl: Double, readings: Int): LongSparseArray<TIR> {
        val result = LongSparseArray<TIR>()
        for (index in 1..count) result.put(clock.tickTimeMs - index * DAY_MS, window(lowMgdl, highMgdl, readings))
        return result
    }

    override suspend fun calculate(days: Long, lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> =
        gate.pass(coroutineContext) { windows(days, lowMgdl, highMgdl, readings = 288) }

    override fun averageTIR(tirs: LongSparseArray<TIR>): TIR = gate.pass(null) {
        val total = AimiReplayTir(date = clock.tickTimeMs, lowThreshold = 0.0, highThreshold = 0.0)
        for (index in 0 until tirs.size()) {
            val tir = tirs.valueAt(index)
            total.below += tir.below
            total.inRange += tir.inRange
            total.above += tir.above
            total.error += tir.error
            total.count += tir.count
        }
        total
    }

    override fun calculateHour(lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> = gate.pass(null) { windows(1, lowMgdl, highMgdl, readings = 12) }
    override fun calculateDaily(lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> = gate.pass(null) { windows(1, lowMgdl, highMgdl, readings = 120) }

    private companion object {

        const val DAY_MS = 86_400_000L
    }
}
