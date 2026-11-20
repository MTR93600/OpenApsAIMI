// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.enrich

import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.DAY
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.MIDNIGHT
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.MINUTE
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.TICK
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.facts
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.flatProfile
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.history
import app.aaps.plugins.aimilearning.history.CarbsEntry
import app.aaps.plugins.aimilearning.history.PumpDailyTotal
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeSampleEnricherTest {

    private val utc = TimeZone.UTC

    @Test
    fun a_clean_tick_gets_every_field_and_enters_the_corpus() {
        val h = history(carbs = listOf(CarbsEntry(TICK - 3 * 60 * MINUTE, 40.0)))
        val e = NativeSampleEnricher.enrich(facts(), h, utc)

        val tdd = assertNotNull(e.tdd)
        assertEquals(1.0, tdd.tdd7dPerHour, 1e-9) // flat profile at 1 U/h, no bolus
        assertEquals(1.0, tdd.tddDailyPerHour, 1e-9)
        assertEquals(180, e.lastCarbAgeMin)
        assertEquals(SampleContext.OTHER, e.context)
        assertEquals(0.4, e.labelSmbU)
        assertEquals(0, e.exclusionFlags)
        assertEquals(0, e.regimeFlags)
        assertTrue(e.inResidualCorpus)
    }

    @Test
    fun no_profile_means_no_tdd_and_filter_f5() {
        val e = NativeSampleEnricher.enrich(facts(), history(profiles = emptyList()), utc)
        assertNull(e.tdd)
        assertEquals(ExclusionFlags.F5_TDD, e.exclusionFlags)
        assertFalse(e.inResidualCorpus)
    }

    @Test
    fun a_previous_day_far_from_the_pump_total_sets_f5() {
        // The previous day gives 24 U from the flat profile; the pump said 40 U.
        val h = history(pumpDailyTotals = listOf(PumpDailyTotal(MIDNIGHT - DAY, totalU = 40.0, basalU = 0.0, bolusU = 0.0)))
        val e = NativeSampleEnricher.enrich(facts(), h, utc)
        assertNotNull(e.tdd) // the features stay: only the corpus loses the row
        assertEquals(ExclusionFlags.F5_TDD, e.exclusionFlags)
        assertFalse(e.inResidualCorpus)
    }

    @Test
    fun a_divergent_day_j_minus_3_sets_f5() {
        // Every day of the 7 day window gives 24 U; the pump agrees, except for day J-3.
        val totals = (1..7).map { PumpDailyTotal(MIDNIGHT - it * DAY, totalU = if (it == 3) 40.0 else 24.0, basalU = 0.0, bolusU = 0.0) }
        val e = NativeSampleEnricher.enrich(facts(), history(pumpDailyTotals = totals), utc)
        assertEquals(ExclusionFlags.F5_TDD, e.exclusionFlags)
        assertFalse(e.inResidualCorpus)
    }

    @Test
    fun all_days_close_to_the_pump_do_not_set_f5() {
        val totals = (1..7).map { PumpDailyTotal(MIDNIGHT - it * DAY, totalU = 25.0, basalU = 0.0, bolusU = 0.0) }
        val e = NativeSampleEnricher.enrich(facts(), history(pumpDailyTotals = totals), utc)
        assertEquals(0, e.exclusionFlags)
        assertTrue(e.inResidualCorpus)
    }

    @Test
    fun a_pump_total_of_the_tick_day_is_not_checked() {
        // Known limit: the day of the tick is not over when the row is written.
        val h = history(pumpDailyTotals = listOf(PumpDailyTotal(MIDNIGHT, totalU = 40.0, basalU = 0.0, bolusU = 0.0)))
        assertEquals(0, NativeSampleEnricher.enrich(facts(), h, utc).exclusionFlags)
    }

    @Test
    fun an_aberrant_label_is_removed_and_the_row_leaves_the_corpus() {
        val e = NativeSampleEnricher.enrich(facts(labelSmbU = 20.0), history(), utc)
        assertNull(e.labelSmbU)
        assertEquals(ExclusionFlags.F9_LABEL_ABERRANT, e.exclusionFlags)
        assertFalse(e.inResidualCorpus)
    }

    @Test
    fun context_uses_the_local_hour_of_the_facts() {
        val e = NativeSampleEnricher.enrich(facts(localHour = 3), history(profiles = listOf(flatProfile())), utc)
        assertEquals(SampleContext.NIGHT, e.context)
    }
}
