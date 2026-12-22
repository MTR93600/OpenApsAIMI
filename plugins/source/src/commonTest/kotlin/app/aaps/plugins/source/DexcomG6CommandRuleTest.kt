package app.aaps.plugins.source

import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.source.compose.CgmWarmupInfo
import app.aaps.plugins.source.compose.CgmWarmupPhase
import app.aaps.plugins.dexcomg6.G6CommandKind
import app.aaps.plugins.dexcomg6.G6CommandQueue
import app.aaps.plugins.dexcomg6.G6CommandWaitReason
import app.aaps.plugins.dexcomg6.G6CommandOutcome
import app.aaps.plugins.dexcomg6.G6SessionPhase
import app.aaps.plugins.dexcomg6.G6StatusSnapshot
import app.aaps.plugins.dexcomg6.G6TransmitterModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the screen is allowed to offer, and what it is allowed to claim.
 *
 * `G6CgmDriver.enqueue` only writes to a store. Five things stop a command after that without
 * saying so, so the screen has to refuse before the gesture whenever it can, and must never call a
 * sensor started on the strength of our own record of asking.
 *
 * Hand-made states only: no real person's data.
 */
class DexcomG6CommandRuleTest {

    private val NOW = 2_000_000L

    private fun state(
        idMissing: Boolean = false,
        listenOnly: Boolean = false,
        radioRunning: Boolean = true,
        bondDeferred: Boolean = false,
        lastHeardAtMs: Long? = 2_000_000L,
        pending: G6CommandKind? = null,
        sessionUp: Boolean = true,
    ) = DexcomG6ScreenState(
        warmup = CgmWarmupInfo(phase = CgmWarmupPhase.READY, remainingMs = null),
        transmitterId = if (idMissing) "" else "ABC123",
        glucoseMgDl = 120,
        trend = TrendArrow.NONE,
        battery = null,
        runtimeDays = null,
        firmware = null,
        model = null,
        calibration = DexcomG6CalibrationUi.NONE,
        sessionUp = sessionUp,
        lastFailure = null,
        idMissing = idMissing,
        listenOnly = listenOnly,
        radioRunning = radioRunning,
        bondDeferred = bondDeferred,
        pendingCommandKind = pending,
        lastHeardAtMs = lastHeardAtMs,
    )

    private fun refusal(
        s: DexcomG6ScreenState,
        action: DexcomG6CommandAction = DexcomG6CommandAction.START,
    ) = dexcomG6CommandRefusal(s, action, NOW)

    // ----- the button is live only when every stop is clear -----

    @Test
    fun a_ready_transmitter_lets_both_commands_through() {
        assertNull(refusal(state(), DexcomG6CommandAction.START))
        assertNull(refusal(state(), DexcomG6CommandAction.STOP))
    }

    @Test
    fun listen_only_refuses_before_the_gesture() {
        // The driver returns before it writes, so the command would wait for ever.
        assertEquals(DexcomG6CommandRefusal.LISTEN_ONLY, refusal(state(listenOnly = true)))
    }

    @Test
    fun a_missing_transmitter_id_is_named_first() {
        // Without an id the cycle fails before anything else, so that is the honest reason.
        assertEquals(
            DexcomG6CommandRefusal.NO_TRANSMITTER_ID,
            refusal(state(idMissing = true, listenOnly = true)),
        )
    }

    @Test
    fun a_stopped_radio_refuses() {
        assertEquals(DexcomG6CommandRefusal.RADIO_OFF, refusal(state(radioRunning = false)))
    }

    @Test
    fun a_deferred_bond_refuses() {
        // The control channel never opens in this state. On an iPhone it cannot be repaired here.
        assertEquals(DexcomG6CommandRefusal.BOND_DEFERRED, refusal(state(bondDeferred = true)))
    }

    @Test
    fun a_transmitter_never_heard_refuses() {
        // No clock has been read, so the cycle could not stamp the command.
        assertEquals(DexcomG6CommandRefusal.NO_CONTACT_YET, refusal(state(lastHeardAtMs = null)))
    }

