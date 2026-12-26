package app.aaps.plugins.aps.openAPSAIMI.safety

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Declaring a meal must not clear by itself the guards that an earlier low has earned.
 *
 * Two of [CorrectionAggressionGate]'s early returns could be tripped by the declaration alone:
 * the meal sets a low temp target, which pulled the rebound ceiling down with it, and
 * `isLowInsideDeclaredMeal` had no time test, so a low that was over before the declaration still
 * counted as a low of that meal. Both are pinned here.
 *
 * The numbers are chosen to show the rule, not taken from anyone's data: profile target 90, meal
 * temp target 80, glucose 115, a low of 65 inside the lookback.
 */
class PostHypoMealGuardTest {

    private fun tick(armed: Boolean, declaredMeal: Boolean = true, minBgSinceMeal: Double? = null) =
        CorrectionAggressionGate.Input(
            bg = 115.0,
            targetBg = 80.0,
            deltaMgdl5m = 0.0,
            shortAvgDelta = 0.0,
            combinedDelta = 0.0,
            cob = 0.0,
            minBgLookback75m = 65.0,
            estimatedCarbs = 0.0,
            estimatedCarbsAgeMin = Double.MAX_VALUE,
            uamConfidence = 0.0,
            estimatedRa = 0.0,
            explicitMealMode = false,
            hasRecentMealEstimate = false,
            isConfirmedHighRise = false,
            declaredMealEpisode = declaredMeal,
            profileTargetBg = 90.0,
            minBgSinceDeclaredMealMgdl = minBgSinceMeal,
            postHypoMealGuardArmed = armed,
        )

    /**
     * The low is inside the 75 minute lookback but nothing low has happened since the declaration,
     * so it belongs to an earlier event and the rebound guard must hold.
     */
    @Test
    fun aLowThatEndedBeforeTheDeclarationIsNotALowOfThatMeal() {
        val asIs = tick(armed = false)
        assertTrue(CorrectionAggressionGate.isLowInsideDeclaredMeal(asIs), "the old reading exempts it")
        assertFalse(CorrectionAggressionGate.isReboundGuardPattern(asIs, mealFull = false))

        val armed = tick(armed = true, minBgSinceMeal = null)
        assertFalse(CorrectionAggressionGate.isLowInsideDeclaredMeal(armed))
        assertTrue(CorrectionAggressionGate.isReboundGuardPattern(armed, mealFull = false), "the guard holds")
    }

    /** A low that really did happen inside the meal still exempts it: the prebolus's own low. */
    @Test
    fun aLowSinceTheDeclarationStillExemptsTheMeal() {
        val armed = tick(armed = true, minBgSinceMeal = 62.0)
        assertTrue(CorrectionAggressionGate.isLowInsideDeclaredMeal(armed))
        assertFalse(CorrectionAggressionGate.isReboundGuardPattern(armed, mealFull = false))
    }

    /**
     * The meal's own temp target pulled the ceiling from profile+30 down to target+30, under a
     * glucose that was already above it. Armed, the ceiling follows the profile target.
     */
    @Test
    fun aLowTempTargetCannotLowerTheReboundCeiling() {
        assertEquals(110.0, CorrectionAggressionGate.reboundCeilingMgdl(tick(armed = false)), absoluteTolerance = 1e-9)
        assertEquals(120.0, CorrectionAggressionGate.reboundCeilingMgdl(tick(armed = true)), absoluteTolerance = 1e-9)
    }

    /** A temp target ABOVE the profile, set to protect activity, must still raise the ceiling. */
    @Test
    fun aHighTempTargetStillRaisesTheCeiling() {
        val raised = tick(armed = true).copy(targetBg = 130.0)
        assertEquals(160.0, CorrectionAggressionGate.reboundCeilingMgdl(raised), absoluteTolerance = 1e-9)
    }

    /**
     * A temp target alone moves the rebound ceiling on almost every tick. That must NOT produce a
     * line: only a tick whose verdict changes is worth one, or the few that matter are buried.
     */
    @Test
    fun aTempTargetThatDoesNotChangeTheVerdictIsSilent() {
        val quiet = tick(armed = false, declaredMeal = false).copy(bg = 100.0, minBgLookback75m = 100.0)
        assertEquals(110.0, CorrectionAggressionGate.reboundCeilingMgdl(quiet), absoluteTolerance = 1e-9)
        assertEquals(120.0, CorrectionAggressionGate.reboundCeilingMgdl(quiet.copy(postHypoMealGuardArmed = true)), absoluteTolerance = 1e-9)
        assertEquals("", CorrectionAggressionGate.postHypoMealGuardShadow(quiet), "the ceiling moved but the verdict did not")
    }

    /** With no meal declared and no temp target, the two readings must agree exactly. */
    @Test
    fun withoutAMealOrATempTargetTheGuardChangesNothing() {
        val plain = tick(armed = false, declaredMeal = false).copy(targetBg = 90.0)
        val armed = plain.copy(postHypoMealGuardArmed = true)
        assertEquals(
            CorrectionAggressionGate.isReboundGuardPattern(plain, mealFull = false),
            CorrectionAggressionGate.isReboundGuardPattern(armed, mealFull = false),
        )
        assertEquals("", CorrectionAggressionGate.postHypoMealGuardShadow(plain))
    }

    /** Disarmed, the tick still says what it would have changed, so the key can be judged first. */
    @Test
    fun theShadowLineNamesWhatWouldChange() {
        val shadow = CorrectionAggressionGate.postHypoMealGuardShadow(tick(armed = false))
        assertTrue(shadow.contains("POST_HYPO_MEAL_GUARD[would]"), shadow)
        assertTrue(shadow.contains("reboundGuard:false->true"), shadow)
        assertTrue(shadow.contains("lowOutsideMeal"), shadow)
        assertTrue(shadow.contains("ceiling110to120"), shadow)
    }

    @Test
    fun armedTheShadowLineSaysApplied() {
        assertTrue(CorrectionAggressionGate.postHypoMealGuardShadow(tick(armed = true)).contains("[applied]"))
    }
}
