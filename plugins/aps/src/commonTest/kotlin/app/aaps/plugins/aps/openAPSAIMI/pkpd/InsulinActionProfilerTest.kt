package app.aaps.plugins.aps.openAPSAIMI.pkpd

import app.aaps.core.interfaces.aps.IobTotal
import kotlin.test.Test
import kotlin.test.assertEquals

class InsulinActionProfilerTest {

    @Test
    fun `test calculate empty`() {
        val profile = zeroedAimiProfile(peakTime = 75.0)

        val result = InsulinActionProfiler.calculate(emptyArray(), profile, nowMs = NOW_MS)
        assertEquals(0.0, result.iobTotal, 0.0)
    }

    @Test
    fun `test calculate single bolus`() {
        val profile = zeroedAimiProfile(peakTime = 75.0)

        val iobEntry = IobTotal(time = NOW_MS, iob = 1.0)

        val result = InsulinActionProfiler.calculate(arrayOf(iobEntry), profile, nowMs = NOW_MS)
        assertEquals(1.0, result.iobTotal, 0.0)
        // Peak minutes should be close to 75 (since bolus was just now)
        assertEquals(75.0, result.peakMinutes, 1.0)
    }

    @Test
    fun `an entry at the time of the tick has no activity`() {
        val profile = zeroedAimiProfile(peakTime = 75.0)

        val result = InsulinActionProfiler.calculate(arrayOf(IobTotal(time = NOW_MS, iob = 1.0)), profile, nowMs = NOW_MS)

        assertEquals(0.0, result.activityNow, 0.0)
    }

    private companion object {

        const val NOW_MS = 1_773_100_000_000L
    }
}
