package app.aaps.core.interfaces.aps.ml

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MlSmbAdjusterContractTest {

    /** The curve name is stored as text in the sample table: renaming a value breaks old rows. */
    @Test
    fun pred_curve_names_are_frozen() {
        assertEquals(
            listOf("IOB", "COB", "UAM", "ZT", "HOST_DEFINED"),
            MlPredCurve.entries.map { it.name },
        )
    }

    /** Rule A11: a host must work when the plugin always answers null. */
    @Test
    fun an_adjuster_that_always_answers_null_is_a_valid_implementation() {
        val off = object : MlSmbAdjuster {
            override fun adjust(request: MlSmbRequest): MlSmbAdjustment? = null
            override fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?) = Unit
        }
        val request = MlSmbRequest(
            hostId = "OPENAPS_SMB", hostBaselineVersion = 1, timestamp = 0L, bgMgdl = 120.0, bgTimestamp = 0L,
            deltaMgdl5m = null, shortAvgDeltaMgdl5m = null, longAvgDeltaMgdl5m = null, iobU = null,
            cobG = null, targetBgMgdl = null, sensUsedMgdlPerU = null, sensitivityRatio = null,
            profileIsfMgdlPerU = null, profileIcGPerU = null, profileBasalUPerH = null,
            insulinEndHours = null, baselineSmbU = 0.0, eventualBgMgdl = null, predBg30Mgdl = null,
            predCurve = null, maxIobU = null, smbIntervalMin = null,
        )
        assertNull(off.adjust(request))
    }
}
