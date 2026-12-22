package app.aaps.plugins.dexcomg6

import app.aaps.plugins.dexcomg6.parse.G6SessionStartResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The command path must never claim more than it knows.
 *
 * A screen that says "sensor started" on the strength of `G6CgmDriver.enqueue` would be wrong on
 * five different days: listen-only mode returns before the driver writes, a deferred bond never
 * opens the control channel, a missing transmitter id fails the cycle, the queue drops an older
 * command of the same kind without a word, and the transmitter only shows itself every five
 * minutes. These tests hold the two rules that keep the claim honest.
 */
class G6CommandTruthTest {

    @Test
    fun a_stop_does_not_replace_a_start_in_the_queue() {
        val queue = G6CommandQueue()
        queue.enqueue(G6Command.StartSensor(G6Command.AT_SEND_TIME, 1_700_000_000L, G6SensorCode.NONE), 0L)
        queue.enqueue(G6Command.StopSensor(G6Command.AT_SEND_TIME), 0L)

        val first = queue.dequeue(1_000L).first
        val second = queue.dequeue(1_000L).first

        assertEquals(G6CommandKind.START, first?.kind())
        assertEquals(G6CommandKind.STOP, second?.kind(), "the stop must still be there, in order")
    }

    @Test
    fun a_newer_command_of_the_same_kind_replaces_the_older_one() {
        val queue = G6CommandQueue()
        queue.enqueue(G6Command.StartSensor(G6Command.AT_SEND_TIME, 1L, G6SensorCode.NONE), 0L)
        queue.enqueue(G6Command.StartSensor(G6Command.AT_SEND_TIME, 2L, G6SensorCode.NONE), 0L)

        val first = queue.dequeue(1_000L).first as G6Command.StartSensor
        assertEquals(2L, first.unixSeconds, "the newer start wins")
        assertEquals(null, queue.dequeue(1_000L).first, "and the older one is gone")
    }

    @Test
    fun the_kind_of_a_command_and_the_word_the_store_writes_cannot_drift() {
        // The store words are read back from lines written by older versions: they must not move.
        assertEquals(G6CommandKind.START, G6Command.StartSensor(0L, 0L, G6SensorCode.NONE).kind())
        assertEquals(G6CommandKind.STOP, G6Command.StopSensor(0L).kind())
        assertEquals(G6CommandKind.CALIBRATE, G6Command.Calibrate(100, 0L, 0L).kind())
        assertEquals(G6CommandKind.RESET, G6Command.Reset.kind())
    }

    @Test
    fun not_sent_and_unknown_are_never_the_same_thing() {
        // After NotSent nothing reached the transmitter and asking again is safe. After Unknown
        // bytes were written and the answer was lost, so asking again could start a second
        // session. A caller that treats them alike is the defect this type exists to prevent.
        val notSent: G6CommandOutcome = G6CommandOutcome.NotSent(G6CommandKind.START, G6CommandWaitReason.NO_TRANSMITTER_CLOCK, 1L)
        val unknown: G6CommandOutcome = G6CommandOutcome.Unknown(G6CommandKind.START, 1L, stampDexSeconds = 100L)

        assertNotEquals(notSent, unknown)
        assertTrue(notSent is G6CommandOutcome.NotSent)
        assertTrue(unknown is G6CommandOutcome.Unknown)
    }

    @Test
    fun an_accepted_start_keeps_the_raw_answer_byte() {
        // isAccepted is true for ALREADY_IN_PROGRESS and AUTO_CALIBRATION_IN_PROGRESS as well as
        // for STARTED. A caller that prints "accepted" tells someone a new session began when the
        // transmitter said the opposite, so the raw byte has to survive to the screen.
        val already = G6SessionStartResponse.of(0x02)
        val started = G6SessionStartResponse.of(0x01)
        assertTrue(already?.isAccepted == true, "ALREADY_IN_PROGRESS counts as accepted")
        assertTrue(started?.isAccepted == true)

        val outcome = G6CommandOutcome.Accepted(G6CommandKind.START, received = 0x02, sessionStartDexSeconds = 42L, atMs = 1L)
        assertEquals(0x02, outcome.received, "the byte must reach the caller, not a boolean")
        assertEquals(42L, outcome.sessionStartDexSeconds, "and the session that was already running")
    }
}
