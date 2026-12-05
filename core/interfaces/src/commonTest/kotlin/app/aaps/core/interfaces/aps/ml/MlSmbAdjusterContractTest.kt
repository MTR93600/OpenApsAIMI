package app.aaps.core.interfaces.aps.ml

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class MlSmbAdjusterContractTest {

    private val request = MlSmbRequest(
        hostId = "OPENAPS_SMB", hostBaselineVersion = 1, timestamp = 0L, bgMgdl = 120.0, bgTimestamp = 0L,
        deltaMgdl5m = null, shortAvgDeltaMgdl5m = null, longAvgDeltaMgdl5m = null, iobU = null,
        cobG = null, targetBgMgdl = null, sensUsedMgdlPerU = null, sensitivityRatio = null,
        profileIsfMgdlPerU = null, profileIcGPerU = null, profileBasalUPerH = null,
        insulinEndHours = null, baselineSmbU = 0.0, eventualBgMgdl = null, predBg30Mgdl = null,
        predCurve = null, maxIobU = null, smbIntervalMin = null,
    )

    /** The curve name is stored as text in the sample table: renaming a value breaks old rows. */
    @Test
    fun pred_curve_names_are_frozen() {
        assertEquals(
            listOf("IOB", "COB", "UAM", "ZT", "HOST_DEFINED"),
            MlPredCurve.entries.map { it.name },
        )
    }

    /** Spec 7: these names are stored as text in the sample table (database 38). */
    @Test
    fun meal_signal_and_head_mode_names_are_frozen() {
        assertEquals(listOf("CARBS", "MEAL_MODE", "UAM_DETECTED"), MlMealSignal.entries.map { it.name })
        assertEquals(listOf("RESIDUAL", "VALUE"), MlHeadMode.entries.map { it.name })
        assertEquals(listOf("SHADOW", "ACTIVE"), MlValueState.entries.map { it.name })
    }

    /** Rule A11: a host must work when the plugin always answers null. */
    @Test
    fun an_adjuster_that_always_answers_null_is_a_valid_implementation() {
        val off = object : MlSmbAdjuster {
            override fun adjust(request: MlSmbRequest): MlSmbAdjustment? = null
            override fun predictValue(request: MlSmbRequest): MlSmbValue? = null
            override fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?) = Unit
        }
        assertNull(off.adjust(request))
        assertNull(off.predictValue(request.copy(hostId = "AIMI", headMode = MlHeadMode.VALUE)))
    }

    /**
     * The spec 7 fields have defaults, so a host written before spec 7 sends: RESIDUAL mode, no
     * steps source, and a meal signal that is unknown (null), never "no meal".
     */
    @Test
    fun spec_7_fields_default_to_unknown_and_residual() {
        assertEquals(MlHeadMode.RESIDUAL, request.headMode)
        assertFalse(request.stepsAvailable)
        assertNull(request.steps5m)
        assertNull(request.steps180m)
        assertNull(request.mealSignal)
        assertNull(request.mealSignalTag)
        assertNull(request.mealSignalAgeMin)
        // maxSMB of the tick: unknown unless the host sends it.
        assertNull(request.maxSmbU)
    }

    @Test
    fun the_meal_signal_window_is_120_minutes() {
        assertEquals(120, MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN)
    }
}
