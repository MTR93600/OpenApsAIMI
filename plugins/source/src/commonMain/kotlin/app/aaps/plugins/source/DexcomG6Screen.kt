package app.aaps.plugins.source

import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.dexcomg6.G6SessionPhase
import app.aaps.plugins.dexcomg6.G6StatusSnapshot
import app.aaps.plugins.dexcomg6.G6TransmitterModel
import app.aaps.plugins.source.compose.CgmWarmupInfo
import app.aaps.plugins.source.compose.CgmWarmupPhase

/** Stock G6 warm-up. Two hours, counted on the transmitter clock. */
const val G6_WARMUP_SECONDS: Long = 2L * 60L * 60L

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
    val running: Boolean,
    val idMissing: Boolean,
)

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
    val leftSeconds = start + G6_WARMUP_SECONDS - now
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
    nowMs: Long,
): DexcomG6ScreenState {
    val phase = dexcomG6Phase(snapshot, running)
    val remaining = dexcomG6RemainingMs(snapshot)
    val id = transmitterId.trim()
    val glucose = snapshot?.glucoseMgDl
    return DexcomG6ScreenState(
        warmup = CgmWarmupInfo(
            phase = phase,
            remainingMs = remaining,
            endsAtEpochMs = if (remaining != null) nowMs + remaining else null,
        ),
        transmitterId = id,
        glucoseMgDl = glucose,
        trend = if (snapshot == null || glucose == null) {
            TrendArrow.NONE
        } else {
            DexcomG6Ingest.trendArrow(snapshot.trendRateMgDlPerMin)
        },
        battery = dexcomG6BatteryText(snapshot?.batteryVoltageAHundredths),
        runtimeDays = snapshot?.runtimeDays,
        firmware = snapshot?.firmware,
        model = dexcomG6ModelLabel(snapshot),
        calibration = dexcomG6Calibration(snapshot),
        sessionUp = snapshot?.hasSensorSession == true,
        lastFailure = snapshot?.lastFailure,
        running = running,
        idMissing = id.length != 6,
    )
}
