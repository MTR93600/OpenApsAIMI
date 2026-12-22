package app.aaps.plugins.source

import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.dexcomg6.G6SessionPhase
import app.aaps.plugins.dexcomg6.G6CommandKind
import app.aaps.plugins.dexcomg6.G6CommandQueue
import app.aaps.plugins.dexcomg6.G6CommandOutcome
import app.aaps.plugins.dexcomg6.G6StatusSnapshot
import app.aaps.plugins.dexcomg6.parse.G6SessionStartResponse
import app.aaps.plugins.dexcomg6.G6TransmitterModel
import kotlin.math.abs
import app.aaps.plugins.source.compose.CgmWarmupInfo
import app.aaps.plugins.source.compose.CgmWarmupPhase

/** Stock G6 and Dexcom ONE warm-up. Two hours, counted on the transmitter clock. */
const val G6_WARMUP_SECONDS: Long = 2L * 60L * 60L

/** Anubis warm-up. Fifty minutes, like Trio's sensor start for Anubis. */
const val G6_ANUBIS_WARMUP_SECONDS: Long = 50L * 60L

/** The warm-up length of this transmitter. */
fun dexcomG6WarmupSeconds(anubis: Boolean): Long = if (anubis) G6_ANUBIS_WARMUP_SECONDS else G6_WARMUP_SECONDS

/** What the calibration row says. The screen turns this into words. */
enum class DexcomG6CalibrationUi {
    NONE,
    WARMUP,
    NEEDED,
    OK,
    FAILED,
    STOPPED,
}

/**
 * Facts the G6 status screen draws.
 *
 * It is the G6 snapshot mapped onto the shared warm-up type, so the screen can use
 * [CgmWarmupPhase] and the state chip without taking ONE+ types.
 */
data class DexcomG6ScreenState(
    val warmup: CgmWarmupInfo,
    val transmitterId: String,
    val glucoseMgDl: Int?,
    val trend: TrendArrow,
    val battery: String?,
    val runtimeDays: Int?,
    val firmware: String?,
    val model: String?,
    val calibration: DexcomG6CalibrationUi,
    val sessionUp: Boolean,
    val lastFailure: String?,
    val idMissing: Boolean,
    /** The full warm-up, for the progress ring: two hours, or fifty minutes on Anubis. */
    val warmupTotalMs: Long = G6_WARMUP_SECONDS * 1000L,
    /** True when the listen-only setting is on: the screen says what is lost. */
    val listenOnly: Boolean = false,
    /** True while the radio worker runs. A command cannot go out without it. */
    val radioRunning: Boolean = false,
    /**
     * True while the transmitter asked for a pairing the phone has not granted.
     *
     * Kept apart from the warm-up phase on purpose: [dexcomG6Phase] folds `BOND_DEFERRED` into
     * `PAIRING`, and the difference matters here. The control channel never opens in this state,
     * so a queued command waits for ever, and on an iPhone the pairing cannot be repaired from
     * the app at all.
     */
    val bondDeferred: Boolean = false,
    /** What the driver can honestly say about the last command. */
    val commandOutcome: G6CommandOutcome = G6CommandOutcome.None,
    /** The kind still waiting in the queue, when there is one. */
    val pendingCommandKind: G6CommandKind? = null,
    /** Phone time of the last snapshot that carried a transmitter clock. Null when never heard. */
    val lastHeardAtMs: Long? = null,
    /**
     * How fast glucose is moving, from the last snapshot, in mg/dL per minute.
     *
     * Never carried over from an older snapshot the way the displayed values are. A calibration is
     * judged on whether glucose is MOVING right now, so a rate that is merely the last one we knew
     * would answer a different question.
     */
    val trendRateMgDlPerMin: Double? = null,
    /**
     * True only when the transmitter itself reports the session we asked for.
     *
     * Never set from our own record of asking: see [dexcomG6StartConfirmed] for why an accepted
     * answer is not a started session.
     */
    val startConfirmed: Boolean = false,
)

/** The two commands a person can ask for from the screen. */
enum class DexcomG6CommandAction { START, STOP }

/**
 * Why a command cannot be asked for right now.
 *
 * Null from [dexcomG6CommandRefusal] means the button is live. Every other value is a sentence
 * the screen must print under the disabled button: a greyed out button is never silent.
 */
