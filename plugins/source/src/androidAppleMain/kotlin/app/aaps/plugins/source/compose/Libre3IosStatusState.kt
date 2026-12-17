package app.aaps.plugins.source.compose

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.plugins.libre3.Libre3CommLog
import app.aaps.plugins.libre3.libre3LogLine
import app.aaps.plugins.libre3.Libre3LogMask
import app.aaps.plugins.libre3.Libre3WarmupState
import app.aaps.plugins.libre3.nfc.Libre3NfcFailure
import app.aaps.plugins.source.Libre3NfcAvailability
import app.aaps.plugins.source.Libre3NfcScanHook
import app.aaps.plugins.source.Libre3NfcScanOutcome
import app.aaps.plugins.source.Libre3ScanAside
import app.aaps.plugins.source.SourceStrings

/** Which sensor slot a card describes. */
enum class Libre3SlotKind {
    /** The sensor that feeds the loop. */
    PRODUCTION,

    /** The pre-soak sensor. Its readings are not inserted. */
    STAGING,
}

/** One slot, as the driver and the store reported it. Plain data, so the mapping can be tested. */
data class Libre3SlotInput(
    val kind: Libre3SlotKind,
    val phase: Libre3WarmupState.Phase,
    val sessionUp: Boolean,
    val serial: String?,
    val mac: String?,
    val message: String?,
    val remainingMs: Long?,
    val endsAtEpochMs: Long?,
)

/** Everything the iPhone status screen reads at one moment. */
data class Libre3IosStatusInput(
    val pluginStarted: Boolean,
    val production: Libre3SlotInput,
    val staging: Libre3SlotInput?,
    /** Text from `Libre3CgmDrivers.realDriverBlockedReason`, or null when the files are present. */
    val tablesBlockedReason: String?,
    val nfcHook: Libre3NfcScanHook?,
    val logLines: List<Libre3CommLog.Line>,
    val nowMs: Long,
)

/** One slot, ready to draw. Serial and address are already masked. */
data class Libre3SlotCard(
    val kind: Libre3SlotKind,
    val title: TextRef,
    val phase: Libre3WarmupState.Phase,
    val phaseLabel: TextRef,
    val sessionUp: Boolean,
    val hasSensor: Boolean,
    val maskedSerial: String,
    val maskedMac: String,
    val message: String?,
    /** `mm:ss` while the sensor is warming up, else null. */
    val countdown: String?,
)

/** The whole status screen at one moment. */
data class Libre3IosStatusUi(
    val pluginStarted: Boolean,
    val production: Libre3SlotCard,
    val staging: Libre3SlotCard?,
    /** Shown when the pairing files are missing. The argument is the file list. */
    val tablesBanner: TextRef?,
    val nfc: Libre3NfcAvailability,
    val logLines: List<String>,
)

/** What to show after one scan attempt. The serial is already masked. */
sealed class Libre3ScanNotice {

    data class Failed(val text: TextRef) : Libre3ScanNotice()

    data class Stored(val maskedSerial: String, val family: TextRef) : Libre3ScanNotice()
}

/**
 * Turns driver and store facts into the iPhone Libre 3 status screen.
 *
 * Serials and addresses on the card go through [Libre3LogMask]. A screenshot of this screen must
 * not carry the full value. The log lines are already scrubbed by [Libre3CommLog] before they
 * arrive here; this object only lays them out.
 */
object Libre3IosStatusState {

    fun assemble(input: Libre3IosStatusInput): Libre3IosStatusUi = Libre3IosStatusUi(
        pluginStarted = input.pluginStarted,
        production = card(input.production, input.nowMs),
        staging = input.staging?.let { card(it, input.nowMs) },
        tablesBanner = input.tablesBlockedReason?.let { reason ->
            SourceStrings.libre3_ios_tables_blocked.withArgs(pairingFileNames(reason))
        },
        nfc = nfc(input.nfcHook),
        logLines = input.logLines.map(::formatLogLine),
    )

    /**
     * No hook means NFC is not in this build. A hook that is present but not usable keeps its own
     * reason, or the same sentence when it did not give one.
     */
    fun nfc(hook: Libre3NfcScanHook?): Libre3NfcAvailability {
        if (hook == null) {
            return Libre3NfcAvailability(available = false, reason = SourceStrings.libre3_ios_nfc_unavailable)
        }
        val reported = hook.availability()
        if (reported.available) return reported
        return reported.copy(reason = reported.reason ?: SourceStrings.libre3_ios_nfc_unavailable)
    }

