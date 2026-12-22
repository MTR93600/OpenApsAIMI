package app.aaps.plugins.source

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.dexcomg6.G6CommandKind
import app.aaps.plugins.dexcomg6.G6CommandOutcome
import app.aaps.plugins.dexcomg6.G6CommandWaitReason
import app.aaps.plugins.dexcomg6.parse.G6SessionStartResponse
import app.aaps.plugins.dexcomg6.parse.G6SessionStopResponse

/**
 * One sentence per thing the transmitter can answer.
 *
 * The driver module owns no sentence. It hands back the raw answer byte, and the mapping is here,
 * because the word "accepted" covers three different events: `G6SessionStartResponse.isAccepted`
 * is true for `STARTED`, for `ALREADY_IN_PROGRESS` and for `AUTO_CALIBRATION_IN_PROGRESS`. A
 * screen that printed "accepted" would tell someone a new session began in two cases where the
 * transmitter said the opposite.
 *
 * The same care applies to [G6CommandOutcome.Unknown] against [G6CommandOutcome.NotSent]. After
 * `NotSent` nothing reached the transmitter and asking again is safe. After `Unknown` bytes were
 * written and the answer was lost, so asking again may act twice. They never share a sentence.
 */
object DexcomG6CommandText {

    /** The sentence under a disabled button. Never null: a greyed out button is never silent. */
    fun refusal(reason: DexcomG6CommandRefusal): TextRef = when (reason) {
        DexcomG6CommandRefusal.LISTEN_ONLY        -> SourceStrings.dexcom_g6_refused_listen_only
        DexcomG6CommandRefusal.NO_TRANSMITTER_ID  -> SourceStrings.dexcom_g6_refused_no_id
        DexcomG6CommandRefusal.RADIO_OFF          -> SourceStrings.dexcom_g6_refused_radio_off
        DexcomG6CommandRefusal.NO_CONTACT_YET     -> SourceStrings.dexcom_g6_refused_no_contact
        DexcomG6CommandRefusal.BOND_DEFERRED      -> SourceStrings.dexcom_g6_refused_bond_deferred
        DexcomG6CommandRefusal.NO_SESSION_TO_STOP -> SourceStrings.dexcom_g6_refused_no_session
        DexcomG6CommandRefusal.ALREADY_WAITING    -> SourceStrings.dexcom_g6_refused_already_waiting
        DexcomG6CommandRefusal.NO_RECENT_CONTACT  -> SourceStrings.dexcom_g6_refused_no_recent_contact
    }

    /**
     * Why a command is still waiting, or was not sent.
     *
     * The driver writes these reasons in English for the log. Mapping them here is what keeps the
     * sentence a person reads whole in their own language: a translated "Waiting: " followed by an
     * English phrase is the half-translated line the ONE+ plugin already learned to avoid.
     */
    fun waitReason(reason: G6CommandWaitReason): TextRef = when (reason) {
        G6CommandWaitReason.NO_TRANSMITTER_CLOCK -> SourceStrings.dexcom_g6_wait_no_clock
        G6CommandWaitReason.FINGERSTICK_TOO_OLD  -> SourceStrings.dexcom_g6_wait_fingerstick_old
        G6CommandWaitReason.LISTEN_ONLY          -> SourceStrings.dexcom_g6_wait_listen_only
    }

    /** Why this fingerstick cannot go to the transmitter. Never null, for the same reason. */
    fun calibrationRefusal(reason: DexcomG6CalibrationRefusal): TextRef = when (reason) {
        DexcomG6CalibrationRefusal.OUT_OF_RANGE          -> SourceStrings.dexcom_g6_calibrate_out_of_range
        DexcomG6CalibrationRefusal.FINGERSTICK_TOO_OLD   -> SourceStrings.dexcom_g6_calibrate_too_old
        DexcomG6CalibrationRefusal.FINGERSTICK_IN_FUTURE -> SourceStrings.dexcom_g6_calibrate_in_future
        DexcomG6CalibrationRefusal.IN_WARMUP             -> SourceStrings.dexcom_g6_calibrate_in_warmup
        DexcomG6CalibrationRefusal.RATE_UNKNOWN          -> SourceStrings.dexcom_g6_calibrate_rate_unknown
        DexcomG6CalibrationRefusal.CHANGING_TOO_FAST     -> SourceStrings.dexcom_g6_calibrate_too_fast
    }