enum class DexcomG6CommandRefusal {
    /** Listen-only is on: the driver never writes, so the command would wait for ever. */
    LISTEN_ONLY,
    NO_TRANSMITTER_ID,
    /** The worker is not running, so no cycle will pick the command up. */
    RADIO_OFF,
    /** The transmitter has not been heard yet, so the cycle has no clock to stamp with. */
    NO_CONTACT_YET,
    /**
     * The transmitter has been heard, but not recently enough to act on.
     *
     * Without this, one reading hours ago kept every button live for ever, and the card answered
     * a press with "waiting for the transmitter, it shows itself every five minutes" about a
     * transmitter that was flat, out of range, or held by the Dexcom app.
     */
    NO_RECENT_CONTACT,
    /** The pairing is deferred. On an iPhone it cannot be repaired from the app. */
    BOND_DEFERRED,
    /** Stop was asked for while no session is running. */
    NO_SESSION_TO_STOP,
    /** One command of this kind is already waiting. */
    ALREADY_WAITING,
}

/**
 * Whether the screen may offer [action] now, or why not.
 *
 * The order is the order the stops really happen in, so the reason named is the first one a
 * command would hit. Null means the button is live.
 */
fun dexcomG6CommandRefusal(
    state: DexcomG6ScreenState,
    action: DexcomG6CommandAction,
    nowMs: Long,
): DexcomG6CommandRefusal? {
    val heard = state.lastHeardAtMs
    return when {
        state.idMissing                       -> DexcomG6CommandRefusal.NO_TRANSMITTER_ID
        state.listenOnly                      -> DexcomG6CommandRefusal.LISTEN_ONLY
        !state.radioRunning                   -> DexcomG6CommandRefusal.RADIO_OFF
        state.bondDeferred                    -> DexcomG6CommandRefusal.BOND_DEFERRED
        heard == null                         -> DexcomG6CommandRefusal.NO_CONTACT_YET
        nowMs - heard > DEXCOM_G6_RECENT_CONTACT_MS -> DexcomG6CommandRefusal.NO_RECENT_CONTACT
        state.pendingCommandKind != null      -> DexcomG6CommandRefusal.ALREADY_WAITING
        action == DexcomG6CommandAction.STOP && !state.sessionUp -> DexcomG6CommandRefusal.NO_SESSION_TO_STOP
        else                                  -> null
    }
}

/**
 * How long a transmitter may be silent and still be worth sending a command to.
 *
 * The transmitter shows itself about every five minutes, so this is two missed windows. The ONE+
 * plugin bounds its own calibration the same way, at eleven minutes.
 */
const val DEXCOM_G6_RECENT_CONTACT_MS: Long = 11L * 60L * 1000L

/**
 * The lowest and highest fingerstick the transmitter is given, in mg/dL.
 *
 * The Dexcom applications use the same window. A value outside it is almost always a typing slip
 * or a unit mix-up, and the transmitter keeps a calibration for the life of the sensor, so a wrong
 * one cannot be taken back.
 */
const val DEXCOM_G6_CALIBRATION_MIN_MGDL: Int = 40
const val DEXCOM_G6_CALIBRATION_MAX_MGDL: Int = 400

/**
 * Why a fingerstick cannot be handed over, on top of the reasons a stop also has.
 *
 * These are the checks `dexcomG6CommandRefusal` cannot make, because they are about the VALUE and
 * the TIME of the prick rather than about the state of the radio.
 */
enum class DexcomG6CalibrationRefusal {
    /** Outside [DEXCOM_G6_CALIBRATION_MIN_MGDL]..[DEXCOM_G6_CALIBRATION_MAX_MGDL]. */
    OUT_OF_RANGE,
    /** Older than the queue will send. `G6CommandQueue` would throw it away without sending. */
    FINGERSTICK_TOO_OLD,
    /** Stamped in the future, so the phone clock moved. The queue throws these away too. */
    FINGERSTICK_IN_FUTURE,
    /** The sensor is still warming up and has no fit yet for a calibration to correct. */
    IN_WARMUP,
    /**
     * The last reading carried no trend, so it is not known whether glucose is stable.
     *
     * Refusing is the safe answer, not the cautious one: the transmitter keeps the calibration, so
     * handing one over without knowing whether glucose is moving cannot be undone.
     */
    RATE_UNKNOWN,
    /** Glucose moves faster than [DEXCOM_G6_MAX_RATE_MGDL_PER_MIN], so blood and sensor disagree. */
    CHANGING_TOO_FAST,
}

