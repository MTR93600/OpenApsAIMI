package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.plugins.aps.openAPSAIMI.orchestration.DoseTerminalSnapshot
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The one-tick hold of a declared-meal prebolus ([LegacyPrebolusStandDown]). */
class LegacyPrebolusStandDownTest {

    private val now = 1_000_000_000_000L
    private val minute = 60_000L
    private val lgs = 70.0

    private fun previous(mgdl: Double, ageMin: Long = 5) =
        LegacyPrebolusStandDown.Previous(mgdl, now - ageMin * minute)

    @Test
    fun a_hard_fall_with_a_predicted_low_holds() {
        assertTrue(LegacyPrebolusStandDown.held(-4.0, previous(41.0), now, lgs))
    }

    /** A fall alone is a glucose gate on a declared meal. That was decided against. */
    @Test
    fun a_hard_fall_alone_does_not_hold() {
        assertFalse(LegacyPrebolusStandDown.held(-6.0, previous(120.0), now, lgs))
        assertFalse(LegacyPrebolusStandDown.held(-6.0, null, now, lgs))
    }

    /** The prediction alone is one tick old and too often wrong. */
    @Test
    fun a_predicted_low_without_a_fall_does_not_hold() {
        assertFalse(LegacyPrebolusStandDown.held(0.0, previous(41.0), now, lgs))
        assertFalse(LegacyPrebolusStandDown.held(-2.9, previous(41.0), now, lgs))
        assertFalse(LegacyPrebolusStandDown.held(Double.NaN, previous(41.0), now, lgs))
    }

    /** The curve stops at its floor, it does not predict there. */
    @Test
    fun a_terminal_at_the_curve_floor_says_nothing() {
        assertFalse(LegacyPrebolusStandDown.held(-6.0, previous(DoseTerminalSnapshot.NUMERIC_FLOOR_MGDL), now, lgs))
        assertTrue(LegacyPrebolusStandDown.held(-6.0, previous(DoseTerminalSnapshot.NUMERIC_FLOOR_MGDL + 2.0), now, lgs))
    }

    @Test
    fun an_old_prediction_is_not_used() {
        assertTrue(LegacyPrebolusStandDown.held(-6.0, previous(41.0, ageMin = 10), now, lgs))
        assertFalse(LegacyPrebolusStandDown.held(-6.0, previous(41.0, ageMin = 11), now, lgs))
        // A clock that went back must not hold anything.
        assertFalse(LegacyPrebolusStandDown.held(-6.0, previous(41.0, ageMin = -1), now, lgs))
    }

    @Test
    fun a_terminal_above_the_lgs_line_does_not_hold() {
        assertFalse(LegacyPrebolusStandDown.held(-6.0, previous(70.0), now, lgs))
        assertFalse(LegacyPrebolusStandDown.held(-6.0, previous(41.0), now, 0.0))
    }
}