    @Test
    fun a_transmitter_silent_for_too_long_refuses() {
        // One reading hours ago used to keep every button live for ever, and the card then
        // answered a press with "it shows itself every five minutes" about a flat transmitter.
        assertNull(refusal(state(lastHeardAtMs = NOW - DEXCOM_G6_RECENT_CONTACT_MS)))
        assertEquals(
            DexcomG6CommandRefusal.NO_RECENT_CONTACT,
            refusal(state(lastHeardAtMs = NOW - DEXCOM_G6_RECENT_CONTACT_MS - 1)),
        )
    }

    @Test
    fun never_heard_and_heard_long_ago_are_different_reasons() {
        // They need different sentences: one means "wait for the first reading", the other means
        // "something is wrong with the transmitter".
        assertEquals(DexcomG6CommandRefusal.NO_CONTACT_YET, refusal(state(lastHeardAtMs = null)))
        assertEquals(
            DexcomG6CommandRefusal.NO_RECENT_CONTACT,
            refusal(state(lastHeardAtMs = NOW - 60L * 60L * 1000L)),
        )
    }

    @Test
    fun a_command_already_waiting_refuses() {
        // Queuing a second one would silently drop the first: G6CommandQueue removes same kinds.
        assertEquals(
            DexcomG6CommandRefusal.ALREADY_WAITING,
            refusal(state(pending = G6CommandKind.START)),
        )
    }

    @Test
    fun stop_is_refused_when_no_session_runs() {
        // G6SessionStopResponse.NO_SESSION is not accepted, so this would be a refusal we caused.
        assertEquals(
            DexcomG6CommandRefusal.NO_SESSION_TO_STOP,
            refusal(state(sessionUp = false), DexcomG6CommandAction.STOP),
        )
        assertNull(refusal(state(sessionUp = false), DexcomG6CommandAction.START), "start is fine with no session")
    }

    // ----- a fingerstick is judged on its value and its age, not only on the radio -----

    private fun calibrationRefusal(
        glucoseMgdl: Int = 120,
        ageMs: Long = 0L,
        warmup: Boolean = false,
        rate: Double? = 0.4,
    ) = dexcomG6CalibrationRefusal(
        state = state().copy(
            calibration = if (warmup) DexcomG6CalibrationUi.WARMUP else DexcomG6CalibrationUi.OK,
            trendRateMgDlPerMin = rate,
        ),
        glucoseMgdl = glucoseMgdl,
        bloodAtMs = NOW - ageMs,
        nowMs = NOW,
    )

    @Test
    fun a_plausible_fresh_fingerstick_is_let_through() {
        assertNull(calibrationRefusal())
        assertNull(calibrationRefusal(glucoseMgdl = DEXCOM_G6_CALIBRATION_MIN_MGDL))
        assertNull(calibrationRefusal(glucoseMgdl = DEXCOM_G6_CALIBRATION_MAX_MGDL))
    }

    @Test
    fun a_value_outside_the_window_is_refused_at_both_ends() {
        // The transmitter keeps a calibration for the life of the sensor, so a typing slip or a
        // unit mix-up cannot be taken back. 55 is what "5.5" becomes when the decimal point is
        // stripped, and it is inside the window, which is why the shared dialogue, not this rule,
        // is the thing that must carry the unit.
        assertEquals(DexcomG6CalibrationRefusal.OUT_OF_RANGE, calibrationRefusal(glucoseMgdl = 39))
        assertEquals(DexcomG6CalibrationRefusal.OUT_OF_RANGE, calibrationRefusal(glucoseMgdl = 401))
        assertEquals(DexcomG6CalibrationRefusal.OUT_OF_RANGE, calibrationRefusal(glucoseMgdl = 5))
    }