/**
 * The fastest glucose may move and still allow a calibration, in mg/dL per minute.
 *
 * Blood and interstitial fluid lag each other, so while glucose is moving a fingerstick and what
 * the sensor sees are two different numbers, and the sensor would be taught the wrong one. Same
 * value as `OnePlusCalibrationGate.MAX_RATE_MGDL_PER_MIN`, for the same reason.
 */
const val DEXCOM_G6_MAX_RATE_MGDL_PER_MIN: Double = 2.0

/**
 * Whether this fingerstick may be handed to the transmitter, or why not.
 *
 * The age limits are the queue's own, so the screen refuses exactly what the driver would throw
 * away. Telling someone a calibration went out and letting it expire silently is the failure this
 * rule exists to prevent.
 *
 * The last two checks are the ONE+ gate's, for the same reason it has them: a fingerstick taken
 * while glucose is moving does not describe what the sensor sees, and the transmitter keeps what
 * it is taught for the life of the sensor.
 */
fun dexcomG6CalibrationRefusal(
    state: DexcomG6ScreenState,
    glucoseMgdl: Int,
    bloodAtMs: Long,
    nowMs: Long,
): DexcomG6CalibrationRefusal? {
    val rate = state.trendRateMgDlPerMin
    return when {
        state.calibration == DexcomG6CalibrationUi.WARMUP       -> DexcomG6CalibrationRefusal.IN_WARMUP
        glucoseMgdl < DEXCOM_G6_CALIBRATION_MIN_MGDL            -> DexcomG6CalibrationRefusal.OUT_OF_RANGE
        glucoseMgdl > DEXCOM_G6_CALIBRATION_MAX_MGDL            -> DexcomG6CalibrationRefusal.OUT_OF_RANGE
        bloodAtMs - nowMs > G6CommandQueue.CLOCK_SET_BACK_MS    -> DexcomG6CalibrationRefusal.FINGERSTICK_IN_FUTURE
        nowMs - bloodAtMs > G6CommandQueue.STALE_CALIBRATION_MS -> DexcomG6CalibrationRefusal.FINGERSTICK_TOO_OLD
        rate == null                                           -> DexcomG6CalibrationRefusal.RATE_UNKNOWN
        abs(rate) > DEXCOM_G6_MAX_RATE_MGDL_PER_MIN            -> DexcomG6CalibrationRefusal.CHANGING_TOO_FAST
        else                                                   -> null
    }
}

/** What the screen got back from the gesture itself, before any radio answer. */
sealed interface DexcomG6CommandRequest {

    /** The command is in the queue. It has NOT reached the transmitter. */
    data object Queued : DexcomG6CommandRequest

    /** The gesture was refused before anything was queued. */
    data class Refused(val reason: DexcomG6CommandRefusal) : DexcomG6CommandRequest
}

/**
 * Whether a start is proved by the transmitter itself, not by our own record of asking.
 *
 * Two answers look like a yes and are not. `ALREADY_IN_PROGRESS` and `AUTO_CALIBRATION_IN_PROGRESS`
 * both count as "accepted", and both carry the start time of the session that was ALREADY running:
 * taking that as the proof would confirm a start the transmitter said it did not make. Only
 * `STARTED` can confirm an answer.
 *
 * An `Unknown` is proved differently, and it CAN be proved: the bytes went out stamped with a
 * transmitter clock, so a session that begins at or after that stamp is the one we asked for, and
 * an older one is not. Without the stamp this used to accept any session at all, which turned the
 * sentence "the connection ended before an answer" into a false confirmation on the next line.
 *
 * The snapshot of the same cycle never counts: the transmitter time is read BEFORE the command is
 * sent, so the fields of that cycle describe the transmitter as it was before the start.
 */