    /**
     * What the answer of the transmitter means, for an outcome that carries one.
     *
     * Null for an outcome with no answer yet ([G6CommandOutcome.None], `Queued`, `Sent`): those
     * are states of our own queue, not of the transmitter, and the screen words them separately.
     */
    fun answer(outcome: G6CommandOutcome): TextRef? = when (outcome) {
        is G6CommandOutcome.Accepted -> accepted(outcome.kind, outcome.received)
        is G6CommandOutcome.Refused  -> refusedAnswer(outcome.kind, outcome.received)
        is G6CommandOutcome.Unknown  -> SourceStrings.dexcom_g6_command_unknown
        else                         -> null
    }

    private fun accepted(kind: G6CommandKind, received: Int): TextRef = when (kind) {
        G6CommandKind.START -> when (G6SessionStartResponse.of(received)) {
            G6SessionStartResponse.STARTED                      -> SourceStrings.dexcom_g6_start_started
            G6SessionStartResponse.ALREADY_IN_PROGRESS          -> SourceStrings.dexcom_g6_start_already
            G6SessionStartResponse.AUTO_CALIBRATION_IN_PROGRESS -> SourceStrings.dexcom_g6_start_auto_calibration
            else                                                -> SourceStrings.dexcom_g6_answer_unknown
        }

        G6CommandKind.STOP -> when (G6SessionStopResponse.of(received)) {
            G6SessionStopResponse.STOPPED -> SourceStrings.dexcom_g6_stop_stopped
            else                          -> SourceStrings.dexcom_g6_answer_unknown
        }

        // This app does not decode the calibration answer byte, so the sentence says only that
        // the transmitter answered. Claiming the value was used would be more than we know.
        G6CommandKind.CALIBRATE -> SourceStrings.dexcom_g6_calibrate_answered
        G6CommandKind.RESET     -> SourceStrings.dexcom_g6_answer_unknown
    }

    private fun refusedAnswer(kind: G6CommandKind, received: Int): TextRef = when (kind) {
        G6CommandKind.START -> when (G6SessionStartResponse.of(received)) {
            G6SessionStartResponse.STALE_START             -> SourceStrings.dexcom_g6_start_stale
            G6SessionStartResponse.ERROR                   -> SourceStrings.dexcom_g6_start_error
            G6SessionStartResponse.TRANSMITTER_END_OF_LIFE -> SourceStrings.dexcom_g6_start_end_of_life
            else                                           -> SourceStrings.dexcom_g6_answer_unknown
        }

        G6CommandKind.STOP -> when (G6SessionStopResponse.of(received)) {
            G6SessionStopResponse.NO_SESSION -> SourceStrings.dexcom_g6_stop_no_session
            G6SessionStopResponse.STALE_STOP -> SourceStrings.dexcom_g6_stop_stale
            else                             -> SourceStrings.dexcom_g6_answer_unknown
        }

        else -> SourceStrings.dexcom_g6_answer_unknown
    }

    /** True when [answer] needs the raw byte as its only argument, written as `0xNN`. */
    fun answerNeedsRawByte(outcome: G6CommandOutcome): Boolean =
        answer(outcome) == SourceStrings.dexcom_g6_answer_unknown

    /** The raw answer byte of [outcome] as `0xNN`, or null when it carries none. */
    fun rawByte(outcome: G6CommandOutcome): String? = when (outcome) {
        is G6CommandOutcome.Accepted -> hex(outcome.received)
        is G6CommandOutcome.Refused  -> hex(outcome.received)
        else                         -> null
    }

    private fun hex(value: Int): String {
        val digits = value.toString(16).uppercase()
        return if (digits.length < 2) "0x0$digits" else "0x$digits"
    }
}