    @Test
    fun a_fingerstick_older_than_the_queue_will_send_is_refused_before_the_gesture() {
        // G6CommandQueue throws these away without sending. Accepting one here would tell the
        // person their calibration went out and leave them waiting for an answer that never comes.
        assertNull(calibrationRefusal(ageMs = G6CommandQueue.STALE_CALIBRATION_MS))
        assertEquals(
            DexcomG6CalibrationRefusal.FINGERSTICK_TOO_OLD,
            calibrationRefusal(ageMs = G6CommandQueue.STALE_CALIBRATION_MS + 1),
        )
    }

    @Test
    fun a_fingerstick_stamped_in_the_future_is_refused() {
        assertEquals(
            DexcomG6CalibrationRefusal.FINGERSTICK_IN_FUTURE,
            calibrationRefusal(ageMs = -(G6CommandQueue.CLOCK_SET_BACK_MS + 1)),
        )
    }

    @Test
    fun a_reading_with_no_trend_takes_no_calibration() {
        // Refusing is the safe answer, not the cautious one: without a rate nothing says whether
        // blood and sensor are describing the same moment, and the transmitter keeps what it is
        // taught for the life of the sensor.
        assertEquals(DexcomG6CalibrationRefusal.RATE_UNKNOWN, calibrationRefusal(rate = null))
    }

    @Test
    fun glucose_moving_fast_takes_no_calibration_in_either_direction() {
        // Blood and interstitial fluid lag each other, so while glucose moves the two numbers are
        // not the same number, and the sensor would be taught the wrong one.
        assertNull(calibrationRefusal(rate = DEXCOM_G6_MAX_RATE_MGDL_PER_MIN))
        assertNull(calibrationRefusal(rate = -DEXCOM_G6_MAX_RATE_MGDL_PER_MIN))
        assertEquals(
            DexcomG6CalibrationRefusal.CHANGING_TOO_FAST,
            calibrationRefusal(rate = DEXCOM_G6_MAX_RATE_MGDL_PER_MIN + 0.1),
        )
        assertEquals(
            DexcomG6CalibrationRefusal.CHANGING_TOO_FAST,
            calibrationRefusal(rate = -(DEXCOM_G6_MAX_RATE_MGDL_PER_MIN + 0.1)),
            "a fall is as wrong as a rise",
        )
    }

    @Test
    fun a_warming_sensor_takes_no_calibration() {
        // hasSensorSession is true during warm-up, so the radio gate alone lets this through.
        assertEquals(DexcomG6CalibrationRefusal.IN_WARMUP, calibrationRefusal(warmup = true))
    }

    // ----- a start is proved by the transmitter, never by our own record -----

    private fun snapshot(hasSession: Boolean, startDex: Long?) = G6StatusSnapshot(
        phase = G6SessionPhase.READING,
        model = G6TransmitterModel.G6,
        transmitterId = "ABC123",
        slot = 0,
        hasSensorSession = hasSession,
        sessionStartDexSeconds = startDex,
    )

    @Test
    fun an_accepted_answer_alone_does_not_prove_a_start() {
        val accepted = G6CommandOutcome.Accepted(G6CommandKind.START, received = 0x01, sessionStartDexSeconds = 100L, atMs = 1L)
        assertFalse(
            dexcomG6StartConfirmed(accepted, snapshot(hasSession = false, startDex = null)),
            "no session in the snapshot means no proof, whatever the answer said",
        )
    }

    @Test
    fun a_later_snapshot_with_a_session_proves_the_start() {
        val accepted = G6CommandOutcome.Accepted(G6CommandKind.START, received = 0x01, sessionStartDexSeconds = 100L, atMs = 1L)
        assertTrue(dexcomG6StartConfirmed(accepted, snapshot(hasSession = true, startDex = 100L)))
        assertTrue(dexcomG6StartConfirmed(accepted, snapshot(hasSession = true, startDex = 140L)))
    }