    /** The sentence for one scan result. The stored serial is masked here. */
    fun noticeFor(outcome: Libre3NfcScanOutcome): Libre3ScanNotice = when (outcome) {
        is Libre3NfcScanOutcome.Failed -> Libre3ScanNotice.Failed(failureText(outcome.failure))
        Libre3NfcScanOutcome.Unavailable -> Libre3ScanNotice.Failed(SourceStrings.libre3_ios_nfc_unavailable)
        is Libre3NfcScanOutcome.Stored -> Libre3ScanNotice.Stored(
            maskedSerial = Libre3LogMask.serial(outcome.serial),
            family = if (outcome.generation >= 1) SourceStrings.libre3_family_plus else SourceStrings.libre3_family_three,
        )
    }

    /** The sentence Android shows when a scan is stored but the sensor is not started. */
    fun noticeForAside(aside: Libre3ScanAside): Libre3ScanNotice = Libre3ScanNotice.Failed(
        when (aside) {
            Libre3ScanAside.SENSOR_SAVED -> SourceStrings.libre3_plugin_stopped_sensor_saved
            Libre3ScanAside.PLUGIN_STOPPED -> SourceStrings.libre3_plugin_stopped
            Libre3ScanAside.STAGING_IS_PRODUCTION -> SourceStrings.libre3_staging_is_production
        },
    )

    /** One kept log line: `HH:mm:ss.SSS LEVEL text`. The same shape as the file log. */
    fun formatLogLine(line: Libre3CommLog.Line): String =
        libre3LogLine(line.atMs, line.level, line.text)

    /**
     * The file names inside `Libre3CgmDrivers.realDriverBlockedReason`.
     *
     * That method already returns a full sentence. The banner has its own sentence, so only the
     * names after the last colon are kept. A reason with no colon is shown whole.
     */
    fun pairingFileNames(reason: String): String {
        val mark = ": "
        val at = reason.lastIndexOf(mark)
        return if (at >= 0 && at + mark.length < reason.length) reason.substring(at + mark.length) else reason
    }

    private fun card(slot: Libre3SlotInput, nowMs: Long): Libre3SlotCard {
        val info = Libre3WarmupState(
            phase = slot.phase,
            remainingMs = slot.remainingMs,
            endsAtEpochMs = slot.endsAtEpochMs,
            message = slot.message,
        ).toCgmWarmupInfo()
        val left = if (slot.phase == Libre3WarmupState.Phase.WARMING) {
            Libre3WarmupCountdown.remainingMs(info, nowMs)
        } else {
            null
        }
        val serial = slot.serial?.takeIf { it.isNotBlank() }
        return Libre3SlotCard(
            kind = slot.kind,
            title = slotTitle(slot.kind),
            phase = slot.phase,
            phaseLabel = phaseLabel(slot.phase),
            sessionUp = slot.sessionUp,
            hasSensor = serial != null,
            maskedSerial = Libre3LogMask.serial(serial),
            maskedMac = Libre3LogMask.mac(slot.mac),
            message = slot.message?.takeIf { it.isNotBlank() }?.let(Libre3CommLog::scrub),
            countdown = left?.let { Libre3WarmupCountdown.format(it) },
        )
    }

    private fun slotTitle(kind: Libre3SlotKind): TextRef = when (kind) {
        Libre3SlotKind.PRODUCTION -> SourceStrings.libre3_slot_production_short
        Libre3SlotKind.STAGING    -> SourceStrings.libre3_slot_staging_short
    }

    private fun phaseLabel(phase: Libre3WarmupState.Phase): TextRef = when (phase) {
        Libre3WarmupState.Phase.IDLE         -> SourceStrings.libre3_phase_idle
        Libre3WarmupState.Phase.PAIRING      -> SourceStrings.libre3_phase_pairing
        Libre3WarmupState.Phase.CONNECTING   -> SourceStrings.libre3_phase_connecting
        Libre3WarmupState.Phase.RECONNECTING -> SourceStrings.libre3_phase_reconnecting
        Libre3WarmupState.Phase.WARMING      -> SourceStrings.libre3_phase_warming
        Libre3WarmupState.Phase.READY        -> SourceStrings.libre3_phase_ready
        Libre3WarmupState.Phase.FAILED       -> SourceStrings.libre3_phase_failed
    }

    private fun failureText(failure: Libre3NfcFailure): TextRef = when (failure) {
        Libre3NfcFailure.NOT_A_LIBRE3_SENSOR    -> SourceStrings.libre3_nfc_not_a_sensor
        Libre3NfcFailure.SENSOR_REFUSED         -> SourceStrings.libre3_nfc_sensor_refused
        Libre3NfcFailure.LINK_LOST              -> SourceStrings.libre3_nfc_link_lost
        Libre3NfcFailure.PHONE_STORAGE_FAILED   -> SourceStrings.libre3_nfc_storage_failed
        Libre3NfcFailure.SAME_SENSOR_OTHER_SLOT -> SourceStrings.libre3_nfc_same_sensor_other_slot
    }
}
