package app.aaps.plugins.source

import app.aaps.plugins.dexcomg6.G6CommandKind
import app.aaps.plugins.dexcomg6.G6CommandOutcome
import app.aaps.plugins.dexcomg6.G6CommandWaitReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The three answers the driver calls "accepted" must never share one sentence.
 *
 * `G6SessionStartResponse.isAccepted` is true for STARTED, for ALREADY_IN_PROGRESS and for
 * AUTO_CALIBRATION_IN_PROGRESS. Only the first one means a new session began. A screen that
 * printed "accepted" would tell someone their sensor started in the two cases where the
 * transmitter said the opposite.
 */
class DexcomG6CommandTextTest {

    private fun accepted(kind: G6CommandKind, received: Int) =
        G6CommandOutcome.Accepted(kind, received, sessionStartDexSeconds = null, atMs = 1L)

    @Test
    fun the_three_accepted_start_answers_get_three_different_sentences() {
        val started = DexcomG6CommandText.answer(accepted(G6CommandKind.START, 0x01))
        val already = DexcomG6CommandText.answer(accepted(G6CommandKind.START, 0x02))
        val auto = DexcomG6CommandText.answer(accepted(G6CommandKind.START, 0x06))

        assertNotEquals(started, already, "ALREADY_IN_PROGRESS is not a new session")
        assertNotEquals(started, auto, "AUTO_CALIBRATION_IN_PROGRESS is not a new session")
        assertNotEquals(already, auto)
    }

    @Test
    fun each_start_refusal_gets_its_own_sentence() {
        val stale = DexcomG6CommandText.answer(G6CommandOutcome.Refused(G6CommandKind.START, 0x03, 1L))
        val error = DexcomG6CommandText.answer(G6CommandOutcome.Refused(G6CommandKind.START, 0x04, 1L))
        val endOfLife = DexcomG6CommandText.answer(G6CommandOutcome.Refused(G6CommandKind.START, 0x05, 1L))

        assertNotEquals(stale, error)
        assertNotEquals(stale, endOfLife)
        assertNotEquals(error, endOfLife)
    }

    @Test
    fun the_two_stop_refusals_differ() {
        val noSession = DexcomG6CommandText.answer(G6CommandOutcome.Refused(G6CommandKind.STOP, 0x02, 1L))
        val stale = DexcomG6CommandText.answer(G6CommandOutcome.Refused(G6CommandKind.STOP, 0x03, 1L))
        assertNotEquals(noSession, stale)
    }

    @Test
    fun an_answer_this_app_does_not_know_says_so_and_names_the_byte() {
        val odd = G6CommandOutcome.Refused(G6CommandKind.START, 0x09, 1L)
        assertEquals(SourceStrings.dexcom_g6_answer_unknown, DexcomG6CommandText.answer(odd))
        assertTrue(DexcomG6CommandText.answerNeedsRawByte(odd))
        assertEquals("0x09", DexcomG6CommandText.rawByte(odd), "the byte is never rounded away")
    }

    @Test
    fun unknown_and_not_sent_never_share_a_sentence() {
        // After NotSent nothing reached the transmitter. After Unknown bytes went out and the
        // answer was lost, so asking again may act twice. The screen words NotSent itself, with
        // the reason, so answer() gives it no sentence at all.
        val unknown = DexcomG6CommandOutcomeOf.unknown()
        val notSent = G6CommandOutcome.NotSent(G6CommandKind.START, G6CommandWaitReason.NO_TRANSMITTER_CLOCK, 1L)

        assertEquals(SourceStrings.dexcom_g6_command_unknown, DexcomG6CommandText.answer(unknown))
        assertNull(DexcomG6CommandText.answer(notSent), "NotSent is not an answer of the transmitter")
    }

    @Test
    fun a_queued_or_sent_command_has_no_transmitter_answer() {
        assertNull(DexcomG6CommandText.answer(G6CommandOutcome.None))
        assertNull(DexcomG6CommandText.answer(G6CommandOutcome.Queued(G6CommandKind.START, 1L)))
        assertNull(DexcomG6CommandText.answer(G6CommandOutcome.Sent(G6CommandKind.START, 1L, stampDexSeconds = 100L)))
    }

    @Test
    fun every_refusal_of_a_button_has_a_sentence() {
        // A greyed out button that says nothing is a question with no answer.
        DexcomG6CommandRefusal.entries.forEach { reason ->
            val text = DexcomG6CommandText.refusal(reason)
            assertTrue(text.toString().isNotEmpty(), "no sentence for $reason")
        }
    }
}

/** Small helper so the test reads as the rule, not as a constructor. */
private object DexcomG6CommandOutcomeOf {

    fun unknown() = G6CommandOutcome.Unknown(G6CommandKind.START, 1L, stampDexSeconds = 100L)
}
