package app.aaps.plugins.dexcomg6

import app.aaps.core.objects.crypto.AesEcbBlock
import app.aaps.core.objects.crypto.platformAesEcbBlock
import app.aaps.plugins.dexcomg6.parse.G6BackfillRx
import app.aaps.plugins.dexcomg6.parse.G6Crc16
import app.aaps.plugins.dexcomg6.parse.G6Messages

/**
 * The G6, Dexcom ONE, and Anubis session, without a radio.
 *
 * Lot 2 writes [G6Turn.writes] and feeds indications back through [accept].
 * The order after a bond is transmitter time, queued commands, battery, glucose,
 * an optional backfill, calibration data, version, then disconnect.
 *
 * A session-start response is logged and the cycle continues. A transmitter can
 * answer "end of life" and still be in warm-up. Whether a session is running is
 * the time message, not that response code.
 *
 * Dexcom ONE uses these same packets. The id prefix is the only difference.
 * Anubis is a 180-day expiry in the version response, and it is the only firmware
 * that accepts the third auth slot. The first auth happens before that version
 * is known, so an extra slot requested up front is sent as the phone slot.
 * [knownAnubisAtStart] carries what an earlier connection learned, so the next
 * auth can use that slot.
 *
 * Backfill is asked only when the live reading shows a gap after the last stored
 * reading ([armBackfillAfter]). Its frames are collected from the moment it is asked,
 * so frames that come before the answer are kept. [backfillOutcome] says how it ended.
 */
