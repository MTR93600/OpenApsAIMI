package app.aaps.plugins.aps.openAPSAIMI.trajectory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The trajectory damping reaches the proposal, once, and only with the value the stage really used.
 */
class TrajectoryModulationApplyTest {

    private fun outcome(
        armed: Boolean = true,
        smbDamping: Double,
        intervalStretch: Double = 1.0,
        gateRelevance: Double = 1.0,
        classification: String = "TIGHT_SPIRAL",
    ) = TrajectoryStageOutcome(
        armed = armed,
        smbDamping = smbDamping,
        intervalStretch = intervalStretch,
        gateRelevance = gateRelevance,
        classification = classification,
        reason = "test",
    )

    /** The guard's own switch decides everything. Off means the factor is exactly 1.0. */
    @Test
    fun the_guard_switch_turns_the_factor_off() {
        val off = TrajectoryModulationApply.resolve(enabled = false, outcome = outcome(smbDamping = 0.30))
        assertFalse(off.armed)
        assertTrue(off.neutral)
        assertEquals(1.0, off.smbFactor, 1e-9)
        assertEquals(1.0, off.intervalFactor, 1e-9)
    }

    @Test
    fun no_stage_decision_changes_nothing() {
        assertTrue(TrajectoryModulationApply.resolve(enabled = true, outcome = null).neutral)
    }

    /**
     * The stage's gate is the only gate. When the stage refused to act, the proposal must not be
     * cut by a rule the SMB ceiling was spared.
     */
    @Test
    fun a_gate_the_stage_refused_changes_nothing() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            outcome = outcome(armed = false, smbDamping = 0.30, gateRelevance = 0.2),
        )
        assertTrue(applied.neutral)
        assertEquals(1.0, applied.smbFactor, 1e-9)
    }

    /**
     * The defect this object was rewritten for. On 2026-12-21 the stage relaxed `TIGHT_SPIRAL` from
     * 0.30 to 0.70 on a meal rise, on 31 of 31 ticks, and the dose path read 0.30 anyway. The
     * outcome carries the relaxed number, so both now use the same one.
     */
    @Test
    fun the_meal_rise_relax_of_the_stage_is_what_reaches_the_bolus() {
        val applied = TrajectoryModulationApply.resolve(enabled = true, outcome = outcome(smbDamping = 0.70))
        assertTrue(applied.armed)
        assertEquals(0.70, applied.smbFactor, 1e-9)
    }

    /** The catalogue's unrelaxed TIGHT_SPIRAL, when no relax applies, still acts in full. */
    @Test
    fun an_unrelaxed_tight_spiral_damps_the_bolus_in_full() {
        assertEquals(0.30, TrajectoryModulationApply.resolve(true, outcome(smbDamping = 0.30)).smbFactor, 1e-9)
    }

    /** `OPEN_DIVERGING` is the only branch that raises the bolus. */
    @Test
    fun an_open_diverging_trajectory_raises_the_bolus() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            outcome = outcome(smbDamping = 1.40, classification = "OPEN_DIVERGING"),
        )
        assertEquals(1.40, applied.smbFactor, 1e-9)
        assertEquals("OPEN_DIVERGING", applied.classification)
    }

    /**
     * The factor handed to the proposal must be the SAME number the stage applied to the ceiling,
     * with no blend and no rounding of its own. That is what makes the two one application rather
     * than two. The previous version blended toward 1.0 with the catalogue relevance and so
     * disagreed with the stage on 67 ticks of the 2026-12-20/21 window.
     */
    @Test
    fun the_factor_is_handed_through_untouched_whatever_the_relevance() {
        for (rel in listOf(0.0, 0.1, 0.5, 0.7, 1.0)) {
            for (d in listOf(0.30, 0.50, 0.70, 0.85, 0.90, 1.05, 1.30, 1.40)) {
                val applied = TrajectoryModulationApply.resolve(true, outcome(smbDamping = d, gateRelevance = rel))
                assertEquals(d, applied.smbFactor, 1e-9, "damping \$d at relevance \$rel")
            }
        }
    }

    /** The interval is only ever stretched, and only with the stage's own effective value. */
    @Test
    fun the_wait_between_bolus_is_stretched_but_never_shortened() {
        assertEquals(
            1.10,
            TrajectoryModulationApply.resolve(true, outcome(smbDamping = 0.70, intervalStretch = 1.10)).intervalFactor,
            1e-9,
        )
        assertEquals(
            TrajectoryModulationApply.INTERVAL_FACTOR_MIN,
            TrajectoryModulationApply.resolve(true, outcome(smbDamping = 1.0, intervalStretch = 0.5)).intervalFactor,
            1e-9,
        )
        assertEquals(
            TrajectoryModulationApply.INTERVAL_FACTOR_MAX,
            TrajectoryModulationApply.resolve(true, outcome(smbDamping = 1.0, intervalStretch = 9.0)).intervalFactor,
            1e-9,
        )
    }

    @Test
    fun a_broken_number_falls_back_to_no_change() {
        assertTrue(TrajectoryModulationApply.resolve(true, outcome(smbDamping = Double.NaN)).neutral)
    }

    /** The bound holds even if the catalogue is later given wilder values. */
    @Test
    fun the_factor_stays_inside_its_bound() {
        assertEquals(
            TrajectoryModulationApply.SMB_FACTOR_MIN,
            TrajectoryModulationApply.resolve(true, outcome(smbDamping = 0.0)).smbFactor,
            1e-9,
        )
        assertEquals(
            TrajectoryModulationApply.SMB_FACTOR_MAX,
            TrajectoryModulationApply.resolve(true, outcome(smbDamping = 9.0)).smbFactor,
            1e-9,
        )
    }

    /** A damping of 1.0 is a no-op, so the caller can skip the whole block. */
    @Test
    fun a_damping_of_one_with_no_stretch_is_neutral() {
        assertTrue(TrajectoryModulationApply.resolve(true, outcome(smbDamping = 1.0)).neutral)
    }

    /** A stretch alone is not neutral: the refractory window still changes. */
    @Test
    fun a_stretch_alone_is_not_neutral() {
        val applied = TrajectoryModulationApply.resolve(true, outcome(smbDamping = 1.0, intervalStretch = 1.80))
        assertFalse(applied.neutral)
        assertEquals(1.0, applied.smbFactor, 1e-9)
        assertEquals(1.80, applied.intervalFactor, 1e-9)
    }
}
