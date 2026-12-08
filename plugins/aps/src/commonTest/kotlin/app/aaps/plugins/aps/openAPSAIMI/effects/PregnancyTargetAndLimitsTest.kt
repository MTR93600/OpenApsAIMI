package app.aaps.plugins.aps.openAPSAIMI.effects

import kotlin.test.Test
import kotlin.test.assertEquals

/** While the pregnancy mode is applied: the target ceiling and the factor on the SMB and IOB limits. */
class PregnancyTargetAndLimitsTest {

    @Test
    fun a_higher_target_comes_down_to_the_ceiling() {
        assertEquals(100.0, pregnancyTarget(120.0, 100.0, tempTargetSet = false, protectiveTargetRaised = false))
    }

    @Test
    fun a_lower_target_of_the_user_is_kept() {
        assertEquals(90.0, pregnancyTarget(90.0, 100.0, tempTargetSet = false, protectiveTargetRaised = false))
    }

    @Test
    fun nothing_changes_when_the_mode_is_not_applied() {
        assertEquals(120.0, pregnancyTarget(120.0, null, tempTargetSet = false, protectiveTargetRaised = false))
    }

    @Test
    fun a_temp_target_is_never_touched() {
        assertEquals(140.0, pregnancyTarget(140.0, 100.0, tempTargetSet = true, protectiveTargetRaised = false))
    }

    @Test
    fun a_target_raised_to_protect_is_kept() {
        // BG falling or activity: AIMI raised the target on purpose, the pregnancy ceiling does not undo it.
        assertEquals(130.0, pregnancyTarget(130.0, 100.0, tempTargetSet = false, protectiveTargetRaised = true))
    }

    @Test
    fun the_limit_factor_follows_the_gestation_factor_inside_its_bounds() {
        assertEquals(1.0, gestationCapLimitFactor(1.0))
        assertEquals(1.5, gestationCapLimitFactor(1.5))
        assertEquals(0.85, gestationCapLimitFactor(0.85))
        assertEquals(GESTATION_CAP_MAX, gestationCapLimitFactor(3.0))
        assertEquals(GESTATION_CAP_MIN, gestationCapLimitFactor(0.1))
    }

    @Test
    fun a_broken_factor_never_moves_a_limit() {
        assertEquals(1.0, gestationCapLimitFactor(Double.NaN))
        assertEquals(1.0, gestationCapLimitFactor(Double.POSITIVE_INFINITY))
    }
}
