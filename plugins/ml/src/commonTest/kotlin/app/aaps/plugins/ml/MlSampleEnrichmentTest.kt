// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlHostSampleStats
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.history.BasalBlock
import app.aaps.plugins.aimilearning.history.BolusEntry
import app.aaps.plugins.aimilearning.history.CarbsEntry
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.history.ProfileEntry
import app.aaps.plugins.aimilearning.history.TherapyEventEntry
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MlSampleEnrichmentTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour

    // 2026-11-21 00:00 UTC, a Saturday.
    private val t0 = 1_795_219_200_000L

    private class FakeStore : MlSampleStore {
        val written = mutableListOf<MlSample>()
        override suspend fun insertSamples(samples: List<MlSample>): Int {
            written += samples
            return samples.size
        }

        override suspend fun countSamples(hostId: String): Int = written.count { it.hostId == hostId }

        override suspend fun hostStats(hostId: String, recentSinceMs: Long): MlHostSampleStats = throw UnsupportedOperationException("not used here")
        override suspend fun loadRegimeRows(fromMs: Long, toMs: Long): List<MlSampleRegimeRow> = throw UnsupportedOperationException("not used here")
        override suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow> =
            throw UnsupportedOperationException("not used here")
    }

    private class FakeHistory(var history: TreatmentHistory, var failWith: Exception? = null) : MlHistorySource {
        val windows = mutableListOf<HistoryWindow>()
        override suspend fun load(window: HistoryWindow): TreatmentHistory {
            windows += window
            failWith?.let { throw it }
            return history
        }
    }

    private var clock = t0

    /** A flat 1 U/h profile for 30 days, a reading every 5 min around t0, carbs 150 min before t0. */
    private fun cleanHistory(boluses: List<BolusEntry> = emptyList()) = TreatmentHistory(
        profiles = listOf(ProfileEntry(t0 - 30 * day, 0L, listOf(BasalBlock(day, 1.0)))),
        glucose = (-72..36).map { GlucoseEntry(t0 + it * 5 * minute, 100.0) },
        carbs = listOf(CarbsEntry(t0 - 150 * minute, 30.0)),
        boluses = boluses,
        therapyEvents = listOf(TherapyEventEntry(t0 - 2 * day, TherapyEventEntry.Kind.CANNULA_CHANGE)),
    )

    private fun request(timestamp: Long, bg: Double) = MlSmbRequest(
        hostId = "OPENAPS_SMB", hostBaselineVersion = 1, timestamp = timestamp, bgMgdl = bg, bgTimestamp = timestamp,
        deltaMgdl5m = 1.0, shortAvgDeltaMgdl5m = 1.0, longAvgDeltaMgdl5m = 1.0, iobU = 1.2, cobG = 0.0,
        targetBgMgdl = 100.0, sensUsedMgdlPerU = 45.0, sensitivityRatio = 1.0, profileIsfMgdlPerU = 50.0,
        profileIcGPerU = 10.0, profileBasalUPerH = 1.0, insulinEndHours = 5.0, baselineSmbU = 0.4,
        eventualBgMgdl = 160.0, predBg30Mgdl = 130.0, predCurve = MlPredCurve.IOB, maxIobU = 6.0, smbIntervalMin = 3,
    )

    private fun TestScope.capture(store: MlSampleStore, history: MlHistorySource, errors: MutableList<String> = mutableListOf()) =
        MlCapture(
            store = store,
            historySource = history,
            scope = backgroundScope,
            isEnabled = { true },
            now = { clock },
            utcOffsetAt = { 0L },
            timeZone = { TimeZone.UTC },
            logError = { errors += it },
        )

    /**
     * 22 ticks every 5 min from t0: tick 10 closes the outcome window of the first, and tick 21
     * resolves the 12th sample, which sends the batch (ticks t0 to t0 + 55 min) to the writer.
     */
    private fun TestScope.runTicks(capture: MlCapture, change: (MlSmbRequest) -> MlSmbRequest = { it }) {
        repeat(22) { i ->
            clock = t0 + i * 5 * minute
            capture.record(change(request(clock, 100.0 + i)))
            runCurrent()
        }
    }

    @Test
    fun a_clean_tick_is_written_with_every_computed_field() = runTest {
        val store = FakeStore()
        runTicks(capture(store, FakeHistory(cleanHistory())))

        val s = store.written.first { it.timestamp == t0 }
        assertEquals(1.0, s.tdd7dPerHour!!, 1e-9)
        assertEquals(1.0, s.tdd2dPerHour!!, 1e-9)
        assertEquals(1.0, s.tddDailyPerHour!!, 1e-9)
        assertEquals(1.0, s.tdd24hPerHour!!, 1e-9)
        assertEquals(150, s.lastCarbAgeMin)
        assertEquals(MlSample.ContextCode.NIGHT, s.contextCode) // 00:00 UTC
        assertEquals(0, s.exclusionFlags)
        assertEquals(0, s.regimeFlags)
        assertEquals(0.4, s.labelSmbU)
        assertEquals(1, s.inResidualCorpus)
    }

    @Test
    fun a_clean_value_row_is_written_but_kept_out_of_the_residual_corpus() = runTest {
        val store = FakeStore()
        // The same clean ticks as above, from the AIMI VALUE host (spec 7: baseline = TFLite output).
        runTicks(capture(store, FakeHistory(cleanHistory()))) {
            it.copy(hostId = "AIMI", hostBaselineVersion = 3, headMode = MlHeadMode.VALUE, maxSmbU = 1.0)
        }

        val s = store.written.first { it.timestamp == t0 }
        assertEquals(MlHeadMode.VALUE, s.headMode)
        assertEquals(0, s.exclusionFlags)
        // Not "usable" for the residual mode: the VALUE corpus filter is lot L8's job.
        assertEquals(0, s.inResidualCorpus)
    }

    @Test
    fun the_history_is_read_once_per_batch_over_the_batch_window() = runTest {
        val history = FakeHistory(cleanHistory())
        runTicks(capture(FakeStore(), history))

        assertEquals(listOf(HistoryWindow.forTicks(t0, t0 + 55 * minute)), history.windows)
        val w = history.windows.single()
        assertEquals(t0 - 8 * day - 2 * hour, w.treatmentsFromMs)
        assertEquals(t0 - 6 * hour, w.recentFromMs)
        assertEquals(t0 + 55 * minute + 45 * minute, w.toMs)
    }

    @Test
    fun a_filtered_tick_is_written_but_kept_out_of_the_corpus() = runTest {
        val store = FakeStore()
        // An SMB 2 minutes before the tick: SMB shadow (F6).
        val history = FakeHistory(cleanHistory(boluses = listOf(BolusEntry(t0 - 2 * minute, 0.3, BolusEntry.Kind.SMB))))
        runTicks(capture(store, history))

        val s = store.written.first { it.timestamp == t0 }
        assertEquals(ExclusionFlags.F6_SMB_SHADOW, s.exclusionFlags)
        assertEquals(0, s.inResidualCorpus)
    }

    @Test
    fun a_failed_history_read_loses_the_batch_and_counts_as_a_failure() = runTest {
        val store = FakeStore()
        val errors = mutableListOf<String>()
        val capture = capture(store, FakeHistory(cleanHistory(), failWith = IllegalStateException("db closed")), errors)
        runTicks(capture)

        assertTrue(store.written.isEmpty())
        assertEquals(1L, capture.writeFailures)
        assertEquals(1, errors.size)
    }

    @Test
    fun the_mode_mapping_follows_filter_f4() {
        val stopping = setOf(RM.Mode.OPEN_LOOP, RM.Mode.DISABLED_LOOP, RM.Mode.SUSPENDED_BY_PUMP, RM.Mode.SUSPENDED_BY_USER, RM.Mode.DISCONNECTED_PUMP)
        for (mode in RM.Mode.entries) assertEquals(mode in stopping, mode.stopsClosedLoop(), mode.name)
    }

    @Test
    fun only_pump_suspend_temp_basals_are_suspends() {
        assertTrue(TB.Type.PUMP_SUSPEND.isPumpSuspend())
        assertTrue(TB.Type.EMULATED_PUMP_SUSPEND.isPumpSuspend())
        assertFalse(TB.Type.NORMAL.isPumpSuspend())
        assertFalse(TB.Type.SUPERBOLUS.isPumpSuspend())
    }

    @Test
    fun therapy_events_keep_their_name_or_are_dropped() {
        for (kind in TherapyEventEntry.Kind.entries) assertEquals(kind, TE.Type.valueOf(kind.name).toKind())
        assertNull(TE.Type.NOTE.toKind())
        assertNull(TE.Type.EXERCISE.toKind())
    }

    @Test
    fun every_context_maps_to_the_stored_code_of_the_same_name() {
        for (context in SampleContext.entries) assertEquals(context.name, context.toContextCode().name)
    }
}
