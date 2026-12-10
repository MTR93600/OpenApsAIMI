package app.aaps.plugins.aps.openAPSAIMI.patient

import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import app.aaps.plugins.aps.openAPSAIMI.safety.PostHypoThreshold
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The hypo load follows the hypo line: 70 usually, 65 in pregnancy, where 65-140 is the range.
 * Without the pregnancy mode the numbers are the same as before.
 */
class PatientEventMemoryHypoLineTest {

    private val now = 10_000_000L

    /** One reading every 5 min for the last hour, all at [bg]. */
    private fun flat(bg: Double) = (0 until 12).map { TimestampedBgSample(now - it * 5 * 60_000L, bg) }

    private fun load(bg: Double, pregnancy: Boolean) = PatientEventMemoryCalculator.compute(
        currentBgMgdl = bg,
        windowedSamples = flat(bg),
        hypoFloor75m = bg,
        latentState = null,
        recoveryBurden = 0.0,
        nowMs = now,
        hypoLineMgdl = PostHypoThreshold.mgdl(PatientEventMemoryCalculator.DEFAULT_HYPO_LINE_MGDL, pregnancy),
    ).recentHypoLoad

    @Test
    fun withoutPregnancyTheLoadIsAsBefore() {
        // Before: max((72 - 66) / 25, (75 - 66) / 25) = 0.36, the last low is now so no decay.
        assertEquals(0.36, load(66.0, pregnancy = false), 1e-9)
        assertEquals(0.36, PatientEventMemoryCalculator.compute(
            currentBgMgdl = 66.0, windowedSamples = flat(66.0), hypoFloor75m = 66.0,
            latentState = null, recoveryBurden = 0.0, nowMs = now,
        ).recentHypoLoad, 1e-9)
    }

    @Test
    fun aGlucoseOf68InPregnancyIsAlmostNoHypoLoad() {
        assertTrue(load(68.0, pregnancy = false) >= 0.25, "usual: hypo risk branch detected")
        val pregnancy = load(68.0, pregnancy = true)
        assertEquals(0.08, pregnancy, 1e-9) // (70 - 68) / 25
        assertTrue(pregnancy < 0.25, "pregnancy: under the hypo risk branch threshold")
    }

    @Test
    fun aGlucoseOf58IsStillAHypoLoadInPregnancy() {
        assertTrue(load(58.0, pregnancy = true) >= 0.45)
    }
}
