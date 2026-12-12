package app.aaps.plugins.dexcomg6

import app.aaps.plugins.dexcomg6.parse.G6Messages
import app.aaps.plugins.dexcomg6.radio.G6BleScanner
import app.aaps.plugins.dexcomg6.radio.G6GattClient
import app.aaps.plugins.dexcomg6.radio.G6Packet
import app.aaps.plugins.dexcomg6.radio.G6ReconnectPolicy
import app.aaps.plugins.dexcomg6.radio.G6ScanHit
import app.aaps.plugins.dexcomg6.radio.g6IsAdvertisement
import app.aaps.plugins.dexcomg6.store.G6SessionStore
import kotlin.concurrent.Volatile

/**
 * What one connection produced.
 *
 * [Read] means the session reached [G6SessionPhase.CLOSED] after a disconnect write.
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
 * Backfill points are [G6Turn.backfillGlucose], which the session machine fills only after
 * the frame CRC matches. The live point is parsed from the glucose response. Its transmitter
 * time is also [G6StatusSnapshot.timestampDexSeconds].
 */
interface G6ReadingListener {
    fun onStatus(snapshot: G6StatusSnapshot) {}
    fun onLive(point: G6GlucosePoint, snapshot: G6StatusSnapshot) {}
    fun onBackfill(points: List<G6GlucosePoint>, snapshot: G6StatusSnapshot) {}
}

