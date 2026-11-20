// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.cap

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
}