fun dexcomG6StartConfirmed(
    outcome: G6CommandOutcome,
    snapshot: G6StatusSnapshot?,
): Boolean {
    if (snapshot?.hasSensorSession != true) return false
    val running = snapshot.sessionStartDexSeconds ?: return false
    return when (outcome) {
        is G6CommandOutcome.Accepted -> {
            val answered = outcome.sessionStartDexSeconds
            outcome.kind == G6CommandKind.START &&
                G6SessionStartResponse.of(outcome.received) == G6SessionStartResponse.STARTED &&
                answered != null &&
                running >= answered
        }

        is G6CommandOutcome.Unknown  -> {
            val stamp = outcome.stampDexSeconds
            outcome.kind == G6CommandKind.START && stamp != null && running >= stamp
        }

        else                         -> false
    }
}

/** The six-character id the radio and the AES key use. Lower case is the same transmitter. */
fun normalizedG6TransmitterId(raw: String): String = raw.trim().uppercase()

/** A notice worth posting. Pairing and reconnecting are not in this set, so they do not flap. */
enum class DexcomG6Notice { WARMUP, READY, SENSOR_FAILED }

/**
 * Warm-up, ready, or a real sensor failure. Null for a phase that should not touch the notices,
 * including a protocol error and a sensor that was stopped on purpose.
 */
fun dexcomG6Notice(phase: CgmWarmupPhase, sensorFailed: Boolean): DexcomG6Notice? = when {
    phase == CgmWarmupPhase.WARMING -> DexcomG6Notice.WARMUP
    phase == CgmWarmupPhase.READY -> DexcomG6Notice.READY
    phase == CgmWarmupPhase.FAILED && sensorFailed -> DexcomG6Notice.SENSOR_FAILED
    else -> null
}

/** Remembers the last stable notice so a reconnect does not post it again. */
class DexcomG6NoticeGate {
    private var last: DexcomG6Notice? = null

    fun onReading(phase: CgmWarmupPhase, sensorFailed: Boolean): DexcomG6Notice? {
        val next = dexcomG6Notice(phase, sensorFailed) ?: return null
        if (next == last) return null
        last = next
        return next
    }

    fun clear() {
        last = null
    }
}

fun dexcomG6Phase(snapshot: G6StatusSnapshot?, running: Boolean): CgmWarmupPhase {
    if (snapshot == null) return if (running) CgmWarmupPhase.CONNECTING else CgmWarmupPhase.IDLE
    if (snapshot.sensorFailed || snapshot.stopped || snapshot.phase == G6SessionPhase.FAILED) {
        return CgmWarmupPhase.FAILED
    }
    if (snapshot.inWarmup) return CgmWarmupPhase.WARMING
    return when (snapshot.phase) {
        G6SessionPhase.IDLE ->
            if (running) CgmWarmupPhase.CONNECTING else CgmWarmupPhase.IDLE
        G6SessionPhase.WAITING_FOR_AUTH,
        G6SessionPhase.WAITING_FOR_CHALLENGE,
        G6SessionPhase.WAITING_FOR_BOND,
        G6SessionPhase.BOND_DEFERRED,
        -> CgmWarmupPhase.PAIRING
        G6SessionPhase.READING,
        G6SessionPhase.WAITING_FOR_BACKFILL,
        -> if (snapshot.glucoseMgDl != null) CgmWarmupPhase.READY else CgmWarmupPhase.CONNECTING
        G6SessionPhase.FAILED -> CgmWarmupPhase.FAILED
        G6SessionPhase.CLOSED -> when {
            snapshot.glucoseMgDl != null || snapshot.hasSensorSession -> CgmWarmupPhase.READY
            snapshot.lastFailure != null || running -> CgmWarmupPhase.RECONNECTING
            else -> CgmWarmupPhase.IDLE
        }
    }
}

/** Time left in warm-up, from the transmitter clock. Null when the clock did not say. */
fun dexcomG6RemainingMs(snapshot: G6StatusSnapshot?): Long? {
    if (snapshot == null || !snapshot.inWarmup) return null
    val start = snapshot.sessionStartDexSeconds ?: return null
    val now = snapshot.transmitterTimeDexSeconds ?: return null
    val leftSeconds = start + dexcomG6WarmupSeconds(snapshot.anubis) - now
    return (leftSeconds * 1000L).coerceAtLeast(0L)
}

