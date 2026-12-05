// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import app.aaps.core.interfaces.aps.ml.MlContextCounts
import app.aaps.core.interfaces.aps.ml.MlHostSampleStats
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleCounts
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.progress.CoverageLevel
import app.aaps.plugins.aimilearning.progress.LearningStage
import app.aaps.plugins.aimilearning.progress.ProgressCounter
import app.aaps.plugins.aimilearning.progress.SlowPathProgress.DAY_MS
import app.aaps.plugins.ml.MlCapture
import app.aaps.plugins.ml.MlCaptureHealth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MlStatusUiStateTest {

    private val now = 1_795_219_200_000L

    private val empty = MlSampleCounts(0, 0, 0, 0, 0, null, null)

    @Test
    fun the_cards_show_the_accepted_hosts() {
        assertEquals(MlCapture.ACCEPTED_HOSTS, MlStatusViewModel.HOSTS.toSet())
        assertEquals(MlStatusViewModel.HOSTS.size, MlStatusViewModel.HOSTS.toSet().size)
    }

    @Test
    fun only_the_aimi_card_learns_from_the_live_loop_only() {
        // AIMI rows are VALUE rows: they never enter the residual corpus, so the residual counters
        // would stay at zero for ever. The card must not show them as a collection that never ends.
        val all = MlSampleCounts(
            samples = 500, usableSamples = 0, usableDosedSamples = 0, usableDosedOutsideMealSamples = 0,
            collectionDays = 2, firstSampleMs = now - 2 * DAY_MS, lastSampleMs = now - 60_000L
        )

        val aimi = MlHostSampleStats("AIMI", all, all, emptyList()).toHostCard(now)
        val smb = MlHostSampleStats("OPENAPS_SMB", all, all, emptyList()).toHostCard(now)

        assertTrue(aimi.liveLoopOnly)
        assertEquals(500, aimi.samples)
        assertFalse(smb.liveLoopOnly)
    }

    @Test
    fun pending_rows_are_shown_apart_from_the_samples() {
        val aimi = MlHostSampleStats("AIMI", empty, empty, emptyList(), pendingSamples = 7).toHostCard(now)
        val smb = MlHostSampleStats("OPENAPS_SMB", empty, empty, emptyList(), pendingSamples = 2).toHostCard(now)

        assertEquals(0, aimi.samples)
        assertEquals(7, aimi.pendingSamples)

        val health = MlCaptureHealth(
            lastWriteOkMs = now - 60_000L, consecutiveFailures = 1, failuresSinceStart = 4, pausedUntilMs = null, droppedFromMemory = 3, lostFromMemory = 2,
        )
        assertEquals(
            MlCaptureHealthCard(
                pendingRows = 9, lastWriteOkMs = now - 60_000L, consecutiveFailures = 1, failuresSinceStart = 4, pausedUntilMs = null,
                droppedFromMemory = 3, lostFromMemory = 2,
            ),
            health.toCard(listOf(smb, aimi)),
        )
    }

    @Test
    fun a_paused_capture_keeps_its_end_time_on_the_card() {
        val health = MlCaptureHealth(
            lastWriteOkMs = null, consecutiveFailures = 0, failuresSinceStart = 3, pausedUntilMs = now + MlCapture.SUSPEND_MS, droppedFromMemory = 0, lostFromMemory = 0,
        )
        val card = health.toCard(emptyList())

        assertEquals(now + MlCapture.SUSPEND_MS, card.pausedUntilMs)
        assertNull(card.lastWriteOkMs)
        assertEquals(0, card.pendingRows)
    }

    @Test
    fun a_host_with_no_sample_has_zero_counters_and_six_absent_contexts() {
        val card = MlHostSampleStats("AIMI", empty, empty, emptyList()).toHostCard(now)

        assertEquals("AIMI", card.hostId)
        assertEquals(0, card.samples)
        assertEquals(LearningStage.COLLECTING, card.progress.stage)
        assertEquals(ProgressCounter(0, 2_000), card.progress.usableSamples)
        assertNull(card.progress.nextStageEstimateMs)
        assertNull(card.firstSampleMs)
        assertEquals(SampleContext.entries, card.coverage.map { it.context })
        assertEquals(List(6) { CoverageLevel.ABSENT }, card.coverage.map { it.level })
    }

    @Test
    fun the_counters_come_from_the_store_and_the_dosed_counts_are_the_usable_ones() {
        val all = MlSampleCounts(
            samples = 900, usableSamples = 600, usableDosedSamples = 30, usableDosedOutsideMealSamples = 9,
            collectionDays = 3, firstSampleMs = now - 3 * DAY_MS, lastSampleMs = now - 60_000L
        )

        val card = MlHostSampleStats("OPENAPS_SMB", all, all, emptyList()).toHostCard(now)

        assertEquals(900, card.samples)
        assertEquals(ProgressCounter(3, 7), card.progress.collectionDays)
        assertEquals(ProgressCounter(600, 2_000), card.progress.usableSamples)
        assertEquals(ProgressCounter(30, 50), card.progress.dosedSamples)
        assertEquals(ProgressCounter(9, 15), card.progress.dosedOutsideMealSamples)
        // Usable is the slowest: 1 400 missing at 200 a day.
        assertEquals(now + 7 * DAY_MS, card.progress.nextStageEstimateMs)
        assertEquals(now - 3 * DAY_MS, card.firstSampleMs)
        assertEquals(now - 60_000L, card.lastSampleMs)
    }

    @Test
    fun coverage_uses_the_rule_of_each_context() {
        val contexts = listOf(
            MlContextCounts(MlSample.ContextCode.POST_HYPO, samples = 260, usableSamples = 200, usableLabelNonZero = 40),
            MlContextCounts(MlSample.ContextCode.NIGHT, samples = 260, usableSamples = 200, usableLabelNonZero = 40),
        )

        val card = MlHostSampleStats("OPENAPS_SMB", empty, empty, contexts).toHostCard(now)
        val byContext = card.coverage.associateBy { it.context }

        assertEquals(CoverageLevel.COVERED, byContext.getValue(SampleContext.POST_HYPO).level)
        assertEquals(CoverageLevel.POOR, byContext.getValue(SampleContext.NIGHT).level)
        assertEquals(200, byContext.getValue(SampleContext.NIGHT).usableSamples)
        assertEquals(CoverageLevel.ABSENT, byContext.getValue(SampleContext.OTHER).level)
        assertEquals(0, byContext.getValue(SampleContext.OTHER).usableSamples)
    }
}
