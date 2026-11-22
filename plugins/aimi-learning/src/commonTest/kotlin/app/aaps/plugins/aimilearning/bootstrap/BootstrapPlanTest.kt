// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.DAY
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.MINUTE
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.TICK
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.progress.CoverageLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BootstrapPlanTest {

    @Test
    fun start_situation_of_each_host() {
        val hosts = BootstrapPlan.hostHistories(
            listOf(
                StoredApsSpan("SMB", TICK - 40 * DAY, TICK, 100),
                StoredApsSpan("AIMI", TICK - 5 * DAY, TICK, 10),
                StoredApsSpan("AMA", TICK - 300 * DAY, TICK, 10),
            )
        )
        assertEquals(StartSituation.ENOUGH_HISTORY, hosts.single { it.hostId == "OPENAPS_SMB" }.start)
        assertEquals(StartSituation.SHORT_HISTORY, hosts.single { it.hostId == "AIMI" }.start)
        assertEquals(5.0, hosts.single { it.hostId == "AIMI" }.depthDays, 1e-9)
    }

    @Test
    fun no_run_of_a_host_is_a_start_from_zero() {
        val hosts = BootstrapPlan.hostHistories(listOf(StoredApsSpan("AUTO_ISF", TICK - 60 * DAY, TICK, 10)))
        assertTrue(hosts.all { it.start == StartSituation.START_FROM_ZERO })
        assertNull(BootstrapPlan.window(hosts, TICK))
    }

    @Test
    fun depth_is_capped_at_186_days() {
        val host = BootstrapPlan.hostHistories(listOf(StoredApsSpan("SMB", TICK - 400 * DAY, TICK, 1))).first()
        assertEquals(186.0, host.depthDays)
    }

    @Test
    fun window_is_at_most_90_days_and_ends_45_min_ago_in_day_batches() {
        val hosts = BootstrapPlan.hostHistories(listOf(StoredApsSpan("SMB", TICK - 100 * DAY, TICK, 1)))
        val window = BootstrapPlan.window(hosts, TICK)!!
        assertEquals(TICK - 45 * MINUTE, window.endMs)
        assertEquals(window.endMs - 90 * DAY, window.startMs)
        assertEquals(90, window.batches.size)
        assertEquals(window.startMs, window.batches.first().fromMs)
        assertEquals(window.endMs, window.batches.last().toMs)
    }

    @Test
    fun duplicate_runs_keep_the_smallest_id() {
        val a = BootstrapFixtures.run(id = 7L)
        val b = BootstrapFixtures.run(id = 3L)
        val c = BootstrapFixtures.run(id = 9L, timestamp = TICK + 5 * MINUTE)
        val (kept, dropped) = BootstrapPlan.deduplicate(listOf(a, c, b))
        assertEquals(listOf(3L, 9L), kept.map { it.id })
        assertEquals(1, dropped)
    }

    @Test
    fun recalculated_deltas_need_a_reference_reading() {
        val old = listOf(GlucoseEntry(TICK - 10 * MINUTE, 100.0))
        assertEquals(Deltas(null, null, null), RecalcDeltas.compute(old, TICK))
    }

    @Test
    fun local_time_uses_the_stored_offset() {
        // 23:30 UTC on Friday 2026-11-20 is Saturday 00:30 at UTC+1.
        val friday = TICK - 12 * 60 * MINUTE - 30 * MINUTE
        val local = RunLocalTime.of(friday, 60 * MINUTE)
        assertEquals(0, local.hour)
        assertTrue(local.isWeekend)
        assertFalse(RunLocalTime.of(friday, 0L).isWeekend)
    }

    @Test
    fun tally_counts_filters_labels_and_coverage() {
        val tick = (SmbRunReader.read(BootstrapFixtures.run(), BootstrapFixtures.history()) as ReadResult.Rebuilt).tick
        val tally = HostTally("OPENAPS_SMB")
        tally.add(tick, 0.3, SampleContext.OTHER, 0, 0, inCorpus = true)
        tally.add(tick.copy(predBg30Mgdl = null), 0.0, SampleContext.OTHER, ExclusionFlags.F2_NO_OUTCOME or ExclusionFlags.F6_SMB_SHADOW, 0, inCorpus = false)
        tally.reject(RejectReason.NO_BG)
        tally.reject(RejectReason.NO_EXACT_HOST_BASELINE)
        val history = BootstrapPlan.hostHistories(emptyList()).first { it.hostId == "OPENAPS_SMB" }
        val report = tally.report(history)
        assertEquals(2, report.rowsBuilt)
        assertEquals(1, report.rowsRejectedNoBg)
        assertEquals(1, report.rowsRejectedNoHostBaseline)
        assertEquals(1, report.residualCorpusRows)
        assertEquals(1, report.excludedAnyFilter)
        assertEquals(1, report.excludedByFilter[ExclusionFilter.F2_NO_OUTCOME])
        assertEquals(1, report.excludedByFilter[ExclusionFilter.F6_SMB_SHADOW])
        assertEquals(0, report.excludedByFilter[ExclusionFilter.F1_CGM_GAP])
        assertEquals(1, report.rowsWithoutPredBg30)
        assertEquals(1, report.labelZeroCount)
        assertEquals(1, report.labelNonZeroCount)
        val other = report.coverage.single { it.context == SampleContext.OTHER }
        assertEquals(2, other.rows)
        assertEquals(1, other.corpusRows)
        assertEquals(1, other.corpusLabelNonZero)
        assertEquals(CoverageLevel.ABSENT, other.level)
        assertEquals(SampleContext.entries.size, report.coverage.size)
        assertTrue(report.insufficientDepth)
    }
}