    @Test
    fun an_older_session_does_not_prove_the_start_we_asked_for() {
        // ALREADY_IN_PROGRESS: a session was running before we asked. It is not ours.
        val accepted = G6CommandOutcome.Accepted(G6CommandKind.START, received = 0x02, sessionStartDexSeconds = 100L, atMs = 1L)
        // Note the real shape: in a true ALREADY_IN_PROGRESS the snapshot reports the SAME start
        // as the answer, which is why the response code, not the arithmetic, has to decide.
        assertFalse(dexcomG6StartConfirmed(accepted, snapshot(hasSession = true, startDex = 40L)))
        assertFalse(dexcomG6StartConfirmed(accepted, snapshot(hasSession = true, startDex = 100L)))
    }

    @Test
    fun a_queued_or_sent_command_proves_nothing() {
        val snap = snapshot(hasSession = true, startDex = 100L)
        assertFalse(dexcomG6StartConfirmed(G6CommandOutcome.None, snap))
        assertFalse(dexcomG6StartConfirmed(G6CommandOutcome.Queued(G6CommandKind.START, 1L), snap))
        assertFalse(dexcomG6StartConfirmed(G6CommandOutcome.Sent(G6CommandKind.START, 1L, stampDexSeconds = 100L), snap))
        assertFalse(dexcomG6StartConfirmed(G6CommandOutcome.NotSent(G6CommandKind.START, G6CommandWaitReason.NO_TRANSMITTER_CLOCK, 1L), snap))
    }

    @Test
    fun a_session_that_was_already_running_never_confirms_the_start() {
        // ALREADY_IN_PROGRESS and AUTO_CALIBRATION_IN_PROGRESS are both "accepted", and both carry
        // the start of the session that was ALREADY running. Taking that as proof confirmed a
        // start the transmitter had just said it did not make.
        val already = G6CommandOutcome.Accepted(G6CommandKind.START, received = 0x02, sessionStartDexSeconds = 100L, atMs = 1L)
        val autoCal = G6CommandOutcome.Accepted(G6CommandKind.START, received = 0x06, sessionStartDexSeconds = 100L, atMs = 1L)
        val snap = snapshot(hasSession = true, startDex = 100L)

        assertFalse(dexcomG6StartConfirmed(already, snap), "the transmitter said it did not start a new one")
        assertFalse(dexcomG6StartConfirmed(autoCal, snap))
        assertTrue(
            dexcomG6StartConfirmed(
                G6CommandOutcome.Accepted(G6CommandKind.START, received = 0x01, sessionStartDexSeconds = 100L, atMs = 1L),
                snap,
            ),
            "only STARTED confirms",
        )
    }

    @Test
    fun an_unknown_start_is_proved_by_the_stamp_and_by_nothing_else() {
        // The bytes went out stamped with a transmitter clock, so a session that begins at or
        // after that stamp is ours. An older one is the session that was already there, and
        // reading it as proof turned "the connection ended before an answer" into a false
        // confirmation on the very next line of the card.
        val asked = G6CommandOutcome.Unknown(G6CommandKind.START, atMs = 1L, stampDexSeconds = 100L)

        assertFalse(dexcomG6StartConfirmed(asked, snapshot(hasSession = true, startDex = 40L)), "an older session is not ours")
        assertTrue(dexcomG6StartConfirmed(asked, snapshot(hasSession = true, startDex = 100L)))
        assertTrue(dexcomG6StartConfirmed(asked, snapshot(hasSession = true, startDex = 160L)))
        assertFalse(
            dexcomG6StartConfirmed(
                G6CommandOutcome.Unknown(G6CommandKind.START, atMs = 1L, stampDexSeconds = null),
                snapshot(hasSession = true, startDex = 100L),
            ),
            "with no stamp there is nothing to compare, so nothing is proved",
        )
    }

    @Test
    fun a_stop_never_counts_as_a_start() {
        val stopAccepted = G6CommandOutcome.Accepted(G6CommandKind.STOP, received = 0x01, sessionStartDexSeconds = 100L, atMs = 1L)
        assertFalse(dexcomG6StartConfirmed(stopAccepted, snapshot(hasSession = true, startDex = 100L)))
    }
}
