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
    private val aes: AesEcbBlock = platformAesEcbBlock(),
) {

    private val id = G6TransmitterId(transmitterId)
    private val queue = G6CommandQueue()
    private var expect: Expect = Expect.None
    private var controlOpen = false
    private var knownAnubis = false
    private var expectedTokenHash: ByteArray? = null
    private var backfillWindow: Pair<Long, Long>? = null
    private var backfillAck: G6BackfillRx? = null
    private var assembler: G6BackfillAssembler? = null
    private var batteryDone = false
    private var versionDone = false

    var phase: G6SessionPhase = G6SessionPhase.IDLE
        private set

    var snapshot: G6StatusSnapshot = G6StatusSnapshot(
        phase = G6SessionPhase.IDLE,
        model = id.model,
        transmitterId = transmitterId,
        slot = requestedSlot.resolved(false).raw,
        effectiveSensorLifeDays = G6SensorLife.effectiveDays(null, sensorLifeDays),
    )
        private set

    fun enqueue(command: G6Command, queuedAtMs: Long = nowMs(), notifyIfUndelivered: Boolean = false) {
        queue.enqueue(command, queuedAtMs, notifyIfUndelivered)
    }

    /** Ask for history after the next reliable glucose. Ignored when the glucose is withheld. */
    fun armBackfill(startDexSeconds: Long, endDexSeconds: Long) {
        backfillWindow = startDexSeconds to endDexSeconds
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
        if (characteristic == G6Characteristic.BACKFILL && assembler != null) {
            return onFrame(payload)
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
        return turn(control.writes, listOf(acceptedEvent) + control.events)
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
            note(G6LogMarkers.SESSION, G6DialogueOutcome.FAIL, "command still waiting ${command.kind()}", continued = true)
        }
        val time = sendTime()
        return turn(time.writes, delayed + time.events)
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
            return turn(next.writes, listOf(continued) + next.events)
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
        return turn(next.writes, listOf(event) + next.events)
    }

    private fun afterTime(): G6Turn {
        val dequeued = queue.dequeue(nowMs())
        val dropped = dequeued.second.map { dropped ->
            note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "calibration expired", continued = true)
        }
        val command = dequeued.first
        if (command != null) {
            val send = sendCommand(command)
            return turn(send.writes, dropped + send.events)
        }
        val battery = sendBattery()
        return turn(battery.writes, dropped + battery.events)
    }

    private fun sendCommand(command: G6Command): G6Turn {
        val bytes = when (command) {
            is G6Command.StartSensor -> G6Messages.sessionStart(command.startDexSeconds, command.unixSeconds, command.sensorCode)
            is G6Command.StopSensor -> G6Messages.sessionStop(command.stopDexSeconds)
            is G6Command.Calibrate -> G6Messages.calibrate(command.glucoseMgDl, command.atDexSeconds)
            G6Command.Reset -> G6Messages.resetRequest()
        }
        expect = Expect.Control(command.responseOpcodes(), command.kind(), required = true, kind = Kind.COMMAND)
        return turn(
            listOf(writeControl(bytes)),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "command ${command.kind()}")),
        )
    }

    private fun onCommand(payload: ByteArray): G6Turn {
        val opcode = payload[0].toInt() and 0xff
        val event = when (opcode) {
            G6Opcode.SESSION_START_RX -> {
                val start = G6Messages.parseSessionStartRx(payload)
                    ?: return fail(G6LogMarkers.ERROR, "session start did not parse", control = true)
                val accepted = start.response?.isAccepted == true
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
                note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "calibration accepted")
            }
            G6Opcode.RESET_RX -> {
                val reset = G6Messages.parseResetRx(payload)
                    ?: return fail(G6LogMarkers.ERROR, "reset did not parse", control = true)
                note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "reset status=${reset.status}")
            }
            else -> return fail(G6LogMarkers.ERROR, "command response ${opcode}", control = true)
        }
        val next = afterTime()
        return turn(next.writes, listOf(event) + next.events)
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
        return turn(glucose.writes, listOf(event) + glucose.events)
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
        val next = if (backfillWindow != null && point.state.hasReliableGlucose) sendBackfill() else sendCalibration()
        return turn(next.writes, listOf(reading) + next.events)
    }

    private fun glucoseEvent(point: G6GlucosePoint): G6ProtocolEvent = when {
        point.state.isInWarmup -> note(G6LogMarkers.WARMUP, G6DialogueOutcome.OK, "warmup")
        point.state.isSensorFailed -> note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "sensor failed state=${point.state.raw}")
        point.mgDl != null -> note(G6LogMarkers.BG, G6DialogueOutcome.OK, "mg/dL=${point.mgDl} display=${point.displayOnly}")
        else -> note(G6LogMarkers.BG, G6DialogueOutcome.FAIL, "withheld state=${point.state.raw}", continued = true)
    }

    private fun sendBackfill(): G6Turn {
        val window = backfillWindow ?: return sendCalibration()
        expect = Expect.Control(setOf(G6Opcode.GLUCOSE_BACKFILL_RX), "backfill", required = false, kind = Kind.BACKFILL)
        return turn(
            listOf(writeControl(G6Messages.backfillRequest(window.first, window.second))),
            listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "backfill requested")),
        )
    }

    private fun onBackfillAck(payload: ByteArray): G6Turn {
        val ack = G6Messages.parseBackfillRx(payload) ?: return skipWith(Kind.BACKFILL, "backfill did not parse")
        backfillAck = ack
        assembler = G6BackfillAssembler(ack.identifier)
        val event = note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "backfill length=${ack.bufferLength}")
        val next = sendCalibration()
        return turn(next.writes, listOf(event) + next.events)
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
        return turn(next.writes, listOf(event) + next.events)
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
        return turn(next.writes, listOf(event) + next.events)
    }

    private fun afterVersion(): G6Turn {
        val ack = backfillAck
        val frames = assembler
        if (ack != null && frames != null && ack.bufferLength > 0L && frames.byteCount.toLong() != ack.bufferLength) {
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
        if (phase != G6SessionPhase.WAITING_FOR_BACKFILL || ack == null || frames.byteCount.toLong() != ack.bufferLength) {
            return turn(emptyList(), listOf(note(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "backfill frame ${frames.frameCount}")))
        }
        return finishBackfillThenDisconnect()
    }

    private fun finishBackfillThenDisconnect(): G6Turn {
        val ack = backfillAck
        val frames = assembler
        val events = ArrayList<G6ProtocolEvent>()
        var points = emptyList<G6GlucosePoint>()
        if (ack != null && frames != null && ack.bufferLength > 0L) {
            val matched = frames.byteCount.toLong() == ack.bufferLength && frames.crc() == ack.bufferCrc
            if (matched) points = frames.glucose()
            events.add(
                if (matched) {
                    note(G6LogMarkers.BG, G6DialogueOutcome.OK, "backfill glucose ${points.size}")
                } else {
                    note(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "backfill crc does not match", continued = true)
                },
            )
        }
        val disconnect = disconnect()
        return turn(disconnect.writes, events + disconnect.events, points)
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
        return turn(next.writes, listOf(continued) + next.events)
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

    private fun G6Command.kind(): String = when (this) {
        is G6Command.StartSensor -> "start"
        is G6Command.StopSensor -> "stop"
        is G6Command.Calibrate -> "calibrate"
        G6Command.Reset -> "reset"
    }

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
}
