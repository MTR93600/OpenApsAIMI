// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.cap

import app.aaps.plugins.aimilearning.progress.CoverageLevel
import kotlin.test.Test
import kotlin.test.assertEquals

class AdjustmentCapTest {

    @Test
    fun small_baseline_is_bound_by_twenty_five_percent() {
        assertEquals(0.025, AdjustmentCap.stage0(0.1), 1e-12)
    }

    @Test
    fun large_baseline_is_bound_by_five_hundredths_of_a_unit() {
        assertEquals(0.05, AdjustmentCap.stage0(2.0), 1e-12)
    }

    @Test
    fun no_baseline_means_no_room_for_the_ml() {
        assertEquals(0.0, AdjustmentCap.stage0(0.0))
        assertEquals(0.0, AdjustmentCap.stage0(-0.3))
        assertEquals(0.0, AdjustmentCap.stage0(Double.NaN))
    }

    @Test
    fun the_context_factor_is_full_half_or_nothing() {
        assertEquals(1.0, AdjustmentCap.contextFactor(CoverageLevel.COVERED))
        assertEquals(0.5, AdjustmentCap.contextFactor(CoverageLevel.POOR))
        assertEquals(0.0, AdjustmentCap.contextFactor(CoverageLevel.ABSENT))
        assertEquals(0.0, AdjustmentCap.contextFactor(null))
    }

    @Test
    fun the_cap_of_a_tick_is_stage_zero_times_the_context_factor() {
        assertEquals(0.05, AdjustmentCap.forTick(2.0, CoverageLevel.COVERED), 1e-12)
        assertEquals(0.025, AdjustmentCap.forTick(2.0, CoverageLevel.POOR), 1e-12)
        assertEquals(0.0, AdjustmentCap.forTick(2.0, CoverageLevel.ABSENT))
        assertEquals(0.0, AdjustmentCap.forTick(2.0, null))
        assertEquals(0.0, AdjustmentCap.forTick(0.0, CoverageLevel.COVERED))
    }
}
