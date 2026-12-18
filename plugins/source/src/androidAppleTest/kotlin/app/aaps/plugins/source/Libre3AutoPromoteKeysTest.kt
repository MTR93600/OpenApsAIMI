package app.aaps.plugins.source

import app.aaps.plugins.source.keys.Libre3BooleanKey
import app.aaps.plugins.source.keys.Libre3IntKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The automatic pre-soak switch of the Libre 3, as both phones read it.
 *
 * These two keys moved to commonMain when the iPhone learned to promote, so one setting now drives
 * both phones and the user does not meet two switches that mean the same thing. The names must not
 * change: a user who already set them on Android would silently fall back to the default.
 */
class Libre3AutoPromoteKeysTest {

    @Test
    fun theSwitchIsOffUntilTheUserAsksForIt() {
        // It stops the sensor in use and the rest of its life is lost, so nobody gets it by surprise.
        assertFalse(Libre3BooleanKey.AutoPromote.defaultValue)
    }

    @Test
    fun theStoredNamesAreTheOnesAndroidAlreadyWrote() {
        assertEquals("libre3_staging_auto_promote", Libre3BooleanKey.AutoPromote.key)
        assertEquals("libre3_staging_auto_promote_hours", Libre3IntKey.AutoPromoteHours.key)
    }

    @Test
    fun theDelayCannotBeSetShorterThanASoakWorthHaving() {
        val hours = Libre3IntKey.AutoPromoteHours
        assertEquals(10, hours.defaultValue)
        assertEquals(6, hours.min)
        assertEquals(24, hours.max)
    }

    @Test
    fun theHoursFollowTheSwitch() {
        // Shown and used only while the switch is on, so the hours cannot be read as a promise.
        assertEquals(Libre3BooleanKey.AutoPromote, Libre3IntKey.AutoPromoteHours.dependency)
    }

    @Test
    fun theAutomaticSwitchWaitsForRealRecentReadings() {
        val nowMs = 1_700_000_000_000L
        val soakStart = nowMs - 12L * 60 * 60 * 1000
        val good = List(10) { nowMs - it * 60_000L to 120.0 }

        assertEquals(
            StagingAutoPromotion.Decision.PROMOTE,
            StagingAutoPromotion.decide(
                enabled = true, delayHours = 10, startMs = soakStart,
                readings = good, minRecentReadings = 8, nowMs = nowMs,
            ),
        )

        // A sensor at its low rail is not reading glucose, whatever the count says.
        assertEquals(
            StagingAutoPromotion.Decision.RAILED,
            StagingAutoPromotion.decide(
                enabled = true, delayHours = 10, startMs = soakStart,
                readings = good + (nowMs to StagingAutoPromotion.RAIL_LOW_MGDL),
                minRecentReadings = 8, nowMs = nowMs,
            ),
        )

        // Soaked long enough, but the link went quiet: switching now would leave the loop blind.
        assertEquals(
            StagingAutoPromotion.Decision.STALE,
            StagingAutoPromotion.decide(
                enabled = true, delayHours = 10, startMs = soakStart,
                readings = List(10) { nowMs - 20L * 60_000 - it * 60_000L to 120.0 },
                minRecentReadings = 8, nowMs = nowMs,
            ),
        )

        assertTrue(
            StagingAutoPromotion.decide(
                enabled = false, delayHours = 10, startMs = soakStart,
                readings = good, minRecentReadings = 8, nowMs = nowMs,
            ) == StagingAutoPromotion.Decision.DISABLED,
        )
    }
}
