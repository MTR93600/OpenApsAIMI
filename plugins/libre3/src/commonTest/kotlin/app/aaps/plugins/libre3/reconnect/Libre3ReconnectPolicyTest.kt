package app.aaps.plugins.libre3.reconnect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How long the driver waits, and when it stops trying and asks for a new NFC scan. */
class Libre3ReconnectPolicyTest {

    @Test
    fun theFirstRetryIsQuickSoTheNextRadioWindowIsCaught() {
        assertEquals(Libre3ReconnectPolicy.FIRST_RETRY_MS, Libre3ReconnectPolicy.nextDelayMs(1))
    }

    @Test
    fun waitsGrowAndTheQuickLadderNeverPassesItsUpperBound() {
        var previous = 0L
        for (attempt in 1 until Libre3ReconnectPolicy.MAX_ATTEMPTS) {
            val delay = Libre3ReconnectPolicy.nextDelayMs(attempt)

            assertTrue(delay <= Libre3ReconnectPolicy.MAX_DELAY_MS)
            assertTrue(delay >= previous)
            previous = delay
        }
    }

    @Test
    fun `once the quick ladder is spent the driver keeps knocking at a slow pace`() {
        for (attempt in Libre3ReconnectPolicy.MAX_ATTEMPTS..40) {
            assertEquals(Libre3ReconnectPolicy.SLOW_RETRY_MS, Libre3ReconnectPolicy.nextDelayMs(attempt))
        }
    }

    /**
     * The heart of the 2026-08-22 fix. A link that dies to a busy radio says nothing about the
     * stored key, so no number of failures may end in "hold your phone on the sensor again".
     */
    @Test
    fun aSensorThatNeverAnsweredIsRetriedForEverNeverGivenUpOn() {
        for (attempt in 1..100) {
            assertEquals(
                Libre3RecoveryAction.RETRY_CACHED_RECONNECT,
                Libre3ReconnectPolicy.actionAfterFailure(attempt, handshakeReached = false),
            )
        }
    }

    @Test
    fun `a few early failures only lead to another short reconnect`() {
        val action = Libre3ReconnectPolicy.actionAfterFailure(attempt = 2, handshakeReached = false)

        assertEquals(Libre3RecoveryAction.RETRY_CACHED_RECONNECT, action)
    }

    @Test
    fun `a sensor that answered and then dropped is still retried with the same key`() {
        val action = Libre3ReconnectPolicy.actionAfterFailure(attempt = 1, handshakeReached = true)

        assertEquals(Libre3RecoveryAction.RETRY_CACHED_RECONNECT, action)
    }

    @Test
    fun `after enough failures the user is asked to scan the sensor again even if it had answered`() {
        val action = Libre3ReconnectPolicy.actionAfterFailure(
            attempt = Libre3ReconnectPolicy.MAX_ATTEMPTS,
            handshakeReached = true,
        )

        assertEquals(Libre3RecoveryAction.ASK_FOR_NFC_SCAN, action)
    }

    @Test
    fun `giving up never means trying a first pairing`() {
        // There are only two ways out, and neither of them is the first pairing command.
        assertEquals(2, Libre3RecoveryAction.entries.size)
        assertEquals(
            listOf("RETRY_CACHED_RECONNECT", "ASK_FOR_NFC_SCAN"),
            Libre3RecoveryAction.entries.map { it.name },
        )
    }
}
