// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.core.interfaces.aps.ml.MlContextCounts
import app.aaps.core.interfaces.aps.ml.MlHostSampleStats
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleCompletion
import app.aaps.core.interfaces.aps.ml.MlSampleCounts
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.progress.CoverageLevel
import app.aaps.plugins.ml.residual.ResidualFixtures.HOUR
import app.aaps.plugins.ml.residual.ResidualFixtures.T0
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The coverage levels the OpenAPS SMB cap reads. Synthetic counts only. */
class MlSmbContextCoverageTest {

    private val noSamples = MlSampleCounts(0, 0, 0, 0, 0, null, null)

    private fun stats(vararg contexts: MlContextCounts) = MlHostSampleStats(HOST_ID, noSamples, noSamples, contexts.toList())

    private class StatsStore(var stats: MlHostSampleStats) : MlSampleStore {

        var reads = 0

        override suspend fun hostStats(hostId: String, recentSinceMs: Long): MlHostSampleStats {
            reads++
            return stats
        }

        override suspend fun insertSamples(samples: List<MlSample>): Int = throw UnsupportedOperationException("not used here")
        override suspend fun insertPendingSamples(samples: List<MlSample>): List<Long?> = throw UnsupportedOperationException("not used here")
        override suspend fun completeSamples(completions: List<MlSampleCompletion>): Int = throw UnsupportedOperationException("not used here")
        override suspend fun loadPendingSamples(after: MlSampleRow?, limit: Int): List<MlSampleRow> = throw UnsupportedOperationException("not used here")
        override suspend fun oldestPendingMs(hostId: String): Long? = throw UnsupportedOperationException("not used here")
        override suspend fun countSamples(hostId: String): Int = throw UnsupportedOperationException("not used here")
        override suspend fun loadRegimeRows(fromMs: Long, toMs: Long): List<MlSampleRegimeRow> = throw UnsupportedOperationException("not used here")
        override suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow> =
            throw UnsupportedOperationException("not used here")
    }

    @Test
    fun the_levels_follow_the_rule_of_the_screen() {
        val levels = coverageLevels(
            stats(
                MlContextCounts(MlSample.ContextCode.OTHER, samples = 700, usableSamples = 600, usableLabelNonZero = 120),
                MlContextCounts(MlSample.ContextCode.NIGHT, samples = 200, usableSamples = 150, usableLabelNonZero = 30),
                // After a low has lower thresholds: 200 and 40 are enough.
                MlContextCounts(MlSample.ContextCode.POST_HYPO, samples = 250, usableSamples = 200, usableLabelNonZero = 40),
            )
        )
        assertEquals(CoverageLevel.COVERED, levels[SampleContext.OTHER])
        assertEquals(CoverageLevel.POOR, levels[SampleContext.NIGHT])
        assertEquals(CoverageLevel.COVERED, levels[SampleContext.POST_HYPO])
        // No count at all: not enough data.
        assertEquals(CoverageLevel.ABSENT, levels[SampleContext.MEAL_ANNOUNCED])
        assertEquals(SampleContext.entries.size, levels.size)
    }

    @Test
    fun the_level_is_unknown_before_the_first_read_and_when_the_read_is_too_old() = runTest {
        val store = StatsStore(stats(MlContextCounts(MlSample.ContextCode.OTHER, samples = 700, usableSamples = 600, usableLabelNonZero = 120)))
        val coverage = MlSmbContextCoverage(store, backgroundScope, logError = {})

        assertNull(coverage.levelAt(SampleContext.OTHER, T0))
        coverage.onTick(T0)
        runCurrent()
        assertEquals(CoverageLevel.COVERED, coverage.levelAt(SampleContext.OTHER, T0 + HOUR))
        assertEquals(CoverageLevel.ABSENT, coverage.levelAt(SampleContext.NIGHT, T0 + HOUR))
        assertNull(coverage.levelAt(SampleContext.OTHER, T0 + MlSmbContextCoverage.MAX_AGE_MS + 1))
    }

    @Test
    fun the_counts_are_read_at_most_every_half_hour() = runTest {
        val store = StatsStore(stats())
        val coverage = MlSmbContextCoverage(store, backgroundScope, logError = {})
        coverage.onTick(T0)
        runCurrent()
        coverage.onTick(T0 + MlSmbContextCoverage.REFRESH_MS - 1)
        runCurrent()
        assertEquals(1, store.reads)
        coverage.onTick(T0 + MlSmbContextCoverage.REFRESH_MS)
        runCurrent()
        assertEquals(2, store.reads)
    }

    private companion object {

        const val HOST_ID = "OPENAPS_SMB"
    }
}
