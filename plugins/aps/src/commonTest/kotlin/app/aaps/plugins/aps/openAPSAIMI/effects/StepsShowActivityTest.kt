package app.aaps.plugins.aps.openAPSAIMI.effects

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The contract of [stepsShowActivity]: an unknown step count never counts as activity, and never
 * counts as stillness either.
 *
 * This guards a gesture that gives LESS insulin, by raising the target to 130. On an iPhone the
 * step getters answer null whenever a refresh has failed, which is why the readings are nullable.
 */
class StepsShowActivityTest {

    @Test
    fun aRealWalkShowsActivity() {
        assertTrue(stepsShowActivity(steps5 = 120, steps10 = 240, steps30 = 900, steps180 = 1200))
        assertTrue(stepsShowActivity(steps5 = 10, steps10 = 30, steps30 = 100, steps180 = 1600))
    }

    @Test
    fun sittingStillDoesNotShowActivity() {
        assertFalse(stepsShowActivity(steps5 = 0, steps10 = 0, steps30 = 0, steps180 = 0))
        assertFalse(stepsShowActivity(steps5 = 0, steps10 = 0, steps30 = 900, steps180 = 1200))
    }

    /**
     * The point of the whole change. Every reading unknown must not fire the gesture, and must not
     * be reported as stillness either - the caller sees `false` and that is all it may conclude.
     */
    @Test
    fun anUnknownReadingNeverShowsActivity() {
        assertFalse(stepsShowActivity(steps5 = null, steps10 = null, steps30 = null, steps180 = null))
    }

    /**
     * A partly known reading is still not evidence. Without the 5-minute count there is no sign
     * that step data exists at all, so a stale 30-minute total must not fire the gesture on its own.
     */
    @Test
    fun aMissingFiveMinuteCountBlocksItEvenWhenTheLongerTotalsLookActive() {
        assertFalse(stepsShowActivity(steps5 = null, steps10 = 240, steps30 = 900, steps180 = 1200))
    }

    /** The thresholds themselves, so a later edit cannot move them without saying so. */
    @Test
    fun theThresholdsAreFiveHundredOverThirtyMinutesOrFifteenHundredOverThreeHours() {
        assertTrue(stepsShowActivity(steps5 = 1, steps10 = 1, steps30 = 500, steps180 = 0))
        assertFalse(stepsShowActivity(steps5 = 1, steps10 = 1, steps30 = 499, steps180 = 1500))
        assertTrue(stepsShowActivity(steps5 = 1, steps10 = 1, steps30 = 499, steps180 = 1501))
    }

    /** The ten-minute count must be strictly positive, whatever the longer totals say. */
    @Test
    fun aZeroTenMinuteCountBlocksItWhateverTheRest() {
        assertFalse(stepsShowActivity(steps5 = 5, steps10 = 0, steps30 = 5000, steps180 = 9000))
        assertFalse(stepsShowActivity(steps5 = 5, steps10 = null, steps30 = 5000, steps180 = 9000))
    }
}
