// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.enrich

import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.MINUTE
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.TICK
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.history
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.readings
import app.aaps.plugins.aimilearning.history.CarbsEntry
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ContextClassifierTest {

    private fun classify(
        bg: Double = 120.0,
        shortAvgDelta: Double? = 0.0,
        cob: Double? = 0.0,
        hour: Int = 12,
        carbs: List<CarbsEntry> = emptyList(),
        glucose: List<GlucoseEntry> = readings(),
    ) = ContextClassifier.classify(history(carbs = carbs, glucose = glucose), TICK, bg, shortAvgDelta, cob, hour)

    @Test
    fun c1_post_hypo_from_a_low_reading_in_the_last_hour() {
        val low = readings() + GlucoseEntry(TICK - 60 * MINUTE, 65.0)
        assertEquals(SampleContext.POST_HYPO, classify(glucose = low))
        val tooOld = readings().filter { it.timestamp != TICK - 61 * MINUTE } + GlucoseEntry(TICK - 61 * MINUTE, 65.0)
        assertEquals(SampleContext.OTHER, classify(glucose = tooOld))
    }

    @Test
    fun c1_post_hypo_from_the_bg_of_the_tick() {
        assertEquals(SampleContext.POST_HYPO, classify(bg = 69.0))
    }

    @Test
    fun c1_wins_over_a_meal() {
        val low = readings() + GlucoseEntry(TICK - 20 * MINUTE, 60.0)
        assertEquals(SampleContext.POST_HYPO, classify(glucose = low, carbs = listOf(CarbsEntry(TICK - 10 * MINUTE, 30.0))))
    }

    @Test
    fun c2_meal_announced_in_the_last_30_minutes() {
        assertEquals(SampleContext.MEAL_ANNOUNCED, classify(bg = 250.0, carbs = listOf(CarbsEntry(TICK - 30 * MINUTE, 20.0))))
        assertEquals(SampleContext.OTHER, classify(carbs = listOf(CarbsEntry(TICK - 31 * MINUTE, 20.0))))
    }

    @Test
    fun c2_needs_carbs_above_zero() {
        // Spec 7 section 5: a 0 g entry is no meal, also not for the 2 hour rules of C3 and C4.
        // (Spec 1 counted it as a carbs entry there; spec 7 wins.)
        assertEquals(SampleContext.HYPER_CORRECTION, classify(bg = 250.0, carbs = listOf(CarbsEntry(TICK - 10 * MINUTE, 0.0))))
    }

    @Test
    fun a_zero_gram_entry_does_not_block_an_unannounced_rise() {
        assertEquals(SampleContext.UNANNOUNCED_RISE, classify(shortAvgDelta = 5.0, carbs = listOf(CarbsEntry(TICK - 100 * MINUTE, 0.0))))
    }

    @Test
    fun c3_hyper_correction() {
        assertEquals(SampleContext.HYPER_CORRECTION, classify(bg = 180.0, cob = null))
        assertEquals(SampleContext.HYPER_CORRECTION, classify(bg = 200.0, cob = 0.5))
        assertEquals(SampleContext.OTHER, classify(bg = 200.0, cob = 0.6))
        assertEquals(SampleContext.OTHER, classify(bg = 200.0, carbs = listOf(CarbsEntry(TICK - 119 * MINUTE, 20.0))))
    }

    @Test
    fun c3_wins_over_a_rise() {
        assertEquals(SampleContext.HYPER_CORRECTION, classify(bg = 200.0, shortAvgDelta = 5.0))
    }

    @Test
    fun c4_unannounced_rise() {
        assertEquals(SampleContext.UNANNOUNCED_RISE, classify(shortAvgDelta = 3.0))
        assertEquals(SampleContext.OTHER, classify(shortAvgDelta = 2.9))
        assertEquals(SampleContext.OTHER, classify(shortAvgDelta = null))
        assertEquals(SampleContext.OTHER, classify(shortAvgDelta = 5.0, carbs = listOf(CarbsEntry(TICK - 100 * MINUTE, 20.0))))
    }

    @Test
    fun c4_wins_over_the_night() {
        assertEquals(SampleContext.UNANNOUNCED_RISE, classify(shortAvgDelta = 4.0, hour = 2))
    }

    @Test
    fun c5_night_is_from_0_to_6() {
        assertEquals(SampleContext.NIGHT, classify(hour = 0))
        assertEquals(SampleContext.NIGHT, classify(hour = 5))
        assertEquals(SampleContext.OTHER, classify(hour = 6))
        assertEquals(SampleContext.OTHER, classify(hour = 23))
    }

    @Test
    fun no_bg_means_no_context() {
        assertNull(classify(bg = Double.NaN))
    }
}
