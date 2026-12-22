package app.aaps.plugins.dexcomg6

import app.aaps.plugins.dexcomg6.parse.G6Messages
import app.aaps.plugins.dexcomg6.radio.G6BleScanner
import app.aaps.plugins.dexcomg6.radio.G6GattClient
import app.aaps.plugins.dexcomg6.radio.G6NoPower
import app.aaps.plugins.dexcomg6.radio.G6Packet
import app.aaps.plugins.dexcomg6.radio.G6Power
import app.aaps.plugins.dexcomg6.radio.G6ReconnectPolicy
import app.aaps.plugins.dexcomg6.radio.G6ScanHit
import app.aaps.plugins.dexcomg6.radio.g6IsAdvertisement
import app.aaps.plugins.dexcomg6.store.G6SessionStore
import app.aaps.plugins.dexcomg6.store.newG6AuthToken
import app.aaps.plugins.dexcomg6.store.storeWord
import kotlin.concurrent.Volatile

/**
 * What one connection produced.
 *
 * [Read] means the session reached [G6SessionPhase.CLOSED] after a disconnect write, or, in the
 * listen-only mode, that the link closed after the transmitter spoke.
 * [Failed.retrySoon] is true when another try inside the same advertising window might work.
 */
sealed class G6CycleResult {
    data class Read(
        val snapshot: G6StatusSnapshot,
        val live: G6GlucosePoint?,
        val backfill: List<G6GlucosePoint>,
    ) : G6CycleResult()

    data class Failed(
        val reason: String,
        val retrySoon: Boolean,
        val snapshot: G6StatusSnapshot?,
    ) : G6CycleResult()

    data object Stopped : G6CycleResult()
}

/**
 * Live glucose, backfill points, and the status snapshot.
 *
 * Backfill points are [G6Turn.backfillGlucose], which the session machine fills only after the
 * checks of [G6SessionMachine.backfillOutcome] passed. The live point is parsed from the glucose
 * response. Its transmitter time is also [G6StatusSnapshot.timestampDexSeconds].
 */
interface G6ReadingListener {
    fun onStatus(snapshot: G6StatusSnapshot) {}
    fun onLive(point: G6GlucosePoint, snapshot: G6StatusSnapshot) {}
    fun onBackfill(points: List<G6GlucosePoint>, snapshot: G6StatusSnapshot) {}
}

/**
 * One G6, Dexcom ONE, or Anubis transmitter.
 *
 * Each connection is one pass of [G6SessionMachine]: find, connect, auth, bond if needed, open
 * the control channel, read, backfill when there is a gap, disconnect. [run] repeats that and
 * waits between windows.
 *
 * Finding the transmitter:
 * - Android scans. The transmitter advertises as `Dexcom` plus the last two characters of its
 *   id, on service `FEBC`. A named advertisement that does not start with `Dexcom` is ignored, so
 *   a ONE+ on the same service is not connected. A missing name is still accepted; the auth
 *   handshake rejects the wrong transmitter.
 * - iOS keeps a connection request open on the known peripheral ([G6GattClient.connectPending]),
 *   the way Trio's BluetoothManager does. iOS wakes the app when the transmitter comes, which a
 *   sleeping thread cannot do. The first connection, and any timeout, still scans.
 *
 * Waiting between windows ([pause]) ends at a phone-clock deadline and asks [power] for an alarm
 * at that deadline, so a phone in deep sleep wakes for the next window. The CPU is held only while
 * one connection runs.
 *
 * Listen-only mode ([listenOnly]): the driver never writes. It connects, subscribes, and reads what
 * the transmitter says to the official Dexcom app ([G6ListenSession]). No backfill of its own, no
 * commands, no pairing, and the system bond is never removed.
 *
 * Pairing that keeps failing: after [MAX_BOND_FAILURES] failed pairings in a row the driver stops
 * asking for a bond (the session is deferred) until [rearm], which runs when the plugin starts
 * again or the transmitter id changes. On iOS a cancelled pairing dialog would otherwise come back
 * on every window, also in the background.
 *
 * ⚠️ ASYNC IMPACT: [run] and [runOnce] block. [stop] is safe from another thread. It does not
 * interrupt a platform wait that has already started until that wait returns, except where
 * the scanner honours [G6BleScanner.stopScan].
 */
