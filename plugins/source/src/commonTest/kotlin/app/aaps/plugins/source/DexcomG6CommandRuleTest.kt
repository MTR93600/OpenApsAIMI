package app.aaps.plugins.source

import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.source.compose.CgmWarmupInfo
import app.aaps.plugins.source.compose.CgmWarmupPhase
import app.aaps.plugins.dexcomg6.G6CommandKind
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

    private fun state(
        idMissing: Boolean = false,
        listenOnly: Boolean = false,
        radioRunning: Boolean = true,
        bondDeferred: Boolean = false,
        lastHeardAtMs: Long? = 1_000L,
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
    ) = dexcomG6CommandRefusal(s, action)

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
        assertFalse(dexcomG6StartConfirmed(accepted, snapshot(hasSession = true, startDex = 40L)))
    }

    @Test
    fun a_queued_or_sent_command_proves_nothing() {
        val snap = snapshot(hasSession = true, startDex = 100L)
        assertFalse(dexcomG6StartConfirmed(G6CommandOutcome.None, snap))
        assertFalse(dexcomG6StartConfirmed(G6CommandOutcome.Queued(G6CommandKind.START, 1L), snap))
        assertFalse(dexcomG6StartConfirmed(G6CommandOutcome.Sent(G6CommandKind.START, 1L), snap))
        assertFalse(dexcomG6StartConfirmed(G6CommandOutcome.NotSent(G6CommandKind.START, "no transmitter clock", 1L), snap))
    }

    @Test
    fun a_stop_never_counts_as_a_start() {
        val stopAccepted = G6CommandOutcome.Accepted(G6CommandKind.STOP, received = 0x01, sessionStartDexSeconds = 100L, atMs = 1L)
        assertFalse(dexcomG6StartConfirmed(stopAccepted, snapshot(hasSession = true, startDex = 100L)))
    }
}
