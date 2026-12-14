// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlMealSignal
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.history.BasalBlock
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.history.ProfileEntry
import app.aaps.plugins.aimilearning.history.PumpDailyTotal
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.label.ResidualLabel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MlCaptureTest {

    private val minute = 60_000L
    private val day = 24 * 60 * minute

    // 2026-11-21 00:00 UTC, a Saturday.
    private val t0 = 1_795_219_200_000L

    private class RecordingHistory(val glucose: List<GlucoseEntry> = emptyList()) : MlHistorySource {
        val windows = mutableListOf<HistoryWindow>()
        override suspend fun load(window: HistoryWindow): TreatmentHistory {
            windows += window
            return TreatmentHistory(glucose = glucose)
        }
    }

    private var clock = t0

    private fun TestScope.capture(
        store: MlSampleStore,
        enabled: () -> Boolean = { true },
        errors: MutableList<String> = mutableListOf(),
        history: MlHistorySource = RecordingHistory(),
    ) = MlCapture(
        store = store,
        historySource = history,
        scope = backgroundScope,
        isEnabled = enabled,
        now = { clock },
        utcOffsetAt = { 0L },
        timeZone = { TimeZone.UTC },
        logError = { errors += it },
    )

    private fun request(
        timestamp: Long,
        bg: Double,
        host: String = "OPENAPS_SMB",
        baseline: Double = 0.4,
        bgTimestamp: Long = timestamp,
        headMode: MlHeadMode = MlHeadMode.RESIDUAL,
    ) = MlSmbRequest(
        hostId = host, hostBaselineVersion = 1, timestamp = timestamp, bgMgdl = bg, bgTimestamp = bgTimestamp,
        deltaMgdl5m = 2.0, shortAvgDeltaMgdl5m = 1.5, longAvgDeltaMgdl5m = Double.NaN, iobU = 1.2, cobG = 0.0,
        targetBgMgdl = 100.0, sensUsedMgdlPerU = 45.0, sensitivityRatio = 1.0, profileIsfMgdlPerU = 50.0,
        profileIcGPerU = 10.0, profileBasalUPerH = 0.8, insulinEndHours = 5.0, baselineSmbU = baseline,
        eventualBgMgdl = 160.0, predBg30Mgdl = 130.0, predCurve = MlPredCurve.IOB, maxIobU = 6.0, smbIntervalMin = 3,
        headMode = headMode,
    )

    /** A pending row as an earlier process left it: the tick is stored, its result is not. */
    private fun pendingRow(timestamp: Long, delivered: Double? = 0.3) = MlSample(
        timestamp = timestamp, utcOffset = 0L, hostId = "OPENAPS_SMB", provenance = MlSample.Provenance.NATIVE,
        phase = MlSample.Phase.BASELINE, decisionOrigin = MlSample.DecisionOrigin.BASELINE, createdAtMs = timestamp,
        resolvedAtMs = null, bgMgdl = 120.0, hourOfDay = 0, isWeekend = 1, predBg30Mgdl = 130.0, baselineSmbU = 0.4,
        baselineFormulaVersion = 1, labelSmbU = 0.4, labelKind = MlSample.LabelKind.PRE_CAP, deliveredSmbU = delivered,
    )

    /** Lets the writer run: it waits [MlCapture.INSERT_GROUP_MS] after a tick before it writes. */
    private fun TestScope.settle() {
        advanceTimeBy(MlCapture.INSERT_GROUP_MS)
        runCurrent()
    }

    /**
     * Ticks number [from] to [until] (excluded), one every 5 minutes from [t0], BG 100 + i.
     * Tick i closes the outcome window of tick i - 10, so after tick n the ticks 0 to n - 10 are resolved.
     */
    private fun TestScope.runTicks(capture: MlCapture, from: Int = 0, until: Int, host: String = "OPENAPS_SMB") {
        for (i in from until until) {
            clock = t0 + i * 5 * minute
            capture.record(request(clock, 100.0 + i, host))
            capture.recordFinal(host, clock, if (i == 0) 0.3 else 0.0)
            settle() // let the writer run, as it would between two real ticks
        }
    }

    @Test
    fun a_tick_is_written_as_a_pending_row_within_seconds() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)

        capture.record(request(t0, 100.0))
        capture.recordFinal("OPENAPS_SMB", t0, 0.3)
        runCurrent()
        assertTrue(store.all.isEmpty()) // the writer waits a few seconds to group the writes

        settle()
        val row = store.pending.single()
        assertEquals(t0, row.timestamp)
        assertNull(row.resolvedAtMs)
        assertEquals(0.3, row.deliveredSmbU) // reported right after the tick: written with the row
        assertNull(row.outcomeBg30Mgdl)
        assertEquals(0.4, row.labelSmbU)
        assertEquals(0, row.inResidualCorpus)
        assertTrue(store.written.isEmpty())
        assertEquals(t0, capture.health().lastWriteOkMs)
    }

    @Test
    fun a_final_smb_reported_after_the_insert_comes_with_the_completion() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)

        clock = t0
        capture.record(request(clock, 100.0))
        settle()
        capture.recordFinal("OPENAPS_SMB", t0, 0.2)
        assertNull(store.pending.single().deliveredSmbU)

        clock = t0 + 50 * minute
        capture.record(request(clock, 110.0))
        clock = t0 + 110 * minute // the tick at t0 waited 60 min: its completion goes
        capture.record(request(clock, 120.0))
        settle()

        assertEquals(0.2, store.written.single { it.timestamp == t0 }.deliveredSmbU)
    }

    @Test
    fun a_tick_waits_for_its_outcome_window() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)

        runTicks(capture, until = 10) // last tick at +45 min: the first tick is not closed yet
        assertEquals(10, capture.pendingCount("OPENAPS_SMB"))
        assertEquals(10, store.pending.size)
        assertEquals(0, capture.samplesInMemory())

        runTicks(capture, from = 10, until = 11) // +50 min closes the first tick, it is held
        assertEquals(1, capture.samplesInMemory())
        assertEquals(0, store.completeCalls)
    }

    @Test
    fun resolved_rows_are_completed_as_one_batch_of_twelve() = runTest {
        val store = FakeSampleTable()
        val history = RecordingHistory()
        val capture = capture(store, history = history)

        runTicks(capture, until = 21) // ticks 0 to 10 are resolved: 11 held
        assertEquals(11, capture.samplesInMemory())
        assertEquals(0, store.completeCalls)

        runTicks(capture, from = 21, until = 22) // the 12th resolved tick sends the batch
        assertEquals(1, store.completeCalls)
        assertEquals((0 until 12).map { t0 + it * 5 * minute }, store.written.map { it.timestamp })
        assertEquals(10, store.pending.size)
        assertEquals(0, capture.samplesInMemory())

        val first = store.written.first()
        assertEquals(106.0, first.outcomeBg30Mgdl) // reading at +30 min
        assertEquals(t0 + 30 * minute, first.outcomeTimestampMs)
        assertEquals(0.3, first.deliveredSmbU)
        assertEquals(t0 + 105 * minute, first.resolvedAtMs)

        // The history is read once for the whole batch, over the window of all its ticks.
        assertEquals(listOf(HistoryWindow.forTicks(t0, t0 + 55 * minute)), history.windows)
    }

    @Test
    fun a_row_is_completed_only_once() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)
        runTicks(capture, until = 22) // ticks 0 to 11 completed
        val firstId = store.idOf(t0)
        val resolvedAt = store.written.first().resolvedAtMs

        // Much later, a scan runs and a new process starts: neither asks again for a completed row.
        runTicks(capture, from = 22, until = 40)
        assertEquals(store.completionRequests.distinct(), store.completionRequests)
        capture(store)
        settle()

        assertEquals(1, store.completionRequests.count { it == firstId })
        assertEquals(store.completionRequests.distinct(), store.completionRequests)
        assertEquals(resolvedAt, store.written.first { it.timestamp == t0 }.resolvedAtMs)
    }

    @Test
    fun after_a_restart_a_new_capture_completes_old_pending_rows_from_the_stored_glucose() = runTest {
        val store = FakeSampleTable()
        store.put(pendingRow(t0, delivered = 0.3))
        val glucose = listOf(
            GlucoseEntry(t0 + 25 * minute, 150.0),
            GlucoseEntry(t0 + 30 * minute, 140.0),
            GlucoseEntry(t0 + 50 * minute, 120.0), // outside the outcome window
        )
        val history = RecordingHistory(glucose)
        clock = t0 + 2 * 60 * minute

        capture(store, history = history)
        runCurrent() // the scan at start

        val row = store.written.single()
        assertEquals(140.0, row.outcomeBg30Mgdl) // same rule as the live path: closest to +30 min
        assertEquals(t0 + 30 * minute, row.outcomeTimestampMs)
        assertEquals(0.3, row.deliveredSmbU) // kept from the pending row
        assertEquals(clock, row.resolvedAtMs)
        assertEquals(listOf(HistoryWindow.forTicks(t0, t0)), history.windows)
    }

    @Test
    fun a_pending_row_without_glucose_is_resolved_with_an_unknown_outcome() = runTest {
        val store = FakeSampleTable()
        store.put(pendingRow(t0))
        clock = t0 + 2 * 60 * minute

        capture(store)
        runCurrent()

        val row = store.written.single()
        assertNull(row.outcomeBg30Mgdl)
        assertTrue(row.exclusionFlags and ExclusionFlags.F2_NO_OUTCOME != 0)
        assertEquals(0, row.inResidualCorpus)
    }

    @Test
    fun a_pending_row_older_than_two_days_is_resolved_unknown_without_a_history_read() = runTest {
        val store = FakeSampleTable()
        store.put(pendingRow(t0, delivered = 0.3))
        val history = RecordingHistory()
        clock = t0 + 3 * day

        capture(store, history = history)
        runCurrent()

        val row = store.written.single()
        assertNull(row.outcomeBg30Mgdl)
        assertEquals(ExclusionFlags.F2_NO_OUTCOME, row.exclusionFlags)
        assertEquals(0, row.inResidualCorpus)
        assertEquals(0.3, row.deliveredSmbU)
        assertTrue(history.windows.isEmpty())
    }

    @Test
    fun a_young_pending_row_counts_as_unwritten_and_is_completed_after_its_window() = runTest {
        val store = FakeSampleTable()
        val young = t0 - 10 * minute
        store.put(pendingRow(young))
        val capture = capture(store)
        runCurrent() // the scan at start leaves it: its window is still open

        assertEquals(1, store.pending.size)
        assertEquals(young, capture.oldestUnwrittenTickMs("OPENAPS_SMB"))

        clock = young + 47 * minute // the window closed: the next wake of the writer scans
        capture.record(request(clock, 120.0))
        settle()

        assertEquals(listOf(young), store.written.map { it.timestamp })
    }

    @Test
    fun the_table_is_scanned_every_hour_also_without_ticks() = runTest {
        val store = FakeSampleTable()
        capture(store)
        runCurrent() // the scan at start: the table is empty
        assertEquals(1, store.pendingReads)
        // A pending row appears, for example left by a process that died. No tick comes.
        store.put(pendingRow(t0 - 50 * minute))

        clock = t0 + MlCapture.SCAN_EVERY_MS - minute
        advanceTimeBy(MlCapture.SCAN_EVERY_MS - minute)
        runCurrent()
        assertEquals(1, store.pendingReads)
        assertEquals(1, store.pending.size)

        clock = t0 + MlCapture.SCAN_EVERY_MS
        advanceTimeBy(minute)
        runCurrent()
        assertEquals(2, store.pendingReads)
        assertEquals(t0 - 50 * minute, store.written.single().timestamp)

        // The next hour without ticks gives exactly one more scan.
        clock = t0 + 2 * MlCapture.SCAN_EVERY_MS
        advanceTimeBy(MlCapture.SCAN_EVERY_MS)
        runCurrent()
        assertEquals(3, store.pendingReads)
    }

    @Test
    fun the_oldest_tick_not_yet_final_is_known() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)
        assertNull(capture.oldestUnwrittenTickMs("OPENAPS_SMB"))

        runTicks(capture, until = 5) // pending rows, waiting for their outcome
        assertEquals(t0, capture.oldestUnwrittenTickMs("OPENAPS_SMB"))
        assertNull(capture.oldestUnwrittenTickMs("AIMI"))

        runTicks(capture, from = 5, until = 21) // ticks 0 to 10 held, 11 to 20 waiting
        assertEquals(t0, capture.oldestUnwrittenTickMs("OPENAPS_SMB"))

        runTicks(capture, from = 21, until = 22) // ticks 0 to 11 completed, 12 to 21 waiting
        assertEquals(12, store.written.size)
        assertEquals(t0 + 12 * 5 * minute, capture.oldestUnwrittenTickMs("OPENAPS_SMB"))
    }

    @Test
    fun a_blocked_writer_keeps_every_tick_unwritten() = runTest {
        val store = FakeSampleTable().apply { blockWrites = true }
        val capture = capture(store)

        runTicks(capture, until = 22) // the first insert never ends

        assertEquals(1, store.pendingInsertCalls)
        assertEquals(12, capture.samplesInMemory())
        assertEquals(t0, capture.oldestUnwrittenTickMs("OPENAPS_SMB"))
    }

    @Test
    fun the_oldest_sample_waiting_sixty_minutes_sends_a_small_batch() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)

        clock = t0
        capture.record(request(clock, 100.0))
        clock = t0 + 50 * minute // closes the tick at t0: it is held from now
        capture.record(request(clock, 110.0))
        settle()
        assertEquals(1, capture.samplesInMemory())

        clock = t0 + 109 * minute // held 59 min: still waits (the tick at +50 min is resolved too)
        capture.record(request(clock, 120.0))
        settle()
        assertEquals(0, store.completeCalls)
        assertEquals(2, capture.samplesInMemory())

        clock = t0 + 110 * minute // held 60 min: the batch goes
        capture.record(request(clock, 121.0))
        settle()
        assertEquals(1, store.completeCalls)
        assertEquals(listOf(t0, t0 + 50 * minute), store.written.map { it.timestamp })
    }

    @Test
    fun the_outcome_uses_the_time_of_the_reading_not_of_the_run() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)

        clock = t0
        capture.record(request(clock, 100.0))
        clock = t0 + 20 * minute
        capture.record(request(clock, 140.0))
        // A run at +27 min reuses the reading of +20 min. If it were offered at +27 min, it would
        // be closer to +30 min and win, with the wrong time.
        clock = t0 + 27 * minute
        capture.record(request(clock, 140.0, bgTimestamp = t0 + 20 * minute))
        clock = t0 + 50 * minute // outside the outcome window of t0, closes it
        capture.record(request(clock, 160.0))
        clock = t0 + 110 * minute // the oldest held sample waited 60 min: the batch goes
        capture.record(request(clock, 170.0))
        settle()

        val sample = store.written.first { it.timestamp == t0 }
        assertEquals(140.0, sample.outcomeBg30Mgdl)
        assertEquals(t0 + 20 * minute, sample.outcomeTimestampMs)
    }

    @Test
    fun at_most_256_samples_wait_in_memory_and_a_tick_without_a_row_is_counted_as_lost() = runTest {
        // The writer never finishes its first insert (tick 0): every resolved tick stays in memory,
        // and no tick gets a row.
        val store = FakeSampleTable().apply { blockWrites = true }
        val capture = capture(store)

        runTicks(capture, until = 300) // ticks 0 to 289 are resolved: 290 samples, 34 dropped
        assertEquals(MlCapture.MAX_SAMPLES_IN_MEMORY, capture.samplesInMemory())
        // Ticks 1 to 43 were cut from the insert queue (at most 256 wait). The drops take tick 0 and
        // then ticks 12 to 44, which still waited for their insert. Ticks 12 to 43 were cut after
        // that: they can never be saved, so they are lost. Ticks 0 and 44 still wait for their
        // insert and are counted when it ends. None had a row, so none counts as dropped.
        val health = capture.health()
        assertEquals(0L, health.droppedFromMemory)
        assertEquals(32L, health.lostFromMemory)
    }

    @Test
    fun memory_first_drops_the_ticks_that_have_a_row() = runTest {
        // The first completion never ends: from then on the writer neither inserts nor completes.
        val store = FakeSampleTable().apply { blockCompletions = true }
        val capture = capture(store)
        runTicks(capture, until = 12)
        store.failNextWrites = 1 // the insert of tick 12 fails: it has no row
        // Tick 21 sends ticks 0 to 11 to the writer, which then waits for ever. Ticks 13 to 21 have
        // a row, ticks 22 and later wait for their insert. From tick 278 on, more than 256
        // resolved ticks wait in memory.
        runTicks(capture, from = 12, until = 287)

        // Ticks 13 to 21 went first, although tick 12 is older: their rows wait for a scan.
        assertEquals(MlCapture.MAX_SAMPLES_IN_MEMORY, capture.samplesInMemory())
        assertEquals(9L, capture.health().droppedFromMemory)
        assertEquals(0L, capture.health().lostFromMemory)
        assertEquals(((0..11) + (13..21)).map { t0 + it * 5 * minute }, store.pending.map { it.timestamp })

        // Then memory drops ticks that still wait for their insert (32 at tick 287, 33 at tick 288).
        // Tick 32 is also cut from the insert queue at tick 288: it can never be saved.
        runTicks(capture, from = 287, until = 289)
        assertEquals(9L, capture.health().droppedFromMemory)
        assertEquals(1L, capture.health().lostFromMemory)
    }

    @Test
    fun a_tick_whose_insert_failed_is_written_whole_once_resolved() = runTest {
        val store = FakeSampleTable().apply { failNextWrites = 1 }
        val capture = capture(store)

        runTicks(capture, until = 22) // the insert of tick 0 fails, the others work

        assertEquals(1L, capture.health().failuresSinceStart)
        assertEquals(1, store.wholeInsertCalls)
        val row = store.written.single { it.timestamp == t0 }
        assertEquals(0.3, row.deliveredSmbU)
        assertEquals(106.0, row.outcomeBg30Mgdl)
        assertEquals(12, store.written.size)
    }

    @Test
    fun the_sample_carries_the_request_and_the_pre_cap_label() = runTest {
        val store = FakeSampleTable()
        runTicks(capture(store), until = 22)

        val s = store.written.first()
        assertEquals(t0, s.timestamp)
        assertEquals("OPENAPS_SMB", s.hostId)
        assertEquals(MlSample.Provenance.NATIVE, s.provenance)
        assertEquals(MlSample.Phase.BASELINE, s.phase)
        assertEquals(MlSample.LabelKind.PRE_CAP, s.labelKind)
        assertEquals(0.4, s.labelSmbU)
        assertEquals(0.4, s.baselineSmbU)
        assertEquals(0.05, s.adjustmentCapU!!, 1e-12)
        assertEquals(1, s.baselineFormulaVersion)
        assertEquals(130.0, s.predBg30Mgdl)
        assertEquals(MlPredCurve.IOB, s.predCurve)
        assertEquals(45.0, s.sensUsedMgdlPerU)
        assertNull(s.longAvgDeltaMgdl5m) // NaN is stored as unknown, never as a number
        assertEquals(0, s.hourOfDay)
        assertEquals(1, s.isWeekend)
        // Empty history: no profile, so no TDD and filter F5; unknown long delta, so filter F1.
        assertEquals(0, s.inResidualCorpus)
        assertNull(s.tdd7dPerHour)
    }

    @Test
    fun the_aimi_reference_is_the_label_of_the_aimi_row() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)

        capture.record(request(t0, 100.0, host = "AIMI"))
        capture.recordReference("AIMI", t0 - 1, 9.9) // another tick: ignored
        capture.recordReference("AIMI", t0, 0.7)
        settle()
        assertEquals(0.7, store.pending.single().labelSmbU)
        assertEquals(MlSample.LabelKind.PRE_CAP, store.pending.single().labelKind)

        // Without a reported reference the label stays the baseline.
        clock = t0 + 5 * minute
        capture.record(request(clock, 101.0, host = "AIMI"))
        settle()
        assertEquals(0.4, store.pending.single { it.timestamp == clock }.labelSmbU)
    }

    @Test
    fun the_reference_of_another_host_is_not_used_as_label() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)
        capture.record(request(t0, 100.0))
        capture.recordReference("OPENAPS_SMB", t0, 0.7)
        settle()
        assertEquals(0.4, store.pending.single().labelSmbU)
    }

    @Test
    fun nothing_is_recorded_when_the_plugin_is_off() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store, enabled = { false })
        runTicks(capture, until = 40)
        assertEquals(0, store.pendingInsertCalls)
        assertEquals(0, capture.pendingCount("OPENAPS_SMB"))
    }

    @Test
    fun an_unknown_host_is_not_recorded() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)
        runTicks(capture, until = 40, host = "OPENAPS_AUTOISF")
        assertEquals(0, store.pendingInsertCalls)
        assertEquals(0, capture.pendingCount("OPENAPS_AUTOISF"))
    }

    @Test
    fun hosts_are_kept_apart() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)
        // From tick 10 on, each tick resolves one sample per host: 12 after tick 15. The two hosts
        // tick one second apart: the table is unique on (timestamp, provenance).
        repeat(16) { i ->
            clock = t0 + i * 5 * minute
            capture.record(request(clock, 100.0 + i, host = "AIMI"))
            capture.record(request(clock + 1_000L, 200.0 + i, host = "OPENAPS_SMB"))
        }
        settle()

        assertEquals(12, store.written.size)
        assertEquals(106.0, store.written.single { it.hostId == "AIMI" && it.timestamp == t0 }.outcomeBg30Mgdl)
        assertEquals(206.0, store.written.single { it.hostId == "OPENAPS_SMB" && it.timestamp == t0 + 1_000L }.outcomeBg30Mgdl)
    }

    @Test
    fun three_failed_writes_in_a_row_pause_the_capture() = runTest {
        val store = FakeSampleTable().apply { failWith = IllegalStateException("disk full") }
        val errors = mutableListOf<String>()
        val capture = capture(store, errors = errors)

        // The inserts of ticks 0, 1 and 2 fail: three failed writes in a row.
        runTicks(capture, until = 46)
        assertEquals(3, store.pendingInsertCalls)
        assertTrue(errors.all { it.startsWith("AIMI_ML sample insert failed") })
        val health = capture.health()
        assertEquals(t0 + 10 * minute + MlCapture.SUSPEND_MS, health.pausedUntilMs)
        assertEquals(3L, health.failuresSinceStart)
        assertNull(health.lastWriteOkMs)

        // Paused: further ticks are not even buffered.
        store.failWith = null
        val pendingBefore = capture.pendingCount("OPENAPS_SMB")
        clock += 5 * minute
        capture.record(request(clock, 120.0))
        settle()
        assertEquals(pendingBefore, capture.pendingCount("OPENAPS_SMB"))
        assertEquals(3, store.pendingInsertCalls)
    }

    @Test
    fun a_failure_shows_in_the_health_until_a_write_works() = runTest {
        val store = FakeSampleTable().apply { failNextWrites = 1 }
        val capture = capture(store)

        runTicks(capture, until = 1)
        assertEquals(1, capture.health().consecutiveFailures)
        assertNull(capture.health().pausedUntilMs)

        runTicks(capture, from = 1, until = 2)
        assertEquals(0, capture.health().consecutiveFailures)
        assertEquals(t0 + 5 * minute, capture.health().lastWriteOkMs)
        assertEquals(1L, capture.health().failuresSinceStart)
    }

    // --- spec 7: one sample per tick, steps and meal signal -------------------------------------------

    /** Records [first] at [t0], then two plain ticks that close it and send it to the store. */
    private fun TestScope.writeOne(capture: MlCapture, first: MlSmbRequest) {
        clock = t0
        capture.record(first)
        // The later ticks use the same host: each host has its own buffer.
        clock = t0 + 50 * minute
        capture.record(request(clock, 110.0, host = first.hostId))
        clock = t0 + 110 * minute
        capture.record(request(clock, 120.0, host = first.hostId))
        settle()
    }

    private fun TestScope.storedFirst(first: MlSmbRequest): MlSample {
        val store = FakeSampleTable()
        writeOne(capture(store), first)
        return store.written.single { it.timestamp == t0 }
    }

    @Test
    fun a_tick_recorded_twice_gives_one_sample_and_the_first_call_wins() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)

        clock = t0
        assertTrue(capture.record(request(t0, 100.0, host = "AIMI").copy(headMode = MlHeadMode.VALUE)))
        // Same host, same tick: for example adjust and predictValue on one AIMI tick.
        assertFalse(capture.record(request(t0, 100.0, host = "AIMI", baseline = 0.9)))
        assertEquals(1, capture.pendingCount("AIMI"))
        // Another host on the same tick is a different sample.
        assertTrue(capture.record(request(t0, 100.0, host = "OPENAPS_SMB")))
        assertEquals(1, capture.pendingCount("OPENAPS_SMB"))

        clock = t0 + 50 * minute
        capture.record(request(clock, 110.0, host = "AIMI"))
        clock = t0 + 110 * minute
        capture.record(request(clock, 120.0, host = "AIMI"))
        settle()

        val sample = store.written.single { it.hostId == "AIMI" && it.timestamp == t0 }
        assertEquals(MlHeadMode.VALUE, sample.headMode)
        assertEquals(0.4, sample.baselineSmbU)
    }

    @Test
    fun a_live_aimi_row_has_its_max_smb_and_gets_a_value_label() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)

        // An AIMI VALUE tick with the cap of the tick (maxSMB 1.0 U), 0.3 U delivered.
        clock = t0
        capture.record(request(t0, 120.0, host = "AIMI").copy(hostBaselineVersion = 3, headMode = MlHeadMode.VALUE, maxSmbU = 1.0))
        capture.recordFinal("AIMI", t0, 0.3)
        // The reading at +30 min is the outcome, the next ticks close the window and send the batch.
        clock = t0 + 30 * minute
        capture.record(request(clock, 140.0, host = "AIMI"))
        clock = t0 + 50 * minute
        capture.record(request(clock, 150.0, host = "AIMI"))
        clock = t0 + 110 * minute
        capture.record(request(clock, 160.0, host = "AIMI"))
        settle()

        val s = store.written.single { it.hostId == "AIMI" && it.timestamp == t0 }
        assertEquals(1.0, s.maxSmbU)
        assertEquals(0.3, s.deliveredSmbU)
        assertEquals(140.0, s.outcomeBg30Mgdl)
        // The AIMI label of spec 7 D7-18: (140 - 130) / 45, signed, from the stored raw fields only.
        val label = ResidualLabel.compute(s.outcomeBg30Mgdl, s.predBg30Mgdl, s.sensUsedMgdlPerU)
        assertNotNull(label)
        assertEquals(10.0 / 45.0, label, 1e-9)
    }

    @Test
    fun a_request_without_spec_7_data_is_stored_as_unknown() = runTest {
        val s = storedFirst(request(t0, 100.0))

        assertEquals(MlHeadMode.RESIDUAL, s.headMode)
        assertNull(s.maxSmbU)
        assertNull(s.pluginValueU)
        assertEquals(0, s.stepsAvailable)
        assertNull(s.steps5m)
        assertNull(s.mealSignalKind)
        assertNull(s.mealSignalTag)
        assertNull(s.mealSignalAgeMin)
    }

    @Test
    fun measured_steps_are_kept_and_a_real_zero_stays_zero() = runTest {
        val s = storedFirst(
            request(t0, 100.0).copy(
                steps5m = 0, steps10m = 12, steps15m = 30, steps30m = 80, steps60m = 400, steps180m = 900, stepsAvailable = true,
            )
        )

        assertEquals(1, s.stepsAvailable)
        assertEquals(0, s.steps5m)
        assertEquals(12, s.steps10m)
        assertEquals(30, s.steps15m)
        assertEquals(80, s.steps30m)
        assertEquals(400, s.steps60m)
        assertEquals(900, s.steps180m)
    }

    @Test
    fun six_measured_zeros_at_night_are_available() = runTest {
        val s = storedFirst(
            request(t0, 100.0).copy(
                steps5m = 0, steps10m = 0, steps15m = 0, steps30m = 0, steps60m = 0, steps180m = 0, stepsAvailable = true,
            )
        )

        assertEquals(1, s.stepsAvailable)
        assertEquals(0, s.steps5m)
        assertEquals(0, s.steps180m)
    }

    @Test
    fun a_partial_answer_is_not_available_and_no_window_is_kept() = runTest {
        val partial = storedFirst(
            request(t0, 100.0).copy(
                steps5m = 0, steps10m = 12, steps15m = 30, steps30m = 80, steps60m = 400, steps180m = null, stepsAvailable = true,
            )
        )
        assertEquals(0, partial.stepsAvailable)
        assertNull(partial.steps5m)
        assertNull(partial.steps10m)
        assertNull(partial.steps15m)
        assertNull(partial.steps30m)
        assertNull(partial.steps60m)
        assertNull(partial.steps180m)

        // A negative count is unknown, so the answer is partial too.
        val negative = storedFirst(
            request(t0, 100.0).copy(
                steps5m = 0, steps10m = 12, steps15m = 30, steps30m = 80, steps60m = 400, steps180m = -1, stepsAvailable = true,
            )
        )
        assertEquals(0, negative.stepsAvailable)
        assertNull(negative.steps5m)
        assertNull(negative.steps180m)
    }

    @Test
    fun steps_without_a_source_are_dropped() = runTest {
        val s = storedFirst(request(t0, 100.0).copy(steps5m = 0, steps30m = 0, stepsAvailable = false))

        assertEquals(0, s.stepsAvailable)
        assertNull(s.steps5m)
        assertNull(s.steps30m)
    }

    @Test
    fun a_source_with_no_value_is_not_available() = runTest {
        assertEquals(0, storedFirst(request(t0, 100.0).copy(stepsAvailable = true)).stepsAvailable)
    }

    @Test
    fun a_meal_mode_signal_is_stored_with_its_tag_and_age() = runTest {
        val s = storedFirst(request(t0, 100.0, host = "AIMI").copy(mealSignal = MlMealSignal.MEAL_MODE, mealSignalTag = "lunch", mealSignalAgeMin = 25))

        assertEquals(MlMealSignal.MEAL_MODE, s.mealSignalKind)
        assertEquals("lunch", s.mealSignalTag)
        assertEquals(25, s.mealSignalAgeMin)
    }

    @Test
    fun a_tag_is_kept_only_for_a_meal_mode() = runTest {
        val s = storedFirst(request(t0, 100.0).copy(mealSignal = MlMealSignal.CARBS, mealSignalTag = "lunch", mealSignalAgeMin = 10))

        assertEquals(MlMealSignal.CARBS, s.mealSignalKind)
        assertNull(s.mealSignalTag)
    }

    @Test
    fun a_signal_of_120_minutes_or_more_is_stored_as_no_signal() = runTest {
        val s = storedFirst(request(t0, 100.0).copy(mealSignal = MlMealSignal.CARBS, mealSignalAgeMin = 150))

        assertNull(s.mealSignalKind)
        assertEquals(120, s.mealSignalAgeMin)
    }

    @Test
    fun an_unknown_age_makes_the_signal_unknown() = runTest {
        val noAge = storedFirst(request(t0, 100.0).copy(mealSignal = MlMealSignal.CARBS, mealSignalAgeMin = null))
        assertNull(noAge.mealSignalKind)
        assertNull(noAge.mealSignalAgeMin)
    }

    @Test
    fun a_negative_age_makes_the_signal_unknown() = runTest {
        val negative = storedFirst(request(t0, 100.0).copy(mealSignal = MlMealSignal.CARBS, mealSignalAgeMin = -5))
        assertNull(negative.mealSignalKind)
        assertNull(negative.mealSignalAgeMin)
    }

    @Test
    fun the_capture_never_throws_to_the_host() = runTest {
        val errors = mutableListOf<String>()
        val capture = capture(FakeSampleTable(), enabled = { error("broken settings") }, errors = errors)

        capture.record(request(t0, 100.0))
        capture.recordFinal("OPENAPS_SMB", t0, 0.0)

        assertEquals(2, errors.size)
    }

    @Test
    fun the_tick_decision_goes_into_the_sample() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)
        val active = MlTickDecision(
            phase = MlSample.Phase.ACTIVE,
            decisionOrigin = MlSample.DecisionOrigin.ML,
            pluginValueU = 0.6,
            predictedActiveU = 0.6,
            activeModelId = "m2",
            predictedShadowU = 0.2,
            shadowModelId = "s3",
        )

        clock = t0
        capture.record(request(clock, 100.0, host = "AIMI", headMode = MlHeadMode.VALUE), active)
        clock = t0 + 50 * minute
        capture.record(request(clock, 110.0, host = "AIMI"))
        clock = t0 + 110 * minute // the tick at t0 waited 60 minutes: the batch goes
        capture.record(request(clock, 121.0, host = "AIMI"))
        settle()

        val influenced = store.written.first { it.timestamp == t0 }
        assertEquals(MlSample.Phase.ACTIVE, influenced.phase)
        assertEquals(MlSample.DecisionOrigin.ML, influenced.decisionOrigin)
        assertEquals("m2", influenced.activeModelId)
        assertEquals(0.6, influenced.predictedActiveU)
        assertEquals(0.6, influenced.pluginValueU)
        assertEquals(0.6, influenced.labelSmbU) // the model value replaced the baseline
        assertEquals("s3", influenced.shadowModelId)
        assertEquals(0.2, influenced.predictedShadowU)

        val plain = store.written.first { it.timestamp == t0 + 50 * minute }
        assertEquals(MlSample.Phase.BASELINE, plain.phase)
        assertEquals(MlSample.DecisionOrigin.BASELINE, plain.decisionOrigin)
        assertNull(plain.activeModelId)
        assertNull(plain.pluginValueU)
        assertEquals(0.4, plain.labelSmbU)
    }

    @Test
    fun a_residual_adjustment_is_added_to_the_host_smb_in_the_label() = runTest {
        val store = FakeSampleTable()
        val capture = capture(store)
        val adjusted = MlTickDecision(
            phase = MlSample.Phase.ACTIVE,
            decisionOrigin = MlSample.DecisionOrigin.ML,
            predictedActiveU = 0.02,
            activeModelId = "r1",
            adjustmentCapU = 0.025,
        )

        clock = t0
        capture.record(request(clock, 100.0), adjusted)
        clock = t0 + 50 * minute
        capture.record(request(clock, 110.0))
        clock = t0 + 110 * minute
        capture.record(request(clock, 121.0))
        settle()

        val influenced = store.written.first { it.timestamp == t0 }
        assertEquals(MlSample.DecisionOrigin.ML, influenced.decisionOrigin)
        assertEquals(0.02, influenced.predictedActiveU)
        assertEquals(0.42, influenced.labelSmbU!!, 1e-12) // host SMB 0.4 U + a(t) 0.02 U
        assertEquals(0.025, influenced.adjustmentCapU!!, 1e-12) // the cap really used, not stage 0
        assertNull(influenced.pluginValueU)

        val plain = store.written.first { it.timestamp == t0 + 50 * minute }
        assertEquals(0.05, plain.adjustmentCapU!!, 1e-12)
    }

    /**
     * U200 insulin, 1 U/h of real insulin: 24 U a day. The pump counts in its own units, so it
     * reports [pumpTotalU] for each of the 10 days before [t0] (12 when it matches).
     */
    private class U200History(private val pumpTotalU: Double) : MlHistorySource {
        override suspend fun load(window: HistoryWindow) = TreatmentHistory(
            profiles = listOf(ProfileEntry(timestamp = 0L, durationMs = 0L, basalBlocks = listOf(BasalBlock(24 * 60 * 60_000L, 1.0)), concentration = 2.0)),
            pumpDailyTotals = (1..10).map { PumpDailyTotal(1_795_219_200_000L - it * 24 * 60 * 60_000L, totalU = pumpTotalU, basalU = 0.0, bolusU = 0.0) },
        )
    }

    /** A resolved AIMI row that the old TDD check left out (F5), with F1 too for [withGap]. */
    private fun flaggedValueRow(timestamp: Long, tddKnown: Boolean = true, headMode: MlHeadMode = MlHeadMode.VALUE, withGap: Boolean = false) =
        pendingRow(timestamp).copy(
            hostId = "AIMI", headMode = headMode, resolvedAtMs = timestamp + 40 * minute,
            tdd7dPerHour = if (tddKnown) 1.0 else null,
            exclusionFlags = ExclusionFlags.F5_TDD or (if (withGap) ExclusionFlags.F1_CGM_GAP else 0),
        )

    @Test
    fun at_start_a_wrong_tdd_flag_is_taken_back_and_the_rows_are_kept() = runTest {
        val store = FakeSampleTable()
        val fixed = store.put(flaggedValueRow(t0 - 6 * 60 * minute, withGap = true))
        val noTdd = store.put(flaggedValueRow(t0 - 5 * 60 * minute, tddKnown = false))
        val residual = store.put(flaggedValueRow(t0 - 4 * 60 * minute, headMode = MlHeadMode.RESIDUAL))
        val errors = mutableListOf<String>()
        capture(store, errors = errors, history = U200History(pumpTotalU = 12.0))
        runCurrent()

        assertEquals(3, store.all.size) // nothing deleted
        assertEquals(ExclusionFlags.F1_CGM_GAP, store.row(fixed).exclusionFlags) // only F5 goes
        assertEquals(ExclusionFlags.F5_TDD, store.row(noTdd).exclusionFlags) // TDD not computable: F5 is right
        assertEquals(ExclusionFlags.F5_TDD, store.row(residual).exclusionFlags) // RESIDUAL rows are not checked again
        assertTrue(errors.isEmpty(), errors.toString())
    }

    @Test
    fun at_start_a_row_with_a_real_tdd_difference_keeps_its_flag() = runTest {
        val store = FakeSampleTable()
        // 24 pump units of U200 are 48 U, against 24 U from the treatments.
        val row = store.put(flaggedValueRow(t0 - 6 * 60 * minute))
        capture(store, history = U200History(pumpTotalU = 24.0))
        runCurrent()

        assertEquals(ExclusionFlags.F5_TDD, store.row(row).exclusionFlags)
        assertEquals(0, store.clearBitCalls)
    }

    @Test
    fun the_tdd_recheck_waits_for_the_plugin_and_runs_at_the_next_scan() = runTest {
        val store = FakeSampleTable()
        val row = store.put(flaggedValueRow(t0 - 6 * 60 * minute))
        // At the start of the app the plugin can still read as off.
        var enabled = false
        capture(store, enabled = { enabled }, history = U200History(pumpTotalU = 12.0))
        runCurrent()
        assertEquals(ExclusionFlags.F5_TDD, store.row(row).exclusionFlags)

        enabled = true
        clock += MlCapture.SCAN_EVERY_MS
        advanceTimeBy(MlCapture.SCAN_EVERY_MS)
        runCurrent()
        assertEquals(0, store.row(row).exclusionFlags)

        // Once per process: a row flagged later is not checked again by the next scans.
        val later = store.put(flaggedValueRow(t0 - 3 * 60 * minute))
        clock += MlCapture.SCAN_EVERY_MS
        advanceTimeBy(MlCapture.SCAN_EVERY_MS)
        runCurrent()
        assertEquals(ExclusionFlags.F5_TDD, store.row(later).exclusionFlags)
        assertEquals(1, store.clearBitCalls)
    }
}
