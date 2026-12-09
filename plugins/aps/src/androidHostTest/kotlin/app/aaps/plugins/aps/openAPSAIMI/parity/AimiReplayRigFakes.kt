package app.aaps.plugins.aps.openAPSAIMI.parity

import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.AverageTDD
import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.TDD
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.db.PersistenceLayer.TransactionResult
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.stats.TIR
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.stats.TirCalculator
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffect
import app.aaps.plugins.aps.openAPSAIMI.report.ReportJournal
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoNotification
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoNotificationKind
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoOrchestrator
import app.aaps.plugins.aps.openAPSAIMI.tpo.TpoSessionStatus
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiKeyValueCache
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.mockito.Mockito.mock
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import java.lang.reflect.Method
import java.security.MessageDigest
import java.util.Collections
import java.util.IdentityHashMap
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
     * calls of the tick. The deletes after a stop note are such calls: the rig, as the shell, makes
     * them on the tick thread while the gate is still closed (`AimiTickDbCommandRunner`), with
     * `runBlocking(aapsIoDispatcher)`.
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
     * A background call that waits looks at the tick thread from time to time. A tick that runs, or
     * that stands at another place than at the last look, is only slow (a machine under full load),
     * and the call keeps waiting. A tick thread that does not run and stands at the same place for
     * `BLOCKED_SECONDS` waits for a background read: the gate stops the session. `LIMIT_SECONDS`
     * is the upper limit for a tick that still moves.
     *
     * @param context the coroutine context of a suspend call, or null for a function that does not suspend.
     */
    fun <T> pass(context: CoroutineContext?, answer: () -> T): T {
        busy.incrementAndGet()
        try {
            val forTick = lock.withLock {
                val startNanos = System.nanoTime()
                // The tick thread has not run, and has stood at `stillStack`, since `stillSinceNanos`.
                var stillSinceNanos = startNanos
                var stillStack: List<StackTraceElement>? = null
                var belongsToTick = false
                while (true) {
                    val tick = tickThread ?: break
                    if (tick === Thread.currentThread() || context == null) break
                    if (waitedForByTick(context, tick)) {
                        belongsToTick = true
                        break
                    }
                    val nowNanos = System.nanoTime()
                    val stack = tick.stackTrace.toList()
                    val state = tick.state
                    // A tick that runs, or that moved since the last look, is slow and not blocked.
                    if (state == Thread.State.RUNNABLE || stack != stillStack) {
                        stillSinceNanos = nowNanos
                        stillStack = stack
                    }
                    val blocked = nowNanos - stillSinceNanos >= TimeUnit.SECONDS.toNanos(BLOCKED_SECONDS)
                    val tooLong = nowNanos - startNanos >= TimeUnit.SECONDS.toNanos(LIMIT_SECONDS)
                    if (blocked || tooLong) {
                        val cause = if (blocked) {
                            "the tick thread did not move for $BLOCKED_SECONDS s (state $state) while a background read waited for the tick to end, " +
                                "so the tick waits for a background read"
                        } else {
                            "a background read waited $LIMIT_SECONDS s for the tick to end. The tick thread still moved (state $state), " +
                                "so the tick is very slow or runs in a loop"
                        }
                        val message = "replay rig: $cause. The tick is at:\n" + stack.take(STACK_FRAMES).joinToString("\n") { "    $it" }
                        if (blockedTick == null) blockedTick = message
                        error(message)
                    }
                    opened.awaitNanos(TimeUnit.MILLISECONDS.toNanos(LOOK_MILLIS))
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

        /** A tick thread that does not run and stands at the same place for this long is blocked. */
        const val BLOCKED_SECONDS = 5L

        /** The longest a background read waits for a tick that still moves. A machine under full load makes a tick slow, not this slow. */
        const val LIMIT_SECONDS = 60L

        /** How often a waiting read looks at the tick thread. */
        const val LOOK_MILLIS = 100L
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
 * One write the rig saw, as the text the dose lock prints for it, with the thread that made it.
 *
 * @property thread the thread that made the write. The rig tells the writes of the tick thread from the others with it.
 */
internal class RigWrite(val text: String, val thread: Thread)

/** A list of [RigWrite] that many threads can add to. */
internal class RigWriteLog {

    private val writes = Collections.synchronizedList(mutableListOf<RigWrite>())

    fun add(text: String) {
        writes += RigWrite(text, Thread.currentThread())
    }

    /** Gives the writes noted so far, in order, and forgets them. */
    fun drain(): List<RigWrite> = synchronized(writes) {
        val result = writes.toList()
        writes.clear()
        result
    }
}

/**
 * The length of [content] and a short hash of it, for a line of the dose lock: the first 12 hex
 * digits of the SHA-256 of its UTF-8 bytes. The same text gives the same hash on every machine.
 *
 * One part of a content is masked before the hash: a random id in the form of a UUID is replaced by
 * a UUID of zeros, which has the same length. `tpo/tpo_session.json` holds such an id, the
 * `sessionId` that `TpoSessionManager` makes with `Uuid.random()`. Without the mask the hash of that
 * file is another one on every run.
 */
internal fun rigContentMark(content: String): String {
    val masked = RANDOM_ID.replace(content, "00000000-0000-0000-0000-000000000000")
    val digest = MessageDigest.getInstance("SHA-256").digest(masked.toByteArray(Charsets.UTF_8))
    return "${content.length} " + digest.take(6).joinToString("") { byte -> (byte.toInt() and 0xff).toString(16).padStart(2, '0') }
}

private val RANDOM_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

/**
 * An [AimiStorage] that notes every write before it gives it to [inner].
 *
 * A write is each call that can change a file: `appendText`, `writeText`, `replaceText`,
 * `replaceKeepingBackup`, `rewriteLines`, `createFile`, `copy` and `delete`. Making a directory is
 * not noted. A write is noted as `<operation> <path> <length> <hash>`, see [rigContentMark]; the
 * path is the one of the storage fake, so it is the same on every machine. A write the storage
 * refused (it answered `false`) ends with ` refused`.
 */
internal class RigRecordingStorage(private val inner: AimiStorage) : AimiStorage by inner {

    val writes = RigWriteLog()

    private fun note(operation: String, path: AimiPath, content: String?, done: Boolean): Boolean {
        writes.add("$operation ${path.value} ${content?.let(::rigContentMark) ?: "- -"}" + if (done) "" else " refused")
        return done
    }

    override fun createFile(path: AimiPath): Boolean = note("create", path, null, inner.createFile(path))

    override fun writeText(path: AimiPath, text: String): Boolean = note("write", path, text, inner.writeText(path, text))

    override fun appendText(path: AimiPath, text: String): Boolean = note("append", path, text, inner.appendText(path, text))

    override fun delete(path: AimiPath): Boolean = note("delete", path, null, inner.delete(path))

    override fun replaceText(path: AimiPath, text: String): Boolean = note("replace", path, text, inner.replaceText(path, text))

    override fun replaceKeepingBackup(path: AimiPath, text: String): Boolean = note("replaceKeepingBackup", path, text, inner.replaceKeepingBackup(path, text))

    override fun rewriteLines(path: AimiPath, temporary: AimiPath, lines: Sequence<String>): Boolean {
        // The lines can be read one time only, so they are kept here for the note.
        val kept = lines.toList()
        return note("rewrite", path, kept.joinToString("") { "$it\n" }, inner.rewriteLines(path, temporary, kept.asSequence()))
    }

    override fun copy(from: AimiPath, to: AimiPath): Boolean {
        val done = inner.copy(from, to)
        return note("copy(from ${from.value})", to, if (done) inner.readText(to) else null, done)
    }
}

/**
 * An [AimiKeyValueCache] in memory. The real TPO of the rig keeps its action history here. The tick
 * never reads that history back into a dose: it is for the screens.
 *
 * @property writes every write, as `<store>/<key> <length> <hash>` for a text (see [rigContentMark])
 * and `<store>/<key> <value>` for a number.
 */
internal class RigKeyValueCache : AimiKeyValueCache {

    private val values = ConcurrentHashMap<String, Any>()

    val writes = RigWriteLog()

    private fun name(store: String, key: String): String = "$store/$key"

    /** Every text value of the cache, joined, for a check that looks for a word in it. */
    fun allText(): String = values.values.filterIsInstance<String>().joinToString("\n")

    override fun getString(store: String, key: String): String? = values[name(store, key)] as? String

    override fun putString(store: String, key: String, value: String): Boolean {
        values[name(store, key)] = value
        writes.add("${name(store, key)} ${rigContentMark(value)}")
        return true
    }

    override fun getLong(store: String, key: String, default: Long): Long = values[name(store, key)] as? Long ?: default

    override fun putLong(store: String, key: String, value: Long): Boolean {
        values[name(store, key)] = value
        writes.add("${name(store, key)} $value")
        return true
    }

    // An age test needs a clock. Nothing on the dose path asks for it, so it fails loudly.
    override fun isFresh(store: String, key: String, ttlMs: Long): Boolean = error("replay rig: AimiKeyValueCache.isFresh($store, $key) is not answered")
}

/**
 * The report journal of a rig session, as the rig runs and watches it. The rig is the shell here:
 * it makes the journal and gives it the records of each tick, as `OpenAPSAIMIPlugin` does.
 *
 * In the app the journal writes its files from a coroutine on the IO dispatcher. In the rig that
 * would be a second thread that writes to the storage fake (a plain map) while the tick writes to
 * it, and a coroutine that nothing ends. So the journal of the rig runs in a scope that has no
 * thread of its own: the writer runs inside the call that gives it a record, on the thread of the
 * tick. The journal itself is the real one.
 *
 * As in the app, the journal is made at the first record, and its start time is the time of the
 * tick of that record.
 *
 * @property tickTimeMs the time of the tick whose records are given now. The rig sets it before it applies the effects of a tick.
 */
internal class RigReportJournal(private val storage: AimiStorage) {

    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private var journal: ReportJournal? = null

    var tickTimeMs: Long = 0L

    private val seenLines = mutableMapOf<String, Int>()

    /** Gives one record of a tick to the journal. Fails for a stream the journal does not know. */
    fun record(effect: AimiTickEffect.Record) {
        val made = journal ?: ReportJournal(storage, scope, startedAtMs = tickTimeMs).also { journal = it }
        check(made.record(effect.stream, effect.payload)) { "replay rig: no journal takes the stream ${effect.stream}" }
    }

    /**
     * The lines the journal wrote since the last call, each as `ReportJournal.<file>: <line>`.
     * They come file by file, in the order of [FILES], and in the order they were written inside
     * a file. The order between two lines of different files is not kept.
     */
    fun drain(): List<String> = FILES.flatMap { name ->
        val lines = storage.readLines(storage.file(name))
        val seen = seenLines[name] ?: 0
        seenLines[name] = lines.size
        lines.drop(seen).map { "ReportJournal.$name: $it" }
    }

    /** Ends the writer of the journal. A line given to the journal after this is not written. */
    fun close() {
        scope.cancel()
    }

    private companion object {

        val FILES: List<String> = listOf(ReportJournal.BOLUS_INTENT_FILE, ReportJournal.MEAL_MODES_FILE, ReportJournal.HEALTH_FILE)
    }
}

/**
 * The real TPO of a rig engine, with what the rig needs to watch it.
 *
 * @property orchestrator the real [TpoOrchestrator], built on the preferences and the storage of the session.
 * @property history the key-value cache the orchestrator keeps its action history in.
 */
internal class RigTpo(
    val orchestrator: TpoOrchestrator,
    val history: RigKeyValueCache,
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

/**
 * Notes the calls to the services that only have an effect outside the tick (notifications, alarms, reports).
 *
 * @property notifications the calls that name a notification, each as `Service.method <id>`, see [rigNotificationId].
 */
internal class RigSideEffects {

    private val calls = Collections.synchronizedList(mutableListOf<String>())

    val notifications = RigWriteLog()

    fun add(service: String, method: String, arguments: List<Any?>) {
        calls += "$service.$method"
        rigNotificationId(arguments)?.let { id -> notifications.add("$service.$method $id") }
    }

    /** Gives the calls noted so far, in order, and forgets them. */
    fun drain(): List<String> = synchronized(calls) {
        val result = calls.toList()
        calls.clear()
        result
    }
}

/** The id of the notification a call with [arguments] is about, or null when the call names none. */
internal fun rigNotificationId(arguments: List<Any?>): String? = arguments.firstNotNullOfOrNull { argument ->
    when (argument) {
        is NotificationId      -> argument.name
        is TpoNotificationKind -> argument.name
        is TpoNotification     -> argument.kind.name
        else                   -> null
    }
}

/**
 * The database of a recorded scenario. It answers the reads, and only shows what exists at the time
 * of the tick. It notes the four writes the recorder knows, see [drainWrites].
 *
 * One write is really done: `deleteLastEventMatchingKeyword` takes a therapy event away, so a later
 * read does not show it. The three other writes are noted and change nothing, as before.
 */
internal class ScenarioDatabase(private val scenario: AimiReplayScenario, private val clock: RigClock) {

    private val writes = Collections.synchronizedList(mutableListOf<AimiRecordedEffect>())

    /** The therapy events a delete took away. By identity: two notes of a scenario can hold the same values. */
    private val deletedEvents: MutableSet<TE> = Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap<TE, Boolean>()))

    private val deletedNow = Collections.synchronizedList(mutableListOf<String>())

    private fun <T> ordered(items: List<T>, ascending: Boolean, time: (T) -> Long): List<T> =
        if (ascending) items.sortedBy(time) else items.sortedByDescending(time)

    private fun visibleBoluses(): List<BS> = scenario.boluses.filter { it.timestamp <= clock.tickTimeMs }

    /** The time of the newest bolus the tick that is running can see, or 0 for none. For the shell, which asks the database for it. */
    fun newestBolusTimeMs(): Long = visibleBoluses().maxOfOrNull { it.timestamp } ?: 0L

    private fun visibleEvents(): List<TE> = scenario.therapyEvents.filter { it.timestamp <= clock.tickTimeMs && it !in deletedEvents }

    /** Gives the writes noted so far, in the order they came, and forgets them. */
    fun drainWrites(): List<AimiRecordedEffect> = synchronized(writes) {
        val result = writes.toList()
        writes.clear()
        result
    }

    /**
     * The same rule as `TherapyEventDao.deleteLastEventOfTypeMatchingKeyword` with the type `NOTE`:
     * `DELETE ... WHERE id IN (SELECT id ... WHERE type = :type AND note LIKE '%' || :noteKeyword || '%' ORDER BY timestamp DESC LIMIT 1)`.
     * So one row for each call: the newest note (type `NOTE`, the type the tick reads its modes
     * from, see `Therapy`) whose text holds [keyword]. A row of another type is never deleted.
     * It does not look at the valid flag of the row. `LIKE` does not tell upper
     * case from lower case for the letters a to z. Only the rows that exist at the time of the tick
     * can be deleted: on a phone the table holds no row of the future.
     */
    private fun deleteLastEventMatchingKeyword(keyword: String) {
        visibleEvents().filter { it.type == TE.Type.NOTE && it.note?.contains(keyword, ignoreCase = true) == true }.maxByOrNull { it.timestamp }?.let {
            deletedEvents += it
            deletedNow += "${it.type.name}: ${it.note}"
        }
    }

    /** The therapy events the deletes took away since the last call, in order, each as its type and its note. */
    fun drainDeleted(): List<String> = synchronized(deletedNow) {
        val result = deletedNow.toList()
        deletedNow.clear()
        result
    }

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
        persistenceEffectArguments(invocation.method.name, arguments)?.let { texts ->
            writes += AimiRecordedEffect(AIMI_SEAM_PERSISTENCE_LAYER, invocation.method.name, texts)
        }
        return when (invocation.method.name) {
            "deleteLastEventMatchingKeyword"  -> {
                deleteLastEventMatchingKeyword(arguments[0] as String)
                NO_RIG_ANSWER
            }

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
