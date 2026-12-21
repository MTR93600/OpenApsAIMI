package app.aaps.plugins.aps.openAPSAIMI.trajectory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The trajectory factors reach the dose path, bounded, and only as far as their relevance allows.
 */
class TrajectoryModulationApplyTest {

    private fun analysis(
        type: TrajectoryType,
        smbDamping: Double,
        intervalStretch: Double,
        basalPreference: Double,
        safetyMarginExpand: Double,
        relevance: Double,
    ) = TrajectoryAnalysis(
        classification = type,
        metrics = TrajectoryMetrics(
            curvature = 0.0,
            energyBalance = 0.0,
            openness = 0.0,
            coherence = 1.0,
            convergenceVelocity = 0.0,
        ),
        modulation = TrajectoryModulation(
            smbDamping = smbDamping,
            intervalStretch = intervalStretch,
            basalPreference = basalPreference,
            safetyMarginExpand = safetyMarginExpand,
            relevanceScore = relevance,
            reason = type.name,
        ),
        warnings = emptyList(),
        stableOrbitDistance = 0.0,
        predictedConvergenceTime = null,
        timestamp = 0L,
    )

    /** The guard's own switch decides everything. Off means every factor is exactly 1.0. */
    @Test
    fun the_guard_switch_turns_every_factor_off() {
        val off = TrajectoryModulationApply.resolve(
            enabled = false,
            analysis = analysis(TrajectoryType.TIGHT_SPIRAL, 0.3, 1.8, 0.85, 0.7, 1.0),
        )
        assertFalse(off.armed)
        assertTrue(off.neutral)
        assertEquals(1.0, off.smbFactor, 1e-9)
        assertEquals(1.0, off.intervalFactor, 1e-9)
        assertEquals(1.0, off.maxIobFactor, 1e-9)
        assertEquals(0.0, off.transferShare, 1e-9)
    }

    @Test
    fun no_analysis_changes_nothing() {
        assertTrue(TrajectoryModulationApply.resolve(enabled = true, analysis = null).neutral)
    }

