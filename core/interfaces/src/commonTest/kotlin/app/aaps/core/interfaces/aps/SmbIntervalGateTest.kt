package app.aaps.core.interfaces.aps

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SmbIntervalGateTest {

    private val now = 1_700_000_000_000L
    private val interval = 3
    private val intervalMs = interval * 60_000L

    @Test
    fun `a bolus inside the interval is too soon`() {
        assertTrue(SmbIntervalGate.tooSoon(now - 60_000L, interval, now))
    }

    @Test
    fun `a bolus one millisecond inside the tolerance is too soon`() {
        assertTrue(SmbIntervalGate.tooSoon(now - intervalMs + SmbIntervalGate.TOLERANCE_MS + 1L, interval, now))
    }

    @Test
    fun `a bolus exactly at the tolerance is not too soon`() {
        assertFalse(SmbIntervalGate.tooSoon(now - intervalMs + SmbIntervalGate.TOLERANCE_MS, interval, now))
    }

    @Test
    fun `the tolerance covers the delay between a tick and the bolus record it writes`() {
        // The next run measures the age from the time written on the bolus record, not from the
        // tick that ordered it. Measured on a phone, that delay is 7 to 9 s. A tolerance shorter
        // than the delay refuses an SMB the interval has in fact allowed, on every second tick:
        // the loop then doses every ten minutes while believing it doses every five.
        val writeDelayMs = 9_000L
        val tickOrderedAt = now - intervalMs
        val bolusRecordedAt = tickOrderedAt + writeDelayMs
        assertFalse(
            SmbIntervalGate.tooSoon(bolusRecordedAt, interval, now),
            "a bolus ordered one full interval ago must not be refused because its record was written late",
        )
    }

    @Test
    fun `a bolus older than the interval is not too soon`() {
        assertFalse(SmbIntervalGate.tooSoon(now - intervalMs - 1L, interval, now))
    }

    @Test
    fun `no bolus at all is not too soon`() {
        assertFalse(SmbIntervalGate.tooSoon(0L, 10, now))
    }
}
