package app.aaps.plugins.libre3.reconnect

import app.aaps.core.interfaces.source.SensorSlot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The pre-soak slot must be slower than the slot that feeds the loop, and never the other way. */
class Libre3ReconnectPolicySlotTest {

    @Test
    fun `the production pace is exactly the pace it always had`() {
        for (attempt in 1..Libre3ReconnectPolicy.MAX_ATTEMPTS + 2) {
            assertEquals(
                Libre3ReconnectPolicy.nextDelayMs(attempt),
                Libre3ReconnectPolicy.nextDelayMs(attempt, SensorSlot.PRODUCTION),
            )
        }
    }

    @Test
    fun `the pre-soak slot never retries faster than its floor`() {
        for (attempt in 1..Libre3ReconnectPolicy.MAX_ATTEMPTS + 2) {
            assertTrue(
                Libre3ReconnectPolicy.nextDelayMs(attempt, SensorSlot.STAGING) >=
                    Libre3ReconnectPolicy.STAGING_MIN_RETRY_MS
            )
        }
    }

    @Test
    fun thePreSoakSlotAlwaysWaitsLongerThanProductionSoItCannotCrowdItOut() {
        for (attempt in 1..Libre3ReconnectPolicy.MAX_ATTEMPTS + 2) {
            val production = Libre3ReconnectPolicy.nextDelayMs(attempt, SensorSlot.PRODUCTION)
            val staging = Libre3ReconnectPolicy.nextDelayMs(attempt, SensorSlot.STAGING)

            assertTrue(staging > production)
        }
    }

    @Test
    fun `the two slots do not knock at the same instant once the ladder is spent`() {
        val attempt = Libre3ReconnectPolicy.MAX_ATTEMPTS
        val production = Libre3ReconnectPolicy.nextDelayMs(attempt, SensorSlot.PRODUCTION)

        assertEquals(
            production + Libre3ReconnectPolicy.STAGING_RETRY_OFFSET_MS,
            Libre3ReconnectPolicy.nextDelayMs(attempt, SensorSlot.STAGING),
        )
    }
}
