// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.enrich

import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.HOUR
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.MINUTE
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.TICK
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.history
import app.aaps.plugins.aimilearning.history.CarbsEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LastCarbAgeTest {

    private fun age(vararg carbs: CarbsEntry) = LastCarbAge.minutes(history(carbs = carbs.toList()), TICK)

    @Test
    fun minutes_are_cut_not_rounded() {
        assertEquals(89, age(CarbsEntry(TICK - 90 * MINUTE + 30_000L, 20.0)))
    }

    @Test
    fun the_last_entry_before_the_tick_wins() {
        assertEquals(10, age(CarbsEntry(TICK - 2 * HOUR, 40.0), CarbsEntry(TICK - 10 * MINUTE, 5.0)))
    }

    @Test
    fun carbs_at_the_tick_are_zero_minutes_old() {
        assertEquals(0, age(CarbsEntry(TICK, 20.0)))
    }

    @Test
    fun carbs_after_the_tick_are_ignored() {
        assertEquals(60, age(CarbsEntry(TICK - HOUR, 20.0), CarbsEntry(TICK + MINUTE, 20.0)))
    }

    @Test
    fun six_hours_is_the_limit() {
        assertEquals(360, age(CarbsEntry(TICK - 6 * HOUR, 20.0)))
        assertNull(age(CarbsEntry(TICK - 6 * HOUR - 1, 20.0)))
    }

    @Test
    fun no_carbs_is_null_not_zero() {
        assertNull(age())
    }

    /** Spec 7 section 5: an entry of 0 g is not a meal. */
    @Test
    fun a_zero_gram_entry_is_skipped() {
        assertEquals(60, age(CarbsEntry(TICK - HOUR, 20.0), CarbsEntry(TICK - 5 * MINUTE, 0.0)))
    }

    @Test
    fun only_zero_gram_entries_is_null() {
        assertNull(age(CarbsEntry(TICK - HOUR, 0.0), CarbsEntry(TICK - 5 * MINUTE, 0.0)))
    }

    @Test
    fun a_zero_gram_entry_does_not_hide_the_six_hour_limit() {
        assertNull(age(CarbsEntry(TICK - 7 * HOUR, 20.0), CarbsEntry(TICK - 5 * MINUTE, 0.0)))
    }
}
