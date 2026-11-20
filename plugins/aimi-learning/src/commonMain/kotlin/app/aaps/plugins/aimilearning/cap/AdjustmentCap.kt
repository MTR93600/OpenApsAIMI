// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.cap

import kotlin.math.min

/**
 * The bound on the ML adjustment of one tick (spec 4, ramp stage 0):
 * |a(t)| <= min(0.05 U ; 25 % of the host baseline).
 * No baseline, or a baseline of 0, gives a cap of 0: the ML never creates a dose the host does
 * not want. Later ramp stages and the context factor come with the lots that use them.
 */
object AdjustmentCap {

    const val STAGE0_MAX_U = 0.05
    const val STAGE0_MAX_FRACTION = 0.25

    fun stage0(baselineU: Double): Double =
        if (!baselineU.isFinite() || baselineU <= 0.0) 0.0
        else min(STAGE0_MAX_U, STAGE0_MAX_FRACTION * baselineU)
}
