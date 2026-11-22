// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.cap

import app.aaps.plugins.aimilearning.progress.CoverageLevel
import kotlin.math.min

/**
 * The bound on the ML adjustment of one tick (spec 4, ramp stage 0):
 * |a(t)| <= min(0.05 U ; 25 % of the host baseline).
 * No baseline, or a baseline of 0, gives a cap of 0: the ML never creates a dose the host does
 * not want. There is no ramp: stage 0 is the only stage (author decision 2026-11-22).
 *
 * On a live tick the cap is also multiplied by the context factor of the tick ([forTick]).
 */
object AdjustmentCap {

    const val STAGE0_MAX_U = 0.05
    const val STAGE0_MAX_FRACTION = 0.25

    /** Context factor of a context with enough data ([CoverageLevel.COVERED]). */
    const val FACTOR_COVERED = 1.0

    /** Context factor of a context with some data, not enough yet ([CoverageLevel.POOR]). */
    const val FACTOR_POOR = 0.5

    fun stage0(baselineU: Double): Double =
        if (!baselineU.isFinite() || baselineU <= 0.0) 0.0
        else min(STAGE0_MAX_U, STAGE0_MAX_FRACTION * baselineU)

    /**
     * The context factor (author decision 2026-11-22): [FACTOR_COVERED] for
     * [CoverageLevel.COVERED], [FACTOR_POOR] for [CoverageLevel.POOR], 0 for
     * [CoverageLevel.ABSENT]. An unknown level (null) is 0: the model changes nothing.
     */
    fun contextFactor(level: CoverageLevel?): Double = when (level) {
        CoverageLevel.COVERED -> FACTOR_COVERED
        CoverageLevel.POOR    -> FACTOR_POOR
        CoverageLevel.ABSENT  -> 0.0
        null                  -> 0.0
    }

    /** The cap of a live tick: [stage0] of [baselineU] times [contextFactor] of [level]. */
    fun forTick(baselineU: Double, level: CoverageLevel?): Double = stage0(baselineU) * contextFactor(level)
}