    /** `STABLE_ORBIT` carries relevance 0.0 and must be a true no-op, not a small nudge. */
    @Test
    fun a_stable_orbit_applies_nothing_although_the_guard_is_on() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            analysis = analysis(TrajectoryType.STABLE_ORBIT, 1.0, 1.0, 0.5, 1.0, 0.0),
        )
        assertTrue(applied.neutral)
        assertEquals("STABLE_ORBIT", applied.classification)
    }

    /** The catalogue's TIGHT_SPIRAL at full relevance: every factor acts in full. */
    @Test
    fun a_tight_spiral_damps_the_bolus_stretches_the_wait_and_contracts_the_ceiling() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            analysis = analysis(TrajectoryType.TIGHT_SPIRAL, 0.3, 1.8, 0.85, 0.7, 1.0),
        )
        assertTrue(applied.armed)
        assertEquals(0.30, applied.smbFactor, 1e-9)
        assertEquals(1.80, applied.intervalFactor, 1e-9)
        assertEquals(0.70, applied.maxIobFactor, 1e-9)
        // basalPreference 0.85 at full relevance: (0.85-0.5)*2 = 0.70 of what the damping removed.
        assertEquals(0.70, applied.transferShare, 1e-9)
    }

    /** The catalogue's OPEN_DIVERGING: the only branch that raises the bolus. */
    @Test
    fun an_open_diverging_trajectory_raises_the_bolus_and_prefers_it_over_basal() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            analysis = analysis(TrajectoryType.OPEN_DIVERGING, 1.4, 1.0, 0.2, 0.95, 1.0),
        )
        assertEquals(1.40, applied.smbFactor, 1e-9)
        assertEquals(1.00, applied.intervalFactor, 1e-9)
        assertEquals(0.95, applied.maxIobFactor, 1e-9)
        assertEquals(0.0, applied.transferShare, 1e-9, "a preference for the bolus moves nothing to the basal")
    }

    /** Half relevance means half of each factor's distance from 1.0. */
    @Test
    fun relevance_is_the_blend_weight() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            analysis = analysis(TrajectoryType.CLOSING_CONVERGING, 0.7, 1.3, 0.5, 1.0, 0.5),
        )
        assertEquals(0.85, applied.smbFactor, 1e-9)   // 1 + (0.7-1)*0.5
        assertEquals(1.15, applied.intervalFactor, 1e-9) // 1 + (1.3-1)*0.5
        assertEquals(0.0, applied.transferShare, 1e-9)   // a neutral preference moves nothing
    }

    /**
     * The one departure from the catalogue: `safetyMarginExpand` above 1.0 must not loosen the IOB
     * ceiling. `CLOSING_CONVERGING` sets 1.1 and calls it caution, which cannot both be true.
     */
    @Test
    fun the_iob_ceiling_can_only_be_contracted() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            analysis = analysis(TrajectoryType.CLOSING_CONVERGING, 1.0, 1.0, 0.5, 1.1, 1.0),
        )
        assertEquals(1.0, applied.maxIobFactor, 1e-9)
    }

    /** The SMB interval is never shortened, whatever a future catalogue value says. */
    @Test
    fun the_wait_between_bolus_is_never_shortened() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            analysis = analysis(TrajectoryType.OPEN_DIVERGING, 1.0, 0.5, 0.5, 1.0, 1.0),
        )
        assertEquals(1.0, applied.intervalFactor, 1e-9)
    }

    @Test
    fun broken_numbers_fall_back_to_no_change() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            analysis = analysis(TrajectoryType.SLOW_DRIFT, Double.NaN, Double.NaN, Double.NaN, Double.NaN, 1.0),
        )
        assertEquals(1.0, applied.smbFactor, 1e-9)
        assertEquals(1.0, applied.intervalFactor, 1e-9)
        assertEquals(1.0, applied.maxIobFactor, 1e-9)
        assertEquals(0.0, applied.transferShare, 1e-9)
    }

    /** Every bound holds even if the catalogue is later given wilder values. */
    @Test
    fun every_factor_stays_inside_its_bound() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            analysis = analysis(TrajectoryType.TIGHT_SPIRAL, 0.0, 9.0, 1.0, 0.0, 1.0),
        )
        assertEquals(TrajectoryModulationApply.SMB_FACTOR_MIN, applied.smbFactor, 1e-9)
        assertEquals(TrajectoryModulationApply.INTERVAL_FACTOR_MAX, applied.intervalFactor, 1e-9)
        assertEquals(TrajectoryModulationApply.MAX_IOB_FACTOR_MIN, applied.maxIobFactor, 1e-9)
        assertTrue(applied.transferShare in 0.0..1.0)
    }

    /** The transfer can only ever move what the damping actually took off the bolus. */
    @Test
    fun the_transfer_never_exceeds_what_the_damping_removed() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            analysis = analysis(TrajectoryType.TIGHT_SPIRAL, 0.3, 1.8, 0.85, 0.7, 1.0),
        )
        // 1.20 U asked, 0.36 U delivered: 0.84 U removed, 70 % of it may move.
        val moved = TrajectoryModulationApply.transferableUnits(applied, proposedSmbU = 1.20, deliveredSmbU = 0.36)
        assertEquals(0.588, moved, 1e-9)
        assertTrue(moved < 1.20 - 0.36 + 1e-9)
    }

    /** A bolus that was not damped leaves nothing to move, whatever the preference says. */
    @Test
    fun nothing_moves_when_the_bolus_was_not_damped() {
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            analysis = analysis(TrajectoryType.HOVERING, 1.05, 1.0, 0.8, 1.0, 0.1),
        )
        assertEquals(0.0, TrajectoryModulationApply.transferableUnits(applied, 1.0, 1.0), 1e-9)
        assertEquals(0.0, TrajectoryModulationApply.transferableUnits(applied, 1.0, 1.05), 1e-9)
    }

    /** The guard off, or no bolus at all, moves nothing. */
    @Test
    fun an_unarmed_result_moves_nothing() {
        assertEquals(
            0.0,
            TrajectoryModulationApply.transferableUnits(TrajectoryModulationApply.Applied.OFF, 2.0, 0.0),
            1e-9,
        )
    }

    /**
     * The rate spreads the moved units over the temporary basal's own duration, so only the part
     * that elapses before the next tick is really delivered. That is deliberate.
     */
    @Test
    fun the_rate_spreads_the_moved_units_over_the_basal_duration() {
        assertEquals(1.176, TrajectoryModulationApply.transferRateUph(0.588, 30), 1e-9)
        assertEquals(0.588, TrajectoryModulationApply.transferRateUph(0.588, 60), 1e-9)
        assertEquals(0.0, TrajectoryModulationApply.transferRateUph(0.588, 0), 1e-9)
        assertEquals(0.0, TrajectoryModulationApply.transferRateUph(0.0, 30), 1e-9)
    }
}
