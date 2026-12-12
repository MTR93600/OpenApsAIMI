package app.aaps.plugins.dexcomg6

import app.aaps.plugins.dexcomg6.parse.G6BackfillRx
import app.aaps.plugins.dexcomg6.parse.G6Crc16
import app.aaps.plugins.dexcomg6.parse.G6Messages

/**
 * The listen-only session, without a radio: what the transmitter says while another app (the
 * official Dexcom app) drives the session on the same link. This is Trio's passive mode
 * (CGMBLEKit `passiveModeEnabled`).
 *
 * It never writes anything. It reads the transmitter time, the glucose, the battery, the version
 * and, when the other app asked for it, a backfill. A glucose without a time message on the same
 * link is dated with [dexEpochMs], the phone time of transmitter time 0 learned on an earlier link.
 * With neither, the snapshot has no transmitter time and the reading is not stored.
 *
 * What is lost in this mode: no backfill of our own, no start, stop or calibration commands, no
 * pairing. The other app must keep the transmitter paired and running.
 */
class G6ListenSession(
    transmitterId: String,
    private val nowMs: () -> Long,
    private val log: G6CommLog,
    knownAnubis: Boolean = false,
    private val dexEpochMs: Long? = null,
) {

    private val id = G6TransmitterId(transmitterId)
    private val assembler = G6BackfillAssembler()
    private var backfillAck: G6BackfillRx? = null
    private var heardTime = false

    var live: G6GlucosePoint? = null
        private set

    var backfill: List<G6GlucosePoint> = emptyList()
        private set

    var snapshot: G6StatusSnapshot = G6StatusSnapshot(
        phase = G6SessionPhase.READING,
        model = id.model,
        transmitterId = transmitterId,
        slot = 0,
        anubis = knownAnubis,
        transmitterTimeDexSeconds = estimatedTransmitterTime(),
    )
        private set

    /** Phone time of transmitter time 0, from the last time message heard here; null when none. */
    var learnedDexEpochMs: Long? = null
        private set

    /** Reads one packet. Returns what changed, with no write: this mode never writes. */
    fun accept(characteristic: G6Characteristic, payload: ByteArray): G6Turn {
        if (payload.isEmpty()) return quiet()
        return when (characteristic) {
            G6Characteristic.CONTROL -> onControl(payload)
            G6Characteristic.BACKFILL -> onFrame(payload)
            else -> quiet()
        }
    }

    /** The link went down. The snapshot is closed. */
    fun finish(): G6Turn {
        snapshot = snapshot.copy(phase = G6SessionPhase.CLOSED)
        return G6Turn(G6SessionPhase.CLOSED, emptyList(), emptyList(), snapshot)
    }

    private fun onControl(payload: ByteArray): G6Turn {
        val opcode = payload[0].toInt() and 0xff
        return when (opcode) {
            G6Opcode.TRANSMITTER_TIME_RX -> onTime(payload)
            G6Opcode.GLUCOSE_RX, G6Opcode.GLUCOSE_G6_RX -> onGlucose(payload)
            G6Opcode.BATTERY_STATUS_RX -> onBattery(payload)
            G6Opcode.TRANSMITTER_VERSION_RX -> onVersion(payload)
            G6Opcode.GLUCOSE_BACKFILL_RX -> onBackfillAck(payload)
            else -> quiet()
        }
    }

    private fun onTime(payload: ByteArray): G6Turn {
        if (!G6Crc16.check(payload)) return event(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "listen: crc on transmitter time")
        val time = G6Messages.parseTransmitterTimeRx(payload)
            ?: return event(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "listen: transmitter time did not parse")
        heardTime = true
        learnedDexEpochMs = nowMs() - time.currentTime * 1000L
        snapshot = snapshot.copy(
            transmitterTimeDexSeconds = time.currentTime,
            sessionStartDexSeconds = if (time.hasValidSensorSession) time.sessionStartTime else null,
            hasSensorSession = time.hasValidSensorSession,
        )
        return event(G6LogMarkers.SESSION, G6DialogueOutcome.OK, "listen: transmitter time ${time.currentTime} session=${time.hasValidSensorSession}")
    }

    private fun onGlucose(payload: ByteArray): G6Turn {
        val glucose = G6Messages.parseGlucoseRx(payload)
            ?: return event(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "listen: glucose did not parse")
        val point = glucose.point
        live = point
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
            transmitterTimeDexSeconds = if (heardTime) snapshot.transmitterTimeDexSeconds else estimatedTransmitterTime(),
        )
        val text = if (point.mgDl != null) "listen: mg/dL=${point.mgDl} display=${point.displayOnly}" else "listen: withheld state=${point.state.raw}"
        return event(G6LogMarkers.BG, if (point.mgDl != null) G6DialogueOutcome.OK else G6DialogueOutcome.FAIL, text)
    }

    private fun onBattery(payload: ByteArray): G6Turn {
        if (!G6Crc16.check(payload)) return quiet()
        val battery = G6Messages.parseBatteryRx(payload) ?: return quiet()
        snapshot = snapshot.copy(
            batteryVoltageAHundredths = battery.voltageA,
            runtimeDays = battery.runtimeDays,
            temperatureC = battery.temperatureC,
        )
        return quiet()
    }

    private fun onVersion(payload: ByteArray): G6Turn {
        if (!G6Crc16.check(payload)) return quiet()
        val version = G6Messages.parseVersionRx(payload) ?: return quiet()
        snapshot = snapshot.copy(firmware = version.firmwareText(), expiryDays = version.expiryDays, anubis = version.isAnubis)
        return quiet()
    }

    private fun onBackfillAck(payload: ByteArray): G6Turn {
        val ack = G6Messages.parseBackfillRx(payload) ?: return quiet()
        backfillAck = ack
        return tryFinishBackfill()
    }

    private fun onFrame(payload: ByteArray): G6Turn {
        assembler.append(payload)
        return tryFinishBackfill()
    }

    /** Only a complete buffer whose CRC and times match is used. The other app owns the backfill. */
    private fun tryFinishBackfill(): G6Turn {
        val ack = backfillAck ?: return quiet()
        if (ack.bufferLength <= 0L || assembler.byteCount.toLong() != ack.bufferLength) return quiet()
        if (assembler.crc() != ack.bufferCrc) return event(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "listen: backfill crc does not match")
        val points = assembler.glucose()
        val ok = points.isNotEmpty() &&
            points.zipWithNext().all { (a, b) -> a.timestampDexSeconds <= b.timestampDexSeconds } &&
            points.first().timestampDexSeconds == ack.startTime &&
            points.last().timestampDexSeconds == ack.endTime
        if (!ok) return event(G6LogMarkers.ERROR, G6DialogueOutcome.FAIL, "listen: backfill times do not match")
        backfill = points
        backfillAck = null
        val note = note(G6LogMarkers.BG, G6DialogueOutcome.OK, "listen: backfill glucose ${points.size}")
        return G6Turn(snapshot.phase, emptyList(), listOf(note), snapshot, points)
    }

    private fun estimatedTransmitterTime(): Long? {
        val epoch = dexEpochMs ?: return null
        val seconds = (nowMs() - epoch) / 1000L
        return if (seconds >= 0L) seconds else null
    }

    private fun quiet(): G6Turn = G6Turn(snapshot.phase, emptyList(), emptyList(), snapshot)

    private fun event(marker: String, outcome: G6DialogueOutcome, summary: String): G6Turn =
        G6Turn(snapshot.phase, emptyList(), listOf(note(marker, outcome, summary)), snapshot)

    private fun note(marker: String, outcome: G6DialogueOutcome, summary: String): G6ProtocolEvent {
        val level = if (outcome == G6DialogueOutcome.OK) "INFO" else "WARN"
        val text = "$marker: ${outcome.name} $summary"
        log.add(nowMs(), level, text)
        return G6ProtocolEvent(marker, level, outcome, text)
    }
}
