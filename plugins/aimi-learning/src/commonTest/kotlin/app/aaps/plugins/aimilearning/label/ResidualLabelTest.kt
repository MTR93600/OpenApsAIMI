// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.label

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The RESIDUAL label (spec 6 section 4.3) on SYNTHETIC values only. */
class ResidualLabelTest {

    @Test
    fun bgAboveThePredictionGivesAPositiveLabel() {
        // (190 - 150) / 40 = 1.0 U: the host needed more insulin than it thought.
        assertEquals(1.0, ResidualLabel.compute(outcomeBg30Mgdl = 190.0, predBg30Mgdl = 150.0, sensUsedMgdlPerU = 40.0))
    }

    @Test
    fun bgBelowThePredictionGivesANegativeLabel() {
        // (130 - 150) / 40 = -0.5 U. Never bounded to 0.
        assertEquals(-0.5, ResidualLabel.compute(outcomeBg30Mgdl = 130.0, predBg30Mgdl = 150.0, sensUsedMgdlPerU = 40.0))
    }

    @Test
    fun bgOnThePredictionGivesZero() {
        assertEquals(0.0, ResidualLabel.compute(outcomeBg30Mgdl = 150.0, predBg30Mgdl = 150.0, sensUsedMgdlPerU = 40.0))
    }

    @Test
    fun outlierIsNotBoundedHereBecauseRustLeavesItOut() {
        // (300 - 100) / 50 = 4.0 U, above the 1 U outlier limit of the Rust training.
        assertEquals(4.0, ResidualLabel.compute(outcomeBg30Mgdl = 300.0, predBg30Mgdl = 100.0, sensUsedMgdlPerU = 50.0))
        assertEquals(-4.0, ResidualLabel.compute(outcomeBg30Mgdl = 100.0, predBg30Mgdl = 300.0, sensUsedMgdlPerU = 50.0))
    }

    @Test
    fun missingInputGivesNoLabel() {
        assertNull(ResidualLabel.compute(outcomeBg30Mgdl = null, predBg30Mgdl = 150.0, sensUsedMgdlPerU = 40.0))
        assertNull(ResidualLabel.compute(outcomeBg30Mgdl = 150.0, predBg30Mgdl = null, sensUsedMgdlPerU = 40.0))
        assertNull(ResidualLabel.compute(outcomeBg30Mgdl = 150.0, predBg30Mgdl = 150.0, sensUsedMgdlPerU = null))
    }

    @Test
    fun notFiniteInputGivesNoLabel() {
        assertNull(ResidualLabel.compute(outcomeBg30Mgdl = Double.NaN, predBg30Mgdl = 150.0, sensUsedMgdlPerU = 40.0))
        assertNull(ResidualLabel.compute(outcomeBg30Mgdl = 150.0, predBg30Mgdl = Double.POSITIVE_INFINITY, sensUsedMgdlPerU = 40.0))
        assertNull(ResidualLabel.compute(outcomeBg30Mgdl = 150.0, predBg30Mgdl = 150.0, sensUsedMgdlPerU = Double.NaN))
        assertNull(ResidualLabel.compute(outcomeBg30Mgdl = 150.0, predBg30Mgdl = 150.0, sensUsedMgdlPerU = Double.POSITIVE_INFINITY))
    }

    @Test
    fun isfOfZeroOrLessGivesNoLabel() {
        assertNull(ResidualLabel.compute(outcomeBg30Mgdl = 190.0, predBg30Mgdl = 150.0, sensUsedMgdlPerU = 0.0))
        assertNull(ResidualLabel.compute(outcomeBg30Mgdl = 190.0, predBg30Mgdl = 150.0, sensUsedMgdlPerU = -40.0))
    }

    @Test
    fun resultThatIsNotFiniteGivesNoLabel() {
        // A tiny but positive ISF makes the division overflow.
        assertNull(ResidualLabel.compute(outcomeBg30Mgdl = 190.0, predBg30Mgdl = 150.0, sensUsedMgdlPerU = Double.MIN_VALUE))
    }
}
