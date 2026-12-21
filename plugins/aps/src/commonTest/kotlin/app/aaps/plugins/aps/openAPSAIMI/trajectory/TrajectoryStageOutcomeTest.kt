package app.aaps.plugins.aps.openAPSAIMI.trajectory

import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.keys.BooleanKey
import app.aaps.plugins.aps.openAPSAIMI.MapPreferences
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTrajectoryCalls
import app.aaps.plugins.aps.openAPSAIMI.effects.decideTrajectoryAnalysis
import app.aaps.plugins.aps.openAPSAIMI.pkpd.InsulinActionState
import app.aaps.plugins.aps.openAPSAIMI.pkpd.zeroedAimiProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the trajectory stage hands to the dose path must be what the stage itself decided.
 *
 * This covers the defect the unit tests of [TrajectoryModulationApply] cannot see: those build a
 * [TrajectoryStageOutcome] by hand, so putting the catalogue's raw `smbDamping` back into the
 * constructor inside the stage would bring the defect back with every test still green. These tests
 * drive the real stage instead.
 */
class TrajectoryStageOutcomeTest {

    private fun analysis(
        type: TrajectoryType,
        smbDamping: Double,
        intervalStretch: Double,
    ) = TrajectoryAnalysis(
        classification = type,
        metrics = TrajectoryMetrics(
            curvature = 0.01,
            convergenceVelocity = 0.0,
            coherence = 0.8,
            energyBalance = 6.2,
            openness = 0.2,
        ),
        modulation = TrajectoryModulation(
            smbDamping = smbDamping,
            intervalStretch = intervalStretch,
            basalPreference = 0.85,
            safetyMarginExpand = 0.7,
            relevanceScore = 1.0,
            reason = "test",
        ),
        warnings = emptyList(),
        stableOrbitDistance = 0.0,
        predictedConvergenceTime = null,
    )

    private class FakeCalls(private val result: TrajectoryAnalysis?) : AimiTrajectoryCalls {

        override fun refreshEffectiveProfile(currentTime: Long) = Unit
        override fun trajectoryHistory(
            currentTime: Long,
            bg: Double,
            delta: Double,
            bgacc: Double,
            iobActivityNow: Double,
            iob: Float,
            insulinActionState: InsulinActionState,
            lastBolusAgeMinutes: Double,
            cob: Float,
            profile: OapsProfileAimi,
        ): List<PhaseSpaceState> = emptyList()

        override fun analyze(history: List<PhaseSpaceState>, orbit: StableOrbit) = result
        override fun recordAnalysis(analysis: TrajectoryAnalysis?) = Unit
        override fun uamConfidence() = 0.9
        override fun maxSmb() = 2.5
        override fun setMaxSmb(value: Double) = Unit
        override fun maxSmbHb() = 2.5
        override fun setMaxSmbHb(value: Double) = Unit
        override fun intervalSmb() = 1
        override fun setIntervalSmb(value: Int) = Unit
        override fun maxIob() = 20.0
        override fun setMaxIob(value: Double) = Unit
        override fun postTrajectoryWarning(message: String) = Unit
        override fun logTrajectoryFailure(error: Exception) = Unit
    }

    /**
     * @param bg 152 with delta 6.5 and a confident UAM is the meal rise the stage relaxes on; 120
     *   with no rise is not.
     */
    private fun runStage(
        result: TrajectoryAnalysis?,
        guardOn: Boolean = true,
        mealRise: Boolean = true,
        relevanceScore: Double = 1.0,
        calls: AimiTrajectoryCalls = FakeCalls(result),
    ): TrajectoryStageOutcome? {
        val preferences = MapPreferences()
        preferences.booleans[BooleanKey.OApsAIMITrajectoryGuardEnabled] = guardOn
        return decideTrajectoryAnalysis(
            currentTime = 0L,
            bg = if (mealRise) 152.0 else 120.0,
            delta = if (mealRise) 6.5 else 0.0,
            bgacc = 0.0,
            iobActivityNow = 0.0,
            iob = 5.4f,
            insulinActionState = InsulinActionState.default(),
            lastBolusAgeMinutes = 35.0,
            cob = 0.0f,
            targetBg = 100.0,
            profile = zeroedAimiProfile(),
            rT = RT(algorithm = APSResult.Algorithm.AIMI, runningDynamicIsf = true),
            relevanceScore = relevanceScore,
            preferences = preferences,
            consoleLog = mutableListOf(),
            calls = calls,
        )
    }

    /**
     * THE REGRESSION TEST. On 2026-12-21 the stage relaxed `TIGHT_SPIRAL` from 0.30 to 0.70 on a
     * meal rise and the dose path applied 0.30 anyway, taking 0.44 U off a bolus the stage had
     * decided to let through. The outcome must carry 0.70, never 0.30.
     */
    @Test
    fun the_outcome_carries_the_relaxed_damping_not_the_catalogue_one() {
        val outcome = runStage(analysis(TrajectoryType.TIGHT_SPIRAL, smbDamping = 0.30, intervalStretch = 1.80))
        assertNotNull(outcome)
        assertTrue(outcome.armed)
        assertEquals(0.70, outcome.smbDamping, 1e-9, "the stage relaxed to 0.70; 0.30 is the catalogue value")
        assertEquals(1.10, outcome.intervalStretch, 1e-9, "the stage relaxed the stretch too")
        // And the dose path must read exactly that.
        assertEquals(0.70, TrajectoryModulationApply.resolve(true, outcome).smbFactor, 1e-9)
        assertEquals(1.10, TrajectoryModulationApply.resolve(true, outcome).intervalFactor, 1e-9)
    }

    /** Without a meal rise the catalogue value is the right one and must come through unchanged. */
    @Test
    fun without_a_meal_rise_the_catalogue_damping_comes_through() {
        val outcome = runStage(
            analysis(TrajectoryType.TIGHT_SPIRAL, smbDamping = 0.30, intervalStretch = 1.80),
            mealRise = false,
        )
        assertNotNull(outcome)
        assertEquals(0.30, outcome.smbDamping, 1e-9)
        assertEquals(1.80, outcome.intervalStretch, 1e-9)
    }

    /**
     * The stage's gate is the dose path's gate. Below the relevance threshold the stage changes
     * nothing, so the proposal must not be cut either.
     */
    @Test
    fun a_gated_stage_hands_back_nothing() {
        val outcome = runStage(
            analysis(TrajectoryType.TIGHT_SPIRAL, smbDamping = 0.30, intervalStretch = 1.80),
            relevanceScore = 0.4,
        )
        assertNull(outcome)
        assertTrue(TrajectoryModulationApply.resolve(true, outcome).neutral)
    }

    @Test
    fun the_guard_switch_off_hands_back_nothing() {
        assertNull(runStage(analysis(TrajectoryType.TIGHT_SPIRAL, 0.30, 1.80), guardOn = false))
    }

    @Test
    fun a_warming_up_stage_hands_back_nothing() {
        assertNull(runStage(result = null))
    }

    /** A stage that threw must not steer the dose path, whatever it had already written. */
    @Test
    fun a_failed_stage_hands_back_nothing() {
        val calls = object : AimiTrajectoryCalls by FakeCalls(null) {
            override fun analyze(history: List<PhaseSpaceState>, orbit: StableOrbit): TrajectoryAnalysis =
                error("analysis failed")
        }
        assertNull(runStage(result = null, calls = calls))
    }
}
