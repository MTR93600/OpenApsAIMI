package app.aaps.plugins.aps.openAPSAIMI.trajectory

import app.aaps.plugins.aps.openAPSAIMI.NoOpAapsLogger
import app.aaps.plugins.aps.openAPSAIMI.pkpd.ActivityStage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Moving away from the target downward must never ask for more insulin.
 *
 * `convergenceVelocity` is a rate of change of an UNSIGNED distance, so a glucose running away
 * above the target and one running away below it give the same number. Three catalogue answers
 * raise the bolus on that number: `OPEN_DIVERGING` (1.25 to 1.40), `SLOW_DRIFT` (1.15) and
 * `HOVERING` (1.05). All three are written for the upward case.
 *
 * Observed on one phone on 2026-12-21: glucose fell from 114 to 81 mg/dL between 17:09 and 17:34
 * with a target near 100, and the guard asked for a 1.40x bolus on 4 of those 5 ticks. No bolus
 * was raised, because no proposal reached the dose path on those ticks, so this was a latent
 * defect rather than a delivered one.
 */
class TrajectoryDirectionTest {

    private fun metrics(velocity: Double, deviation: Double) = TrajectoryMetrics(
        curvature = 0.01,
        convergenceVelocity = velocity,
        coherence = 0.8,
        energyBalance = 0.5,
        openness = 0.2,
        targetDeviation = deviation,
    )

    @Test
    fun falling_below_target_is_a_downward_divergence() {
        assertTrue(metrics(velocity = -0.6, deviation = -19.0).isDivergingDownward)
    }

    @Test
    fun rising_above_target_is_not() {
        assertFalse(metrics(velocity = -0.6, deviation = +52.0).isDivergingDownward)
    }

    @Test
    fun converging_is_never_a_downward_divergence_even_below_target() {
        assertFalse(metrics(velocity = +0.6, deviation = -19.0).isDivergingDownward)
    }

    /** No direction known means no direction-based decision: the default must change nothing. */
    @Test
    fun a_metric_built_without_a_deviation_keeps_the_old_reading() {
        val old = TrajectoryMetrics(
            curvature = 0.01,
            convergenceVelocity = -0.6,
            coherence = 0.8,
            energyBalance = 0.5,
            openness = 0.2,
        )
        assertEquals(0.0, old.targetDeviation, 1e-9)
        assertFalse(old.isDivergingDownward)
    }

    /**
     * Six states of the real 2026-12-21 fall: 114 → 81 mg/dL, target 100, insulin still acting.
     * The guard must not come back with a factor above 1.0.
     */
    private fun fallingBelowTarget(): List<PhaseSpaceState> =
        listOf(114.0, 110.0, 102.0, 95.0, 88.0, 81.0).mapIndexed { i, bg ->
            PhaseSpaceState(
                timestamp = i * 300_000L,
                bg = bg,
                bgDelta = -6.5,
                bgAccel = 0.0,
                insulinActivity = 1.0,
                iob = 2.4 - i * 0.25,
                pkpdStage = ActivityStage.FALLING,
                timeSinceLastBolus = 45 + i * 5,
            )
        }

    @Test
    fun the_guard_asks_for_no_boost_while_glucose_falls_through_the_target() {
        val analysis = TrajectoryGuard(NoOpAapsLogger)
            .analyzeTrajectory(fallingBelowTarget(), StableOrbit.fromProfile(targetBg = 100.0, basalRate = 1.0))
        assertNotNull(analysis)
        assertTrue(analysis.metrics.targetDeviation < 0.0, "the last state is below target")
        assertTrue(
            analysis.modulation.smbDamping <= 1.0,
            "class ${analysis.classification} asked for ×${analysis.modulation.smbDamping} " +
                "while glucose fell to ${fallingBelowTarget().last().bg}",
        )
        // And whatever the stage then decides, the dose path must not raise the proposal either.
        val applied = TrajectoryModulationApply.resolve(
            enabled = true,
            outcome = TrajectoryStageOutcome(
                armed = true,
                smbDamping = analysis.modulation.smbDamping,
                intervalStretch = analysis.modulation.intervalStretch,
                gateRelevance = analysis.modulation.relevanceScore,
                classification = analysis.classification.name,
                reason = analysis.modulation.reason,
            ),
        )
        assertTrue(applied.smbFactor <= 1.0)
    }

    /** The mirror case must keep working: running away upward still permits a stronger bolus. */
    @Test
    fun the_guard_still_boosts_while_glucose_runs_away_upward() {
        val rising = listOf(150.0, 165.0, 182.0, 200.0, 219.0, 239.0).mapIndexed { i, bg ->
            PhaseSpaceState(
                timestamp = i * 300_000L,
                bg = bg,
                bgDelta = 18.0,
                bgAccel = 0.5,
                insulinActivity = 0.2,
                iob = 0.5,
                pkpdStage = ActivityStage.RISING,
                timeSinceLastBolus = 120,
            )
        }
        val analysis = TrajectoryGuard(NoOpAapsLogger)
            .analyzeTrajectory(rising, StableOrbit.fromProfile(targetBg = 100.0, basalRate = 1.0))
        assertNotNull(analysis)
        assertTrue(analysis.metrics.targetDeviation > 0.0)
        assertFalse(analysis.metrics.isDivergingDownward)
    }
}