/**
 * One G6, Dexcom ONE, or Anubis transmitter.
 *
 * Each connection is one pass of [G6SessionMachine]: scan, connect, auth, bond if needed,
 * read, optional backfill, disconnect. [run] repeats that and sleeps between windows.
 * Lot 3 is what starts [run] and shows [G6ReadingListener].
 *
 * The transmitter advertises as `Dexcom` plus the last two characters of its id, on service
 * `FEBC`. A named advertisement that does not start with `Dexcom` is ignored, so a ONE+ on
 * the same service is not connected. A missing name is still accepted. The auth handshake
 * rejects the wrong transmitter.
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
) {

    @Volatile
    private var stopRequested = false

    private var livePoint: G6GlucosePoint? = null
    private var backfillPoints: List<G6GlucosePoint> = emptyList()
    private var backfillArmed = false
    private var backfillAcknowledged = false
    private var backfillRejected = false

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
    }

    /**
     * Scan and run one session.
     * Returns when the link is down, or when [stop] was requested.
     */
    fun runOnce(listener: G6ReadingListener = object : G6ReadingListener {}): G6CycleResult {
        if (stopRequested) return G6CycleResult.Stopped
        val idText = store.transmitterId
        if (idText.length != 6) {
            note("ERROR", G6LogMarkers.ERROR, "transmitter id is missing")
            return G6CycleResult.Failed("transmitter id is missing", retrySoon = false, snapshot = null)
        }
        val identity = G6TransmitterId(idText)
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
        return runSession(identity, hit, listener)
    }

    /**
     * Clears a previous [stop] so the next [run] may start.
     *
     * Call this on the thread that launches the worker, before that worker enters [run].
     * [run] does not clear [stop] itself: a stop that arrived first has to stick, or the
     * radio keeps going after the plugin is switched off.
     */
    fun rearm() {
        stopRequested = false
    }

    /**
     * Keep reading until [stop].
     * A successful cycle waits for the next advertising window. A failure retries a few times
     * first, then waits for that window.
     *
     * ⚠️ ASYNC IMPACT: does not clear a [stop] that already happened. [rearm] does that, and
     * only before the worker is started.
     */
    fun run(listener: G6ReadingListener = object : G6ReadingListener {}) {
        var attempt = 0
        while (!stopRequested) {
            val started = nowMs()
            when (val result = runOnce(listener)) {
                is G6CycleResult.Read -> {
                    attempt = 0
                    val gap = G6ReconnectPolicy.gapAfterReading(started, nowMs())
                    note("INFO", G6LogMarkers.RECONNECT, "next window in ${gap}ms")
                    if (!pause(gap)) return
                }
                is G6CycleResult.Failed -> {
                    attempt += 1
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
    }

    private fun runSession(
        identity: G6TransmitterId,
        hit: G6ScanHit,
        listener: G6ReadingListener,
    ): G6CycleResult {
        livePoint = null
        backfillPoints = emptyList()
        backfillAcknowledged = false
        backfillRejected = false
        val machine = G6SessionMachine(
            transmitterId = identity.id,
            token = store.token(),
            nowMs = nowMs,
            log = log,
            bondingAllowed = bondingAllowed(),
            readBattery = readBattery,
            readVersion = readVersion,
        )
        for (pending in store.pending()) {
            machine.enqueue(pending.command, pending.queuedAtMs, pending.notifyIfUndelivered)
        }
        val lastDex = store.lastDexSeconds
        backfillArmed = lastDex != null
        if (lastDex != null) {
            machine.armBackfill(lastDex + 1, lastDex + BACKFILL_SPAN_SECONDS)
        }
        try {
            note("INFO", G6LogMarkers.SESSION, "connecting ${hit.id}")
            gatt.connect(hit.id)
            if (stopRequested) return G6CycleResult.Stopped
            var turn = machine.start()
            publish(turn, listener)
            while (true) {
                if (stopRequested) return G6CycleResult.Stopped
                for (write in turn.writes) {
                    gatt.write(write.characteristic, write.bytes)
                }
                noteSentCommands(turn)
                when (turn.phase) {
                    G6SessionPhase.CLOSED,
                    G6SessionPhase.FAILED,
                    G6SessionPhase.BOND_DEFERRED,
                    G6SessionPhase.IDLE,
                    -> break
                    G6SessionPhase.WAITING_FOR_BOND -> {
                        val accepted = gatt.createBond() && gatt.awaitBondComplete(BOND_TIMEOUT_MS)
                        turn = machine.bondFinished(accepted)
                        publish(turn, listener)
                    }
                    else -> {
                        val packet = gatt.awaitPacket(replyTimeout(turn.phase))
                        if (packet == null) {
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
        } catch (error: Exception) {
            note("ERROR", G6LogMarkers.ERROR, "radio ${error.message ?: error::class.simpleName}")
            return G6CycleResult.Failed(
                reason = error.message ?: "radio error",
                retrySoon = true,
                snapshot = lastSnapshot,
            )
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
                commitDexCursor()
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
        for (event in turn.events) {
            if ("backfill length=" in event.text) backfillAcknowledged = true
            if (event.outcome == G6DialogueOutcome.FAIL && "backfill" in event.text) backfillRejected = true
        }
        val points = turn.backfillGlucose
        if (points.isEmpty()) return
        backfillPoints = points
        listener.onBackfill(points, turn.snapshot)
    }

    /**
     * Move the stored Dex time only when this cycle finished, and only forward.
     *
     * A live reading is not enough. Backfill for the gap before it may still fail or time out,
     * and the next cycle has to ask for that same gap. A finished backfill can also contain
     * older points than the live reading, so the stored time is the later of the two.
     */
    private fun commitDexCursor() {
        if (backfillArmed && (backfillRejected || !backfillAcknowledged)) return
        var cursor = store.lastDexSeconds
        val live = livePoint
        if (live != null && live.mgDl != null) cursor = laterDex(cursor, live.timestampDexSeconds)
        for (point in backfillPoints) {
            if (point.mgDl != null) cursor = laterDex(cursor, point.timestampDexSeconds)
        }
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

    private fun noteSentCommands(turn: G6Turn) {
        for (event in turn.events) {
            when {
                "command start" in event.text -> store.removeKind("start")
                "command stop" in event.text -> store.removeKind("stop")
                "command calibrate" in event.text -> store.removeKind("calibrate")
                "command reset" in event.text -> store.removeKind("reset")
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
     * iOS cannot drop a pairing from here.
     */
    private fun repairBondIfRejected(snapshot: G6StatusSnapshot) {
        val failure = snapshot.lastFailure ?: return
        if ("rejected the challenge" !in failure) return
        if (!store.bonded && !gatt.isBonded()) return
        val removed = gatt.removeBond()
        if (removed) {
            store.bonded = false
            note("WARN", G6LogMarkers.SESSION, "bond removed after a rejected challenge")
        } else {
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

    private fun pause(ms: Long): Boolean {
        var left = ms
        while (left > 0 && !stopRequested) {
            val slice = if (left > PAUSE_SLICE_MS) PAUSE_SLICE_MS else left
            sleep(slice)
            left -= slice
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
        const val BACKFILL_TIMEOUT_MS: Long = 15_000L

        /** How far past the last stored reading a backfill request asks. The transmitter clips it. */
        const val BACKFILL_SPAN_SECONDS: Long = 6L * 60L * 60L

        private const val PAUSE_SLICE_MS: Long = 1_000L
    }
}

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