class G6SessionMachine(
    val transmitterId: String,
    private val token: ByteArray,
    private val nowMs: () -> Long,
    private val log: G6CommLog,
    private val bondingAllowed: Boolean = true,
    private val requestedSlot: G6TransmitterSlot = G6TransmitterSlot.PHONE_APP,
    private val readBattery: Boolean = true,
    private val readVersion: Boolean = true,
    private val sensorLifeDays: Int = G6SensorLife.STOCK_DAYS,
    knownAnubisAtStart: Boolean = false,
    private val aes: AesEcbBlock = platformAesEcbBlock(),
) {

    private val id = G6TransmitterId(transmitterId)
    private val queue = G6CommandQueue()
    private var expect: Expect = Expect.None
    private var controlOpen = false
    private var knownAnubis = knownAnubisAtStart
    private var expectedTokenHash: ByteArray? = null
    private var backfillAfterDex: Long? = null
    private var backfillAck: G6BackfillRx? = null
    private var assembler: G6BackfillAssembler? = null

    /** How the backfill of this connection ended. [G6BackfillOutcome.NOT_REQUESTED] until one is asked. */
    var backfillOutcome: G6BackfillOutcome = G6BackfillOutcome.NOT_REQUESTED
        private set
    private var batteryDone = false
    private var versionDone = false

    var phase: G6SessionPhase = G6SessionPhase.IDLE
        private set

    var snapshot: G6StatusSnapshot = G6StatusSnapshot(
        phase = G6SessionPhase.IDLE,
        model = id.model,
        transmitterId = transmitterId,
        slot = requestedSlot.resolved(knownAnubisAtStart).raw,
        anubis = knownAnubisAtStart,
        effectiveSensorLifeDays = G6SensorLife.effectiveDays(null, sensorLifeDays),
    )
        private set

    fun enqueue(command: G6Command, queuedAtMs: Long = nowMs(), notifyIfUndelivered: Boolean = false) {
        queue.enqueue(command, queuedAtMs, notifyIfUndelivered)
    }

    /**
     * Ask for the readings after [lastStoredDexSeconds] when the next reliable glucose is more
     * than [G6SessionTiming.BACKFILL_GAP_SECONDS] later. No gap, or a withheld glucose: nothing
     * is asked, so a normal five-minute cycle stays short.
     */
    fun armBackfillAfter(lastStoredDexSeconds: Long) {
        backfillAfterDex = lastStoredDexSeconds
    }

    /**
     * The driver waited [G6SessionTiming.BACKFILL_FRAME_TIMEOUT_MS] and no more frame came.
     * The prefix that arrived is delivered when it is usable (G6SensorKit `drainBackfill`), and
     * the session ends with a disconnect.
     */
    fun backfillTimedOut(): G6Turn {
        if (phase != G6SessionPhase.WAITING_FOR_BACKFILL) return ignore(G6Characteristic.BACKFILL)
        return finishBackfillThenDisconnect()
    }

    fun start(): G6Turn {
        if (token.size != 8 || id.cryptKey() == null) {
            return fail(G6LogMarkers.ERROR, "transmitter id or token is not usable", control = false)
        }
        val hash = id.computeHash(token, aes)
            ?: return fail(G6LogMarkers.ERROR, "auth hash could not be computed", control = false)
        expectedTokenHash = hash
        val slot = requestedSlot.resolved(knownAnubis)
        snapshot = snapshot.copy(slot = slot.raw, phase = G6SessionPhase.WAITING_FOR_AUTH)
        phase = G6SessionPhase.WAITING_FOR_AUTH
        expect = Expect.AuthRx
        return turn(
            listOf(writeAuth(G6Messages.authRequest(token, slot))),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "auth request slot=${slot.raw}")),
        )
    }

    fun accept(characteristic: G6Characteristic, payload: ByteArray): G6Turn {
        if (payload.isEmpty()) {
            return turn(emptyList(), listOf(note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "empty indication", continued = true)))
        }
        if (characteristic == G6Characteristic.BACKFILL) {
            return if (assembler != null) onFrame(payload) else ignore(characteristic)
        }
        return when (expect) {
            Expect.AuthRx -> if (characteristic == G6Characteristic.AUTHENTICATION) onAuthRx(payload) else ignore(characteristic)
            Expect.ChallengeRx -> if (characteristic == G6Characteristic.AUTHENTICATION) onChallenge(payload) else ignore(characteristic)
            is Expect.Control -> if (characteristic == G6Characteristic.CONTROL) onControl(payload) else ignore(characteristic)
            else -> ignore(characteristic)
        }
    }

    fun bondFinished(accepted: Boolean): G6Turn {
        if (expect != Expect.Bond) return ignore(null)
        if (!accepted) return fail(G6LogMarkers.ERROR, "bond was not accepted", control = false)
        snapshot = snapshot.copy(bonded = true)
        val acceptedEvent = note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "bond accepted")
        val control = beginControl()
        return after(listOf(acceptedEvent), control)
    }

    private fun onAuthRx(payload: ByteArray): G6Turn {
        val parsed = G6Messages.parseAuthRequestRx(payload)
            ?: return fail(G6LogMarkers.ERROR, "auth response did not parse", control = false)
        val expected = expectedTokenHash
        if (expected == null || !parsed.tokenHash.contentEquals(expected)) {
            return fail(G6LogMarkers.ERROR, "token hash does not match", control = false)
        }
        val hash = id.computeHash(parsed.challenge, aes)
            ?: return fail(G6LogMarkers.ERROR, "challenge hash could not be computed", control = false)
        phase = G6SessionPhase.WAITING_FOR_CHALLENGE
        expect = Expect.ChallengeRx
        snapshot = snapshot.copy(phase = phase)
        return turn(
            listOf(writeAuth(G6Messages.authChallenge(hash))),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "challenge sent")),
        )
    }

    private fun onChallenge(payload: ByteArray): G6Turn {
        val parsed = G6Messages.parseAuthChallengeRx(payload)
            ?: return fail(G6LogMarkers.ERROR, "challenge response did not parse", control = false)
        if (!parsed.isAuthenticated) {
            return fail(
                G6LogMarkers.ERROR,
                "transmitter rejected the challenge bonded=${parsed.isBonded}",
                control = false,
            )
        }
        snapshot = snapshot.copy(authenticated = true, bonded = parsed.isBonded)
        if (!parsed.isBonded) {
            if (!bondingAllowed) {
                phase = G6SessionPhase.BOND_DEFERRED
                expect = Expect.None
                snapshot = snapshot.copy(phase = phase)
                return turn(
                    emptyList(),
                    listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "bond deferred until the app is open")),
                )
            }
            phase = G6SessionPhase.WAITING_FOR_BOND
            expect = Expect.Bond
            snapshot = snapshot.copy(phase = phase)
            return turn(
                listOf(
                    writeAuth(G6Messages.keepAlive(G6SessionTiming.PAIRING_KEEP_ALIVE_SECONDS)),
                    writeAuth(G6Messages.bondRequest()),
                ),
                listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "bond requested keep-alive=60")),
            )
        }
        return beginControl()
    }

    private fun beginControl(): G6Turn {
        controlOpen = true
        val delayed = queue.delayed(nowMs()).map { command ->
            note(G6LogMarkers.SESSION, G6DialogueOutcome.FAIL, "command still waiting ${command.word()}", continued = true)
        }
        val time = sendTime()
        return after(delayed, time)
    }

    private fun sendTime(): G6Turn {
        phase = G6SessionPhase.READING
        expect = Expect.Control(setOf(G6Opcode.TRANSMITTER_TIME_RX), "transmitter time", required = true, kind = Kind.TIME)
        snapshot = snapshot.copy(phase = phase)
        return turn(
            listOf(writeControl(G6Messages.transmitterTimeRequest())),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "transmitter time requested")),
        )
    }

    private fun onControl(payload: ByteArray): G6Turn {
        val control = expect as Expect.Control
        val opcode = payload[0].toInt() and 0xff
        val crcOk = crcOk(payload, control.kind)
        if (opcode !in control.opcodes || !crcOk) {
            val why = if (!crcOk) "crc on ${control.label}" else "unexpected ${control.label}"
            if (control.required) return fail(G6LogMarkers.ERROR, why, control = true)
            val continued = note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, why, continued = true)
            val next = skip(control.kind)
            return after(listOf(continued), next)
        }
        return when (control.kind) {
            Kind.TIME -> onTime(payload)
            Kind.COMMAND -> onCommand(payload)
            Kind.BATTERY -> onBattery(payload)
            Kind.GLUCOSE -> onGlucose(payload)
            Kind.BACKFILL -> onBackfillAck(payload)
            Kind.CALIBRATION -> onCalibration(payload)
            Kind.VERSION -> onVersion(payload)
        }
    }

    private fun onTime(payload: ByteArray): G6Turn {
        val time = G6Messages.parseTransmitterTimeRx(payload)
            ?: return fail(G6LogMarkers.ERROR, "transmitter time did not parse", control = true)
        snapshot = snapshot.copy(
            transmitterTimeDexSeconds = time.currentTime,
            sessionStartDexSeconds = if (time.hasValidSensorSession) time.sessionStartTime else null,
            hasSensorSession = time.hasValidSensorSession,
        )
        val event = note(
            G6LogMarkers.SESSION,
            G6DialogueOutcome.OK,
            "transmitter time ${time.currentTime} session=${time.hasValidSensorSession}",
        )
        val next = afterTime()
        return after(listOf(event), next)
    }

    private fun afterTime(): G6Turn {
        val dequeued = queue.dequeue(nowMs())
        val dropped = dequeued.second.map { gone ->
            // An event, not only a log line. Without it the caller keeps the Queued it wrote when
            // the person pressed, so the screen says "waiting" for a command that is now gone, and
            // the entry is never removed from the store either.
            commandEvents += G6CommandEvent.NotSent(gone.command.kind(), G6CommandWaitReason.FINGERSTICK_TOO_OLD, keptInQueue = false)
            note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "calibration expired", continued = true)
        }
        val command = dequeued.first
        if (command != null) {
            val send = sendCommand(command)
            return after(dropped, send)
        }
        val battery = sendBattery()
        return after(dropped, battery)
    }

    /**
     * Sends [command], stamping it with the transmitter clock this cycle just read.
     *
     * A caller outside the driver has no fresh transmitter clock, so it passes
     * [G6Command.AT_SEND_TIME] and the stamp is resolved here, from the `transmitterTimeDexSeconds`
     * that `onTime` wrote a moment ago in this same cycle.
     *
     * With no clock the command is NOT sent and stays in the queue. Substituting 0 would be worse
     * than refusing: a start at 0 is a well formed call that the transmitter answers with
     * `STALE_START`, and nothing reads that answer, so the person would be told a sensor was
     * started while nothing happened.
     */
    private fun sendCommand(command: G6Command): G6Turn {
        val clock = snapshot.transmitterTimeDexSeconds
        val stamp = when (command) {
            is G6Command.StartSensor -> command.startDexSeconds
            is G6Command.StopSensor  -> command.stopDexSeconds
            is G6Command.Calibrate   -> command.atDexSeconds
            G6Command.Reset          -> 0L
        }
        val resolved = if (stamp == G6Command.AT_SEND_TIME) clock else stamp
        if (resolved == null) {
            queue.enqueue(command, nowMs(), notifyIfUndelivered = true)
            commandEvents += G6CommandEvent.NotSent(command.kind(), G6CommandWaitReason.NO_TRANSMITTER_CLOCK, keptInQueue = true)
            return after(
                listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.FAIL, "command ${command.word()} not sent: $NO_TRANSMITTER_CLOCK", continued = true)),
                sendBattery(),
            )
        }
        val bytes = when (command) {
            is G6Command.StartSensor -> G6Messages.sessionStart(resolved, command.unixSeconds, command.sensorCode)
            is G6Command.StopSensor -> G6Messages.sessionStop(resolved)
            is G6Command.Calibrate -> G6Messages.calibrate(command.glucoseMgDl, resolved)
            G6Command.Reset -> G6Messages.resetRequest()
        }
        commandEvents += G6CommandEvent.Sent(command.kind(), resolved)
        expect = Expect.Control(command.responseOpcodes(), command.word(), required = true, kind = Kind.COMMAND)
        return turn(
            listOf(writeControl(bytes)),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "command ${command.word()}")),
        )
    }

    private fun onCommand(payload: ByteArray): G6Turn {
        val opcode = payload[0].toInt() and 0xff
        val event = when (opcode) {
            G6Opcode.SESSION_START_RX -> {
                val start = G6Messages.parseSessionStartRx(payload)
                    ?: return fail(G6LogMarkers.ERROR, "session start did not parse", control = true)
                val accepted = start.response?.isAccepted == true
                commandEvents += G6CommandEvent.Answered(
                    kind = G6CommandKind.START,
                    received = start.received,
                    accepted = accepted,
                    sessionStartDexSeconds = start.sessionStartTime,
                    transmitterTimeDexSeconds = start.transmitterTime,
                )
                note(
                    G6LogMarkers.SESSION,
                    if (accepted) G6DialogueOutcome.OK else G6DialogueOutcome.FAIL,
                    "session start received=${start.received} accepted=$accepted",
                    continued = !accepted,
                )
            }
            G6Opcode.SESSION_STOP_RX -> {
                val stop = G6Messages.parseSessionStopRx(payload)
                    ?: return fail(G6LogMarkers.ERROR, "session stop did not parse", control = true)
                val accepted = stop.response?.isAccepted == true
                commandEvents += G6CommandEvent.Answered(
                    kind = G6CommandKind.STOP,
                    received = stop.received,
                    accepted = accepted,
                    sessionStartDexSeconds = null,
                    transmitterTimeDexSeconds = null,
                )
                note(
                    G6LogMarkers.SESSION,
                    if (accepted) G6DialogueOutcome.OK else G6DialogueOutcome.FAIL,
                    "session stop received=${stop.received}",
                    continued = !accepted,
                )
            }
            G6Opcode.CALIBRATE_GLUCOSE_RX -> {
                if (!G6Messages.parseCalibrateRx(payload)) {
                    return fail(G6LogMarkers.ERROR, "calibration response did not parse", control = true)
                }
                // The frame is well formed and the CRC holds, so the transmitter DID answer. This
                // app does not decode what the answer byte means, so `accepted` says only that,
                // and the byte is carried up so a caller can word it without inventing a meaning.
                commandEvents += G6CommandEvent.Answered(
                    kind = G6CommandKind.CALIBRATE,
                    received = payload[1].toInt() and 0xff,
                    accepted = true,
                    sessionStartDexSeconds = null,
                    transmitterTimeDexSeconds = null,
                )
                note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "calibration answered received=${payload[1].toInt() and 0xff}")
            }
            G6Opcode.RESET_RX -> {
                val reset = G6Messages.parseResetRx(payload)
                    ?: return fail(G6LogMarkers.ERROR, "reset did not parse", control = true)
                commandEvents += G6CommandEvent.Answered(
                    kind = G6CommandKind.RESET,
                    received = reset.status,
                    accepted = true,
                    sessionStartDexSeconds = null,
                    transmitterTimeDexSeconds = null,
                )
                note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "reset status=${reset.status}")
            }
            else -> return fail(G6LogMarkers.ERROR, "command response ${opcode}", control = true)
        }
        val next = afterTime()
        return after(listOf(event), next)
    }

    private fun sendBattery(): G6Turn {
        if (!readBattery || batteryDone) return sendGlucose()
        batteryDone = true
        expect = Expect.Control(setOf(G6Opcode.BATTERY_STATUS_RX), "battery", required = false, kind = Kind.BATTERY)
        return turn(
            listOf(writeControl(G6Messages.batteryRequest())),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "battery requested")),
        )
    }

    private fun onBattery(payload: ByteArray): G6Turn {
        val battery = G6Messages.parseBatteryRx(payload)
            ?: return skipWith(Kind.BATTERY, "battery did not parse")
        snapshot = snapshot.copy(
            batteryVoltageAHundredths = battery.voltageA,
            runtimeDays = battery.runtimeDays,
            temperatureC = battery.temperatureC,
        )
        val event = note(
            G6LogMarkers.SESSION,
            G6DialogueOutcome.OK,
            "battery ${battery.voltageA / 100}.${(battery.voltageA % 100).toString().padStart(2, '0')} V",
        )
        val glucose = sendGlucose()
        return after(listOf(event), glucose)
    }

    private fun sendGlucose(): G6Turn {
        expect = Expect.Control(
            setOf(G6Opcode.GLUCOSE_G6_RX, G6Opcode.GLUCOSE_RX),
            "glucose",
            required = true,
            kind = Kind.GLUCOSE,
        )
        return turn(
            listOf(writeControl(G6Messages.glucoseRequest())),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "glucose requested")),
        )
    }

    private fun onGlucose(payload: ByteArray): G6Turn {
        val glucose = G6Messages.parseGlucoseRx(payload)
            ?: return fail(G6LogMarkers.ERROR, "glucose did not parse", control = true)
        val point = glucose.point
        snapshot = snapshot.copy(
            sensorStateRaw = point.state.raw,
            inWarmup = point.state.isInWarmup,
            sensorFailed = point.state.isSensorFailed,
            needsCalibration = point.state.needsCalibration,
            stopped = point.state.isStopped,
            glucoseMgDl = point.mgDl,
            timestampDexSeconds = point.timestampDexSeconds,
            displayOnly = point.displayOnly,
            trendArrow = point.arrow,
            trendRateMgDlPerMin = point.rateMgDlPerMinute,
            sequence = glucose.sequence,
        )
        val reading = glucoseEvent(point)
        val lastStored = backfillAfterDex
        val next = if (
            lastStored != null && point.state.hasReliableGlucose &&
            point.timestampDexSeconds - lastStored > G6SessionTiming.BACKFILL_GAP_SECONDS
        ) {
            sendBackfill(lastStored + 1, point.timestampDexSeconds)
        } else {
            sendCalibration()
        }
        return after(listOf(reading), next)
    }

    private fun glucoseEvent(point: G6GlucosePoint): G6ProtocolEvent = when {
        point.state.isInWarmup -> note(G6LogMarkers.WARMUP, G6DialogueOutcome.OK, "warmup")
        point.state.isSensorFailed -> note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "sensor failed state=${point.state.raw}")
        point.mgDl != null -> note(G6LogMarkers.BG, G6DialogueOutcome.OK, "mg/dL=${point.mgDl} display=${point.displayOnly}")
        else -> note(G6LogMarkers.BG, G6DialogueOutcome.FAIL, "withheld state=${point.state.raw}", continued = true)
    }

    private fun sendBackfill(startDexSeconds: Long, endDexSeconds: Long): G6Turn {
        // Collect frames from now on: some arrive before the answer on the control characteristic.
        assembler = G6BackfillAssembler()
        backfillOutcome = G6BackfillOutcome.REJECTED
        expect = Expect.Control(setOf(G6Opcode.GLUCOSE_BACKFILL_RX), "backfill", required = false, kind = Kind.BACKFILL)
        return turn(
            listOf(writeControl(G6Messages.backfillRequest(startDexSeconds, endDexSeconds))),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "backfill requested")),
        )
    }

    private fun onBackfillAck(payload: ByteArray): G6Turn {
        val ack = G6Messages.parseBackfillRx(payload) ?: return skipWith(Kind.BACKFILL, "backfill did not parse")
        backfillAck = ack
        if (ack.bufferLength <= 0L) {
            assembler = null
            backfillOutcome = G6BackfillOutcome.NOTHING_STORED
        }
        val event = note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "backfill length=${ack.bufferLength}")
        val next = sendCalibration()
        return after(listOf(event), next)
    }

    private fun sendCalibration(): G6Turn {
        expect = Expect.Control(setOf(G6Opcode.CALIBRATION_DATA_RX), "calibration", required = false, kind = Kind.CALIBRATION)
        return turn(
            listOf(writeControl(G6Messages.calibrationDataRequest())),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "calibration data requested")),
        )
    }

    private fun onCalibration(payload: ByteArray): G6Turn {
        val data = G6Messages.parseCalibrationDataRx(payload)
        val event = if (data == null) {
            note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "calibration data did not parse", continued = true)
        } else {
            note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "calibration data mg/dL=${data.glucose}")
        }
        val next = sendVersion()
        return after(listOf(event), next)
    }

    private fun sendVersion(): G6Turn {
        if (!readVersion || versionDone) return afterVersion()
        versionDone = true
        expect = Expect.Control(setOf(G6Opcode.TRANSMITTER_VERSION_RX), "version", required = false, kind = Kind.VERSION)
        return turn(
            listOf(writeControl(G6Messages.versionRequest())),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "version requested")),
        )
    }

    private fun onVersion(payload: ByteArray): G6Turn {
        val version = G6Messages.parseVersionRx(payload)
        val event = if (version == null) {
            note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "version did not parse", continued = true)
        } else {
            knownAnubis = version.isAnubis
            snapshot = snapshot.copy(
                firmware = version.firmwareText(),
                expiryDays = version.expiryDays,
                anubis = version.isAnubis,
                effectiveSensorLifeDays = G6SensorLife.effectiveDays(version.expiryDays, sensorLifeDays),
            )
            note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "firmware ${version.firmwareText()} days=${version.expiryDays}")
        }
        val next = afterVersion()
        return after(listOf(event), next)
    }

    private fun afterVersion(): G6Turn {
        val ack = backfillAck
        val frames = assembler
        if (ack != null && frames != null && ack.bufferLength > 0L && frames.byteCount.toLong() < ack.bufferLength) {
            phase = G6SessionPhase.WAITING_FOR_BACKFILL
            expect = Expect.None
            snapshot = snapshot.copy(phase = phase)
            return turn(
                emptyList(),
                listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "waiting for backfill frames")),
            )
        }
        return finishBackfillThenDisconnect()
    }

    private fun onFrame(payload: ByteArray): G6Turn {
        val frames = assembler ?: return ignore(G6Characteristic.BACKFILL)
        frames.append(payload)
        val ack = backfillAck
        if (phase != G6SessionPhase.WAITING_FOR_BACKFILL || ack == null || frames.byteCount.toLong() < ack.bufferLength) {
            return turn(emptyList(), listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "backfill frame ${frames.frameCount}")))
        }
        return finishBackfillThenDisconnect()
    }

    private fun finishBackfillThenDisconnect(): G6Turn {
        val ack = backfillAck
        val events = ArrayList<G6ProtocolEvent>()
        var points = emptyList<G6GlucosePoint>()
        if (ack != null && ack.bufferLength > 0L) {
            val checked = checkBackfill(ack, assembler)
            backfillOutcome = checked.first
            points = checked.second
            events.add(
                when (backfillOutcome) {
                    G6BackfillOutcome.COMPLETE -> note(G6LogMarkers.BG, G6DialogueOutcome.OK, "backfill glucose ${points.size}")
                    G6BackfillOutcome.PARTIAL -> note(
                        G6LogMarkers.BG,
                        G6DialogueOutcome.FAIL,
                        "backfill partial ${assembler?.byteCount ?: 0} of ${ack.bufferLength} bytes, glucose ${points.size}",
                        continued = true,
                    )
                    else -> note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, checked.third, continued = true)
                },
            )
        }
        val disconnect = disconnect()
        return turn(disconnect.writes, events + disconnect.events, points)
    }

    /**
     * The outcome, the points to deliver, and the reason when there are none.
     *
     * A complete buffer needs its CRC, and its first and last records must be the start and the
     * end the answer gave (CGMBLEKit). A partial buffer cannot be checked by the CRC, which covers
     * the whole buffer. Its records are delivered as G6SensorKit does, but only when they start at
     * the answer's start, never go back in time, and stay inside the answer's window.
     */
    private fun checkBackfill(ack: G6BackfillRx, frames: G6BackfillAssembler?): Triple<G6BackfillOutcome, List<G6GlucosePoint>, String> {
        val got = frames?.byteCount?.toLong() ?: 0L
        if (frames == null || got == 0L) return Triple(G6BackfillOutcome.REJECTED, emptyList(), "no backfill frame arrived")
        if (got > ack.bufferLength) return Triple(G6BackfillOutcome.REJECTED, emptyList(), "backfill longer than announced")
        val points = frames.glucose()
        val inOrder = points.zipWithNext().all { (a, b) -> a.timestampDexSeconds <= b.timestampDexSeconds }
        if (got == ack.bufferLength) {
            if (frames.crc() != ack.bufferCrc) return Triple(G6BackfillOutcome.REJECTED, emptyList(), "backfill crc does not match")
            if (points.isEmpty()) return Triple(G6BackfillOutcome.COMPLETE, emptyList(), "")
            val timesMatch = inOrder &&
                points.first().timestampDexSeconds == ack.startTime &&
                points.last().timestampDexSeconds == ack.endTime
            if (!timesMatch) return Triple(G6BackfillOutcome.REJECTED, emptyList(), "backfill times do not match the answer")
            return Triple(G6BackfillOutcome.COMPLETE, points, "")
        }
        val usable = points.isNotEmpty() && inOrder &&
            points.first().timestampDexSeconds == ack.startTime &&
            points.last().timestampDexSeconds <= ack.endTime
        if (!usable) return Triple(G6BackfillOutcome.REJECTED, emptyList(), "partial backfill is not usable")
        return Triple(G6BackfillOutcome.PARTIAL, points, "")
    }

    private fun skip(kind: Kind): G6Turn = when (kind) {
        Kind.BATTERY -> sendGlucose()
        Kind.BACKFILL -> sendCalibration()
        Kind.CALIBRATION -> sendVersion()
        Kind.VERSION -> afterVersion()
        else -> fail(G6LogMarkers.ERROR, "required $kind", control = true)
    }

    private fun skipWith(kind: Kind, summary: String): G6Turn {
        val continued = note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, summary, continued = true)
        val next = skip(kind)
        return after(listOf(continued), next)
    }

    private fun disconnect(): G6Turn {
        phase = G6SessionPhase.CLOSED
        expect = Expect.None
        snapshot = snapshot.copy(phase = phase)
        return turn(
            listOf(writeControl(G6Messages.disconnect())),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "disconnect")),
        )
    }

    private fun fail(marker: String, summary: String, control: Boolean): G6Turn {
        phase = G6SessionPhase.FAILED
        expect = Expect.None
        snapshot = snapshot.copy(phase = phase, lastFailure = summary)
        val event = note(marker, G6DialogueOutcome.FAIL, summary)
        val writes = if (control && controlOpen) listOf(writeControl(G6Messages.disconnect())) else emptyList()
        return turn(writes, listOf(event))
    }

    private fun ignore(characteristic: G6Characteristic?): G6Turn {
        val name = characteristic?.name ?: "bond"
        return turn(
            emptyList(),
            listOf(note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "ignored $name", continued = true)),
        )
    }

    private fun crcOk(payload: ByteArray, kind: Kind): Boolean {
        if (kind == Kind.COMMAND && payload[0].toInt() and 0xff == G6Opcode.RESET_RX) return true
        return G6Crc16.check(payload)
    }

    private fun note(marker: String, outcome: G6DialogueOutcome, summary: String, continued: Boolean = false): G6ProtocolEvent {
        val level = when {
            outcome == G6DialogueOutcome.OK -> "INFO"
            continued -> "WARN"
            else -> "ERROR"
        }
        val text = "$marker: ${outcome.name} $summary"
        log.add(nowMs(), level, text)
        if (outcome == G6DialogueOutcome.FAIL && !continued) snapshot = snapshot.copy(lastFailure = summary)
        return G6ProtocolEvent(marker, level, outcome, text)
    }

    /**
     * [events] then the step [next]. Keeps the backfill points of [next]: a backfill can finish
     * inside any later step, because its frames may all have come before its answer.
     */
    private fun after(events: List<G6ProtocolEvent>, next: G6Turn): G6Turn =
        turn(next.writes, events + next.events, next.backfillGlucose)

    private fun turn(
        writes: List<G6Write>,
        events: List<G6ProtocolEvent>,
        backfillGlucose: List<G6GlucosePoint> = emptyList(),
    ): G6Turn {
        snapshot = snapshot.copy(phase = phase)
        return G6Turn(phase, writes, events, snapshot, backfillGlucose)
    }

    private fun writeAuth(bytes: ByteArray): G6Write = G6Write(G6Characteristic.AUTHENTICATION, bytes.copyOf())

    private fun writeControl(bytes: ByteArray): G6Write = G6Write(G6Characteristic.CONTROL, bytes.copyOf())

    /** The command as one lower case word, for a log line. The value is [G6Command.kind]. */
    /**
     * What happened to the commands of this connection, in order.
     *
     * Drained by the driver after each cycle. It is a list and not a field of `G6Turn` on purpose:
     * `after(events, next)` rebuilds the turn from `next`, so anything put on the turn here is
     * thrown away a line later, and with it the queue cleanup - the command would be sent again on
     * every connection, for ever.
     */
    private val commandEvents = ArrayList<G6CommandEvent>()

    /** Takes the events of this connection and empties the list. */
    fun drainCommandEvents(): List<G6CommandEvent> {
        val out = commandEvents.toList()
        commandEvents.clear()
        return out
    }

    private fun G6Command.word(): String = kind().name.lowercase()

    private fun G6Command.responseOpcodes(): Set<Int> = when (this) {
        is G6Command.StartSensor -> setOf(G6Opcode.SESSION_START_RX)
        is G6Command.StopSensor -> setOf(G6Opcode.SESSION_STOP_RX)
        is G6Command.Calibrate -> setOf(G6Opcode.CALIBRATE_GLUCOSE_RX)
        G6Command.Reset -> setOf(G6Opcode.RESET_RX)
    }

    private sealed class Expect {
        data object None : Expect()
        data object AuthRx : Expect()
        data object ChallengeRx : Expect()
        data object Bond : Expect()

        data class Control(val opcodes: Set<Int>, val label: String, val required: Boolean, val kind: Kind) : Expect()
    }

    private enum class Kind { TIME, COMMAND, BATTERY, GLUCOSE, BACKFILL, CALIBRATION, VERSION }

    companion object {

        /** Why a command was not sent: the cycle had no transmitter clock to stamp it with. */
        const val NO_TRANSMITTER_CLOCK: String = "no transmitter clock"

    }
}
