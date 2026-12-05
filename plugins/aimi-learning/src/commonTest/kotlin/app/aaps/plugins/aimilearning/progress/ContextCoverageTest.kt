// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.progress

import app.aaps.plugins.aimilearning.enrich.SampleContext
import kotlin.test.Test
import kotlin.test.assertEquals

class ContextCoverageTest {

    @Test
    fun common_contexts_use_500_and_100_for_covered() {
        assertEquals(CoverageLevel.COVERED, ContextCoverage.level(SampleContext.NIGHT, 500, 100))
        assertEquals(CoverageLevel.POOR, ContextCoverage.level(SampleContext.NIGHT, 499, 100))
        assertEquals(CoverageLevel.POOR, ContextCoverage.level(SampleContext.NIGHT, 500, 99))
    }

    @Test
    fun common_contexts_use_100_and_20_for_poor() {
        assertEquals(CoverageLevel.POOR, ContextCoverage.level(SampleContext.MEAL_ANNOUNCED, 100, 20))
        assertEquals(CoverageLevel.ABSENT, ContextCoverage.level(SampleContext.MEAL_ANNOUNCED, 99, 20))
        assertEquals(CoverageLevel.ABSENT, ContextCoverage.level(SampleContext.MEAL_ANNOUNCED, 100, 19))
        assertEquals(CoverageLevel.ABSENT, ContextCoverage.level(SampleContext.OTHER, 0, 0))
    }

    @Test
    fun post_hypo_has_lower_thresholds() {
        assertEquals(CoverageLevel.COVERED, ContextCoverage.level(SampleContext.POST_HYPO, 200, 40))
        assertEquals(CoverageLevel.POOR, ContextCoverage.level(SampleContext.POST_HYPO, 199, 40))
        assertEquals(CoverageLevel.POOR, ContextCoverage.level(SampleContext.POST_HYPO, 50, 10))
        assertEquals(CoverageLevel.ABSENT, ContextCoverage.level(SampleContext.POST_HYPO, 49, 10))
        assertEquals(CoverageLevel.ABSENT, ContextCoverage.level(SampleContext.POST_HYPO, 50, 9))
    }

    @Test
    fun every_other_context_uses_the_common_thresholds() {
        val common = SampleContext.entries - SampleContext.POST_HYPO
        for (context in common) {
            assertEquals(CoverageLevel.POOR, ContextCoverage.level(context, 200, 40), context.name)
        }
    }
}