class G6CgmDriver(
    private val scanner: G6BleScanner,
    private val gatt: G6GattClient,
    private val store: G6SessionStore,
    private val log: G6CommLog = G6CommLog(),
    private val nowMs: () -> Long,
    private val sleep: (Long) -> Unit,
    private val bondingAllowed: () -> Boolean = { true },
    private val readBattery: Boolean = true,
    private val readVersion: Boolean = true,
    private val echoToPlatform: Boolean = true,
    private val power: G6Power = G6NoPower,
    private val listenOnly: () -> Boolean = { false },
    private val requestedSlot: () -> G6TransmitterSlot = { G6TransmitterSlot.DEFAULT },
    private val newToken: () -> ByteArray = ::newG6AuthToken,
) {

    @Volatile
    private var stopRequested = false

    @Volatile
    private var bondFailures = 0

    private var livePoint: G6GlucosePoint? = null
    private var backfillPoints: List<G6GlucosePoint> = emptyList()

    /** True after a pending connect timed out, so the next try scans instead. */
    private var scanNext = false

    /** The snapshot from the last finished cycle, including a failed one. */
    var lastSnapshot: G6StatusSnapshot? = null
        private set

    fun setTransmitterId(id: String) {
        val next = id.trim()
        val previous = store.transmitterId
        if (!next.equals(previous, ignoreCase = true)) {
            store.clearRadio()
            store.transmitterId = next
            note("INFO", G6LogMarkers.SESSION, "transmitter id set")
        } else {
            store.transmitterId = next
        }
    }

    fun enqueue(command: G6Command, notifyIfUndelivered: Boolean = false) {
        store.enqueue(command, nowMs(), notifyIfUndelivered)
        outcome = G6CommandOutcome.Queued(command.kind(), nowMs())
    }

    /**
     * What happened to the last command asked for, as far as this driver can honestly say.
     *
     * Written only where the thing it describes happens: `Queued` by [enqueue], the rest by
     * [rememberCommands] from the events the session machine recorded. It is never derived from
     * the queue being empty - `setTransmitterId` calls `store.clearRadio()`, which empties the
     * queue without anything having been sent.
     */
    @Volatile
    var outcome: G6CommandOutcome = G6CommandOutcome.None
        private set

    /** The commands still waiting in the store, for a screen that shows them. */
    fun pendingCommands(): List<G6Command> = store.pending().map { it.command }

    /**
     * Turns the events of one connection into [outcome].
     *
     * A command that was written and never answered ends as `Unknown`, not as a failure: the bytes
     * did reach the transmitter, so asking again could act twice. That is the one distinction a
     * caller must never blur.
     */
    private fun rememberCommands(events: List<G6CommandEvent>) {
        if (events.isEmpty()) return
        var sent: G6CommandEvent.Sent? = null
        for (event in events) when (event) {
            is G6CommandEvent.Sent     -> {
                sent = event
                outcome = G6CommandOutcome.Sent(event.kind, nowMs(), event.stampDexSeconds)
                // The bytes went out, so the command leaves the store. This used to be decided by
                // searching the text of a log line for "command start", which also matched the
                // line "command start not sent: ...", and so deleted a command that was kept.
                store.removeKind(event.kind.storeWord())
            }
            is G6CommandEvent.Answered -> {
                sent = null
                outcome = if (event.accepted) {
                    G6CommandOutcome.Accepted(event.kind, event.received, event.sessionStartDexSeconds, nowMs())
                } else {
                    G6CommandOutcome.Refused(event.kind, event.received, nowMs())
                }
            }
            is G6CommandEvent.NotSent  -> {
                sent = null
                outcome = if (event.keptInQueue) {
                    G6CommandOutcome.Queued(event.kind, nowMs(), event.reason)
                } else {
                    // Thrown away, so it must leave the store too. Otherwise it is read back on
                    // every later cycle, dropped again, and blocks every new command for ever.
                    store.removeKind(event.kind.storeWord())
                    G6CommandOutcome.NotSent(event.kind, event.reason, nowMs())
                }
            }
        }
        // Written, then the link ended with no answer.
        sent?.let { outcome = G6CommandOutcome.Unknown(it.kind, nowMs(), it.stampDexSeconds) }
    }

    /**
     * Find the transmitter and run one session.
     * Returns when the link is down, or when [stop] was requested.
     */
    fun runOnce(listener: G6ReadingListener = object : G6ReadingListener {}, startDelaySeconds: Int = 0): G6CycleResult {
        if (stopRequested) return G6CycleResult.Stopped
        val idText = store.transmitterId
        if (idText.length != 6) {
            note("ERROR", G6LogMarkers.ERROR, "transmitter id is missing")
            return G6CycleResult.Failed("transmitter id is missing", retrySoon = false, snapshot = null)
        }
        val hold = power.holdCpu(CYCLE_CPU_MS + startDelaySeconds * 1000L)
        try {
            val identity = G6TransmitterId(idText)
            val known = store.peripheralId
            if (gatt.keepsPendingConnect && known != null && !scanNext) {
                return runPending(identity, known, listener, startDelaySeconds)
            }
            scanNext = false
            note("INFO", G6LogMarkers.SCAN, "looking for Dexcom${identity.advertisedSuffix()}")
            val hit = scanner.awaitMatch(SCAN_TIMEOUT_MS) { g6HitMatches(identity, it) }
            if (stopRequested) return G6CycleResult.Stopped
            if (hit == null) {
                note("WARN", G6LogMarkers.RECONNECT, "scan timed out")
                return G6CycleResult.Failed("scan timed out", retrySoon = true, snapshot = lastSnapshot)
            }
            note("INFO", G6LogMarkers.SCAN, "found ${hit.name ?: "unnamed"} rssi=${hit.rssi}")
            store.peripheralId = hit.id
            scanner.stopScan()
            return runConnected(identity, hit.id, listener) { gatt.connect(hit.id) }
        } finally {
            hold?.release()
        }
    }

    /**
     * Clears a previous [stop] so the next [run] may start, and lets pairing be tried again.
     *
     * Call this on the thread that launches the worker, before that worker enters [run].
     * [run] does not clear [stop] itself: a stop that arrived first has to stick, or the
     * radio keeps going after the plugin is switched off.
     */
    fun rearm() {
        stopRequested = false
        bondFailures = 0
    }

    /**
     * Keep reading until [stop].
     * A successful cycle waits for the next advertising window. A failure retries a few times
     * first, then waits for that window. On a platform with a pending connect the wait after a
     * reading is done by the platform ([G6GattClient.connectPending]), not by a sleep.
     *
     * ⚠️ ASYNC IMPACT: does not clear a [stop] that already happened. [rearm] does that, and
     * only before the worker is started.
     */
    fun run(listener: G6ReadingListener = object : G6ReadingListener {}) {
        var attempt = 0
        var nextDelaySeconds = 0
        while (!stopRequested) {
            val started = nowMs()
            when (val result = runOnce(listener, nextDelaySeconds)) {
                is G6CycleResult.Read -> {
                    attempt = 0
                    val gap = G6ReconnectPolicy.gapAfterReading(started, nowMs())
                    if (gatt.keepsPendingConnect && store.peripheralId != null) {
                        nextDelaySeconds = (gap / 1000L).toInt()
                        note("INFO", G6LogMarkers.RECONNECT, "next window: pending connect in ${nextDelaySeconds}s")
                    } else {
                        nextDelaySeconds = 0
                        note("INFO", G6LogMarkers.RECONNECT, "next window in ${gap}ms")
                        if (!pause(gap)) return
                    }
                }
                is G6CycleResult.Failed -> {
                    attempt += 1
                    nextDelaySeconds = 0
                    val delay = G6ReconnectPolicy.delayAfterFailure(attempt, result.retrySoon)
                    note("WARN", G6LogMarkers.RECONNECT, "retry $attempt in ${delay}ms (${result.reason})")
                    if (!pause(delay)) return
                    // Reset only after the quiet gap. Resetting at the last fast try would
                    // scan at low latency forever and never reach that gap.
                    if (delay >= G6ReconnectPolicy.QUIET_GAP_MS) attempt = 0
                }
                G6CycleResult.Stopped -> return
            }
        }
    }

    fun stop() {
        stopRequested = true
        scanner.stopScan()
        try {
            gatt.disconnect()
        } catch (_: Exception) {
        }
        power.cancelWake()
    }

    /** iOS: wait for the transmitter on the known peripheral. A timeout scans on the next try. */
    private fun runPending(
        identity: G6TransmitterId,
        peripheralId: String,
        listener: G6ReadingListener,
        startDelaySeconds: Int,
    ): G6CycleResult {
        note("INFO", G6LogMarkers.SCAN, "pending connect to Dexcom${identity.advertisedSuffix()} in ${startDelaySeconds}s")
        val timeoutMs = startDelaySeconds * 1000L + PENDING_CONNECT_WINDOW_MS
        val result = try {
            runConnected(identity, peripheralId, listener) {
                if (!gatt.connectPending(peripheralId, startDelaySeconds, timeoutMs)) throw PendingConnectTimeout()
            }
        } catch (_: PendingConnectTimeout) {
            null
        }
        if (stopRequested) return G6CycleResult.Stopped
        if (result == null) {
            scanNext = true
            note("WARN", G6LogMarkers.RECONNECT, "pending connect timed out, scanning next")
            return G6CycleResult.Failed("pending connect timed out", retrySoon = true, snapshot = lastSnapshot)
        }
        return result
    }

    private class PendingConnectTimeout : Exception("pending connect timed out")

    private fun runConnected(
        identity: G6TransmitterId,
        peripheralId: String,
        listener: G6ReadingListener,
        connect: () -> Unit,
    ): G6CycleResult =
        if (listenOnly()) runListen(identity, peripheralId, listener, connect)
        else runSession(identity, peripheralId, listener, connect)

    private fun runSession(
        identity: G6TransmitterId,
        peripheralId: String,
        listener: G6ReadingListener,
        connect: () -> Unit,
    ): G6CycleResult {
        livePoint = null
        backfillPoints = emptyList()
        val bondAllowedNow = bondingAllowed() && bondFailures < MAX_BOND_FAILURES
        if (bondingAllowed() && !bondAllowedNow) {
            note("WARN", G6LogMarkers.SESSION, "pairing paused after $bondFailures failed tries; it is tried again when the plugin starts")
        }
        val machine = G6SessionMachine(
            transmitterId = identity.id,
            token = newToken(),
            nowMs = nowMs,
            log = log,
            bondingAllowed = bondAllowedNow,
            requestedSlot = requestedSlot(),
            readBattery = readBattery,
            readVersion = readVersion,
            knownAnubisAtStart = store.knownAnubis,
        )
        for (pending in store.pending()) {
            machine.enqueue(pending.command, pending.queuedAtMs, pending.notifyIfUndelivered)
        }
        store.lastDexSeconds?.let { machine.armBackfillAfter(it) }
        var bondRequested = false
        var controlOpen = false
        try {
            note("INFO", G6LogMarkers.SESSION, "connecting ${maskedId(peripheralId)}")
            connect()
            if (stopRequested) return G6CycleResult.Stopped
            var turn = machine.start()
            publish(turn, listener)
            while (true) {
                if (stopRequested) return G6CycleResult.Stopped
                if (!controlOpen && turn.writes.any { it.characteristic == G6Characteristic.CONTROL }) {
                    try {
                        gatt.openControl()
                    } catch (error: Exception) {
                        if (bondRequested) bondFailures += 1
                        throw error
                    }
                    controlOpen = true
                }
                for (write in turn.writes) {
                    gatt.write(write.characteristic, write.bytes)
                }
                when (turn.phase) {
                    G6SessionPhase.CLOSED,
                    G6SessionPhase.FAILED,
                    G6SessionPhase.BOND_DEFERRED,
                    G6SessionPhase.IDLE,
                    -> break
                    G6SessionPhase.WAITING_FOR_BOND -> {
                        bondRequested = true
                        val accepted = gatt.createBond() && gatt.awaitBondComplete(BOND_TIMEOUT_MS)
                        if (!accepted) bondFailures += 1
                        turn = machine.bondFinished(accepted)
                        publish(turn, listener)
                    }
                    else -> {
                        val packet = gatt.awaitPacket(replyTimeout(turn.phase))
                        if (packet == null) {
                            if (turn.phase == G6SessionPhase.WAITING_FOR_BACKFILL) {
                                // No more frames: deliver what arrived, then disconnect.
                                turn = machine.backfillTimedOut()
                                publish(turn, listener)
                                deliverBackfill(turn, listener)
                                continue
                            }
                            val status = gatt.lastLinkDownStatus()
                            val why = if (status == null) {
                                "no reply during ${turn.phase}"
                            } else {
                                "no reply during ${turn.phase} linkStatus=$status"
                            }
                            note("ERROR", G6LogMarkers.ERROR, why)
                            remember(machine.snapshot)
                            return G6CycleResult.Failed(why, retrySoon = true, snapshot = machine.snapshot)
                        }
                        turn = machine.accept(packet.characteristic, packet.bytes)
                        publish(turn, listener)
                        deliver(packet, turn, listener)
                    }
                }
            }
            remember(machine.snapshot)
            repairBondIfRejected(machine.snapshot)
            return resultOf(machine)
        } catch (timeout: PendingConnectTimeout) {
            throw timeout
        } catch (error: Exception) {
            note("ERROR", G6LogMarkers.ERROR, "radio ${error.message ?: error::class.simpleName}")
            return G6CycleResult.Failed(
                reason = error.message ?: "radio error",
                retrySoon = true,
                snapshot = lastSnapshot,
            )
        } finally {
            // Here, and nowhere else. A stop asked for mid-cycle and a radio error both leave this
            // function without passing the normal end, and the events of a command whose bytes had
            // already gone out were lost on both paths, so the screen kept saying "waiting".
            rememberCommands(machine.drainCommandEvents())
            try {
                gatt.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Listen-only: never write. Subscribe and read what the transmitter says to the other app,
     * until the link closes or nothing comes for [LISTEN_IDLE_MS].
     */
    private fun runListen(
        identity: G6TransmitterId,
        peripheralId: String,
        listener: G6ReadingListener,
        connect: () -> Unit,
    ): G6CycleResult {
        // Listen-only never writes, so a command queued before the mode was switched on would
        // sit at "waiting for the transmitter" for ever. Say so instead. It stays in the queue:
        // switching the mode off again is what the person would expect to send it.
        store.pending().firstOrNull()?.let { waiting ->
            rememberCommands(
                listOf(
                    G6CommandEvent.NotSent(
                        kind = waiting.command.kind(),
                        reason = G6CommandWaitReason.LISTEN_ONLY,
                        keptInQueue = true,
                    ),
                ),
            )
        }
        val session = G6ListenSession(
            transmitterId = identity.id,
            nowMs = nowMs,
            log = log,
            knownAnubis = store.knownAnubis,
            dexEpochMs = store.dexEpochMs,
        )
        try {
            note("INFO", G6LogMarkers.SESSION, "listen-only: connecting ${maskedId(peripheralId)}")
            connect()
            if (stopRequested) return G6CycleResult.Stopped
            gatt.openControl()
            listener.onStatus(session.snapshot)
            val deadline = nowMs() + LISTEN_WINDOW_MS
            while (!stopRequested) {
                val left = deadline - nowMs()
                if (left <= 0L) break
                val packet = gatt.awaitPacket(if (left < LISTEN_IDLE_MS) left else LISTEN_IDLE_MS) ?: break
                val turn = session.accept(packet.characteristic, packet.bytes)
                publish(turn, listener)
                if (packet.characteristic == G6Characteristic.CONTROL) {
                    val glucose = G6Messages.parseGlucoseRx(packet.bytes)
                    if (glucose != null) listener.onLive(glucose.point, turn.snapshot)
                }
                if (turn.backfillGlucose.isNotEmpty()) listener.onBackfill(turn.backfillGlucose, turn.snapshot)
            }
            if (stopRequested) return G6CycleResult.Stopped
            val closed = session.finish()
            publish(closed, listener)
            remember(closed.snapshot)
            session.learnedDexEpochMs?.let { store.dexEpochMs = it }
            if (closed.snapshot.anubis) store.knownAnubis = true
            val live = session.live
                ?: return G6CycleResult.Failed("listen-only: no glucose heard", retrySoon = true, snapshot = closed.snapshot)
            if (live.mgDl != null) store.lastDexSeconds = laterDex(store.lastDexSeconds, live.timestampDexSeconds)
            return G6CycleResult.Read(closed.snapshot, live, session.backfill)
        } catch (timeout: PendingConnectTimeout) {
            throw timeout
        } catch (error: Exception) {
            note("ERROR", G6LogMarkers.ERROR, "listen-only radio ${error.message ?: error::class.simpleName}")
            return G6CycleResult.Failed(error.message ?: "radio error", retrySoon = true, snapshot = lastSnapshot)
        } finally {
            try {
                gatt.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun resultOf(machine: G6SessionMachine): G6CycleResult {
        val snapshot = machine.snapshot
        return when (machine.phase) {
            G6SessionPhase.CLOSED -> {
                bondFailures = 0
                if (snapshot.anubis) store.knownAnubis = true
                commitDexCursor(machine.backfillOutcome, snapshot)
                G6CycleResult.Read(snapshot, livePoint, backfillPoints)
            }
            G6SessionPhase.BOND_DEFERRED ->
                G6CycleResult.Failed("bond deferred", retrySoon = false, snapshot = snapshot)
            else -> G6CycleResult.Failed(
                reason = snapshot.lastFailure ?: "session failed",
                retrySoon = true,
                snapshot = snapshot,
            )
        }
    }

    private fun deliver(packet: G6Packet, turn: G6Turn, listener: G6ReadingListener) {
        if (packet.characteristic == G6Characteristic.CONTROL) {
            val glucose = G6Messages.parseGlucoseRx(packet.bytes)
            if (glucose != null) {
                livePoint = glucose.point
                listener.onLive(glucose.point, turn.snapshot)
            }
        }
        deliverBackfill(turn, listener)
    }

    private fun deliverBackfill(turn: G6Turn, listener: G6ReadingListener) {
        val points = turn.backfillGlucose
        if (points.isEmpty()) return
        backfillPoints = points
        listener.onBackfill(points, turn.snapshot)
    }

    /**
     * Move the stored Dex time after a finished cycle, from what the backfill really gave.
     *
     * - No backfill needed, nothing stored, or a complete backfill: up to the newest reading.
     * - A partial backfill: only up to its last point, so the next cycle asks for the rest.
     * - A refused backfill: not at all, so the next cycle asks for the same gap.
     *
     * The stored time never goes backward, except when the transmitter clock is behind it: that
     * is a transmitter reset, and the old value would keep the backfill window in the future.
     */
    private fun commitDexCursor(outcome: G6BackfillOutcome, snapshot: G6StatusSnapshot) {
        val transmitterNow = snapshot.transmitterTimeDexSeconds
        var cursor = store.lastDexSeconds
        if (cursor != null && transmitterNow != null && transmitterNow < cursor) {
            note("WARN", G6LogMarkers.SESSION, "transmitter clock is behind the stored reading time, the stored time starts again")
            cursor = null
        }
        val live = livePoint
        when (outcome) {
            G6BackfillOutcome.NOT_REQUESTED,
            G6BackfillOutcome.NOTHING_STORED,
            G6BackfillOutcome.COMPLETE,
            -> {
                if (live != null && live.mgDl != null) cursor = laterDex(cursor, live.timestampDexSeconds)
                for (point in backfillPoints) {
                    if (point.mgDl != null) cursor = laterDex(cursor, point.timestampDexSeconds)
                }
            }
            G6BackfillOutcome.PARTIAL -> {
                for (point in backfillPoints) cursor = laterDex(cursor, point.timestampDexSeconds)
            }
            G6BackfillOutcome.REJECTED -> Unit
        }
        val epoch = snapshot.transmitterTimeDexSeconds?.let { nowMs() - it * 1000L }
        if (epoch != null) store.dexEpochMs = epoch
        if (cursor != null) store.lastDexSeconds = cursor
    }

    private fun laterDex(current: Long?, candidate: Long): Long =
        if (current == null || candidate > current) candidate else current

    private fun publish(turn: G6Turn, listener: G6ReadingListener) {
        listener.onStatus(turn.snapshot)
        if (!echoToPlatform) return
        for (event in turn.events) {
            when (event.level) {
                "ERROR" -> G6Log.e(event.text)
                "WARN" -> G6Log.w(event.text)
                else -> G6Log.i(event.text)
            }
        }
    }

    private fun remember(snapshot: G6StatusSnapshot) {
        lastSnapshot = snapshot
        val bonded = snapshot.bonded
        if (bonded != null) store.bonded = bonded
    }

    /**
     * A rejected challenge while the phone still believes it is bonded will fail the same
     * way on every retry. Drop the Android bond so the next window can pair again.
     * iOS cannot drop a pairing from here, and says so only once per failed pairing.
     * Never in the listen-only mode: the system bond belongs to the official app too.
     */
    private fun repairBondIfRejected(snapshot: G6StatusSnapshot) {
        val failure = snapshot.lastFailure ?: return
        if ("rejected the challenge" !in failure) return
        if (listenOnly()) return
        if (!store.bonded && !gatt.isBonded()) return
        val removed = gatt.removeBond()
        if (removed) {
            store.bonded = false
            note("WARN", G6LogMarkers.SESSION, "bond removed after a rejected challenge")
        } else {
            store.bonded = false
            note("ERROR", G6LogMarkers.ERROR, "bond could not be removed after a rejected challenge")
        }
    }

    private fun replyTimeout(phase: G6SessionPhase): Long = when (phase) {
        G6SessionPhase.WAITING_FOR_AUTH,
        G6SessionPhase.WAITING_FOR_CHALLENGE,
        -> G6SessionTiming.AUTH_TIMEOUT_MS
        G6SessionPhase.WAITING_FOR_BACKFILL -> BACKFILL_TIMEOUT_MS
        else -> G6SessionTiming.AUTH_TIMEOUT_MS
    }

    /**
     * Wait [ms], or less when [stop] is asked.
     *
     * The wait ends at a phone-clock deadline, and [power] sets an alarm there. A thread sleep
     * does not count deep sleep on Android, so counting slices alone would end the wait far too
     * late. The slices are still counted, so a clock that does not move (a test) also ends.
     */
    private fun pause(ms: Long): Boolean {
        val deadline = nowMs() + ms
        power.wakeAt(deadline)
        try {
            var left = ms
            while (left > 0 && !stopRequested) {
                val untilDeadline = deadline - nowMs()
                if (untilDeadline <= 0L) break
                var slice = if (left > PAUSE_SLICE_MS) PAUSE_SLICE_MS else left
                if (untilDeadline < slice) slice = untilDeadline
                sleep(slice)
                left -= slice
            }
        } finally {
            power.cancelWake()
        }
        return !stopRequested
    }

    private fun note(level: String, marker: String, summary: String) {
        val outcome = if (level == "INFO") "OK" else "FAIL"
        val text = "$marker: $outcome $summary"
        log.add(nowMs(), level, text)
        if (!echoToPlatform) return
        when (level) {
            "ERROR" -> G6Log.e(text)
            "WARN" -> G6Log.w(text)
            else -> G6Log.i(text)
        }
    }

    companion object {
        const val SCAN_TIMEOUT_MS: Long = 30_000L
        const val BOND_TIMEOUT_MS: Long = G6SessionTiming.PAIRING_KEEP_ALIVE_SECONDS * 1000L
        const val BACKFILL_TIMEOUT_MS: Long = G6SessionTiming.BACKFILL_FRAME_TIMEOUT_MS

        /** How far past the last stored reading a backfill request may reach. The transmitter clips it. */
        const val BACKFILL_SPAN_SECONDS: Long = 6L * 60L * 60L

        /** Failed pairings in a row before pairing waits for the next plugin start. */
        const val MAX_BOND_FAILURES: Int = 2

        /**
         * How long the CPU is held for one connection: the scan, then a session with a pairing
         * prompt and a backfill. Released as soon as the connection ends.
         */
        const val CYCLE_CPU_MS: Long = SCAN_TIMEOUT_MS + 90_000L

        /** A pending connect waits its start delay plus this, about two windows. */
        const val PENDING_CONNECT_WINDOW_MS: Long = 2L * G6ReconnectPolicy.READING_PERIOD_MS

        /** Listen-only: the longest a link is followed. */
        const val LISTEN_WINDOW_MS: Long = 60_000L

        /** Listen-only: no packet for this long ends the link. */
        const val LISTEN_IDLE_MS: Long = 20_000L

        private const val PAUSE_SLICE_MS: Long = 1_000L
    }
}

/**
 * The peripheral id for the log: the last two characters only, like the transmitter id. A MAC
 * address in a log file that people share says which device they carry.
 */
internal fun maskedId(id: String): String = if (id.length <= 2) "**" else "…" + id.takeLast(2)

/**
 * True when [hit] can be this transmitter.
 *
 * A name that does not start with `Dexcom` is rejected. ONE+ uses the same advertisement
 * service and a different name. No name is accepted: some transmitters omit it, and the
 * auth handshake is what proves the id.
 */
internal fun g6HitMatches(identity: G6TransmitterId, hit: G6ScanHit): Boolean {
    if (hit.serviceUuids.isNotEmpty() && hit.serviceUuids.none { g6IsAdvertisement(it) }) return false
    val name = hit.name
    if (name != null && !name.startsWith("Dexcom", ignoreCase = true)) return false
    return identity.matchesAdvertisedName(name)
}