fun dexcomG6Calibration(snapshot: G6StatusSnapshot?): DexcomG6CalibrationUi = when {
    snapshot == null -> DexcomG6CalibrationUi.NONE
    snapshot.stopped -> DexcomG6CalibrationUi.STOPPED
    snapshot.sensorFailed -> DexcomG6CalibrationUi.FAILED
    snapshot.inWarmup -> DexcomG6CalibrationUi.WARMUP
    snapshot.needsCalibration -> DexcomG6CalibrationUi.NEEDED
    snapshot.hasSensorSession || snapshot.glucoseMgDl != null -> DexcomG6CalibrationUi.OK
    else -> DexcomG6CalibrationUi.NONE
}

/** Battery voltage as text, from hundredths of a volt. Null when the transmitter did not say. */
fun dexcomG6BatteryText(hundredths: Int?): String? {
    if (hundredths == null || hundredths <= 0) return null
    val whole = hundredths / 100
    val frac = hundredths % 100
    val fracText = if (frac < 10) "0$frac" else "$frac"
    return "$whole.$fracText V"
}

fun dexcomG6ModelLabel(snapshot: G6StatusSnapshot?): String? = when {
    snapshot == null -> null
    snapshot.anubis -> "Anubis"
    snapshot.model == G6TransmitterModel.ONE -> "ONE"
    else -> "G6"
}

/** `1:05:09` when there are hours, `04:02` when there are not. */
fun dexcomG6DurationText(ms: Long): String {
    val total = (ms / 1000L).coerceAtLeast(0L)
    val hours = total / 3600L
    val minutes = (total % 3600L) / 60L
    val seconds = total % 60L
    val mm = if (minutes < 10) "0$minutes" else "$minutes"
    val ss = if (seconds < 10) "0$seconds" else "$seconds"
    return if (hours > 0) "$hours:$mm:$ss" else "$mm:$ss"
}

fun dexcomG6Screen(
    snapshot: G6StatusSnapshot?,
    transmitterId: String,
    running: Boolean,
    previous: DexcomG6ScreenState? = null,
    pluginStopped: Boolean = false,
    listenOnly: Boolean = false,
    commandOutcome: G6CommandOutcome = G6CommandOutcome.None,
    pendingCommandKind: G6CommandKind? = null,
    lastHeardAtMs: Long? = null,
): DexcomG6ScreenState {
    val id = normalizedG6TransmitterId(transmitterId)
    val idle = pluginStopped || id.length != 6
    val phase = if (idle) CgmWarmupPhase.IDLE else dexcomG6Phase(snapshot, running)
    val remaining = if (phase == CgmWarmupPhase.WARMING) dexcomG6RemainingMs(snapshot) else null
    val shown = if (id.length == 6) snapshot else null
    val held = previous?.takeIf { id.length == 6 && it.transmitterId == id }
    val freshGlucose = shown?.glucoseMgDl
    val glucose = freshGlucose ?: held?.glucoseMgDl
    val trend = when {
        shown != null && freshGlucose != null -> DexcomG6Ingest.trendArrow(shown.trendRateMgDlPerMin)
        glucose != null -> held?.trend ?: TrendArrow.NONE
        else -> TrendArrow.NONE
    }
    return DexcomG6ScreenState(
        warmup = CgmWarmupInfo(phase = phase, remainingMs = remaining),
        transmitterId = id,
        glucoseMgDl = glucose,
        trend = trend,
        battery = dexcomG6BatteryText(shown?.batteryVoltageAHundredths) ?: held?.battery,
        runtimeDays = shown?.runtimeDays ?: held?.runtimeDays,
        firmware = shown?.firmware ?: held?.firmware,
        model = dexcomG6ModelLabel(shown) ?: held?.model,
        calibration = if (idle) DexcomG6CalibrationUi.NONE else dexcomG6Calibration(shown),
        sessionUp = !idle && shown?.hasSensorSession == true,
        lastFailure = if (idle) null else shown?.lastFailure,
        idMissing = id.length != 6,
        warmupTotalMs = dexcomG6WarmupSeconds(shown?.anubis == true) * 1000L,
        listenOnly = listenOnly,
        radioRunning = running && !pluginStopped,
        bondDeferred = !idle && shown?.phase == G6SessionPhase.BOND_DEFERRED,
        commandOutcome = commandOutcome,
        pendingCommandKind = pendingCommandKind,
        lastHeardAtMs = lastHeardAtMs,
        trendRateMgDlPerMin = shown?.trendRateMgDlPerMin,
        startConfirmed = dexcomG6StartConfirmed(commandOutcome, shown),
    )
}
