package app.aaps.pump.omnipod.dashctl.comm.session

import app.aaps.pump.omnipod.dashctl.comm.exceptions.CouldNotParseResponseException
import app.aaps.pump.omnipod.dashctl.comm.session.SessionTestKit.hex
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Port of the milos/o5 `SessionResponseCrcTest`: [Session.validateCrc], the O5-only check of the CRC
 * at the end of a pod answer. The vectors are real traffic captured by upstream (pod ids in the
 * bytes, no key). Upstream wraps a Mockito `MessageIO`; here the session gets a scripted channel.
 */
class SessionResponseCrcTest {

    private fun session(): Session = SessionTestKit.session(ScriptedSessionChannel())

    /** Omnipod 5 pod `002a1c6e`, from a Trio installation: pod answers. */
    private val podResponses = listOf(
        "002a1c6e300a1d2803f04000001d83ff83db",
        "002a1c6e380a1d1803f06800001d83ff036a",
        "002a1c6e000a1d2803f07800001d83ff03eb",
        "002a1c6e301802160209020000010c92000000030d0cc8000000000070410258"
    )

    /** The same pod, messages from the phone. */
    private val outgoingMessages = listOf(
        "002a1c6e2c030e0100802f",
        "002a1c6e34071f05494e532e02818b",
        "002a1c6e3c201a0e494e532e010091013840000c000c160e0000007d00dbba00007d00dbba008103"
    )

    /** The two well formed envelopes logged on each side of a real invalid CRC incident. */
    private val incidentEnvelopes = listOf(
        "002a1c6e08030e010002b6",
        "002a1c6e08030e010782a7"
    )

    @Test
    fun realCapturedO5PodResponsesAllHaveAValidCrc() {
        val session = session()
        for (message in podResponses) session.validateCrc(hex(message))
    }

    @Test
    fun realCapturedO5OutgoingMessagesAllHaveAValidCrc() {
        val session = session()
        for (message in outgoingMessages) session.validateCrc(hex(message))
    }

    @Test
    fun envelopesCapturedAroundARealInvalidCrcIncidentAreValid() {
        val session = session()
        for (message in incidentEnvelopes) session.validateCrc(hex(message))
    }

    @Test
    fun oneFlippedBitAnywhereInTheEnvelopeIsRefused() {
        val session = session()
        val original = hex(podResponses.first())

        for (index in 0 until original.size - 2) {
            val corrupted = original.copyOf()
            corrupted[index] = (corrupted[index].toInt() xor 0x01).toByte()
            assertFailsWith<CouldNotParseResponseException>("byte $index") { session.validateCrc(corrupted) }
        }
    }

    @Test
    fun aCorruptedCrcFieldIsRefused() {
        val session = session()
        val corrupted = hex(podResponses.first())
        corrupted[corrupted.size - 1] = (corrupted[corrupted.size - 1].toInt() xor 0x01).toByte()

        assertFailsWith<CouldNotParseResponseException> { session.validateCrc(corrupted) }
    }

    @Test
    fun theFailureMessageGivesTheExpectedAndTheReceivedCrc() {
        val session = session()
        val corrupted = hex(podResponses.first())
        corrupted[corrupted.size - 1] = 0x00

        val thrown = assertFailsWith<CouldNotParseResponseException> { session.validateCrc(corrupted) }

        assertTrue(thrown.message!!.contains("83db"), thrown.message)
        assertTrue(thrown.message!!.contains("8300"), thrown.message)
    }

    /**
     * Why the check is O5 only: Dash pod answers (pod `1749dbcb`, pod type 4) match no CRC this
     * driver can compute. On a Dash link the check would refuse every answer.
     */
    @Test
    fun dashPodResponsesDoNotMatchThisCrc() {
        val session = session()
        val dashResponses = listOf(
            "1749dbcb3c0a1d180403700000472fff0310",
            "1749dbcb040a1d280403000000472fff83db",
            "1749dbcb080a1d280403000000473bff8219",
            "1749dbcb0c0a1d280403800000474bff03c9",
            "1749dbcb100a1d2804038000004757ff0192"
        )
        for (message in dashResponses) {
            assertFailsWith<CouldNotParseResponseException>(message) { session.validateCrc(hex(message)) }
        }
    }

    /** Dash messages from the phone do match it: this driver wrote them with the same function. */
    @Test
    fun dashOutgoingMessagesMatchTheCrc() {
        val session = session()
        val dashRequests = listOf(
            "1749dbcb38071f05494e532e028173",
            "1749dbcb04030e010782e2",
            "1749dbcb08030e010700e7"
        )
        for (message in dashRequests) session.validateCrc(hex(message))
    }
}
