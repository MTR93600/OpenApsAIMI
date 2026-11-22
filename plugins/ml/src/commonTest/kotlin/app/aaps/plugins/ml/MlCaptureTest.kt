// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlHostSampleStats
import app.aaps.core.interfaces.aps.ml.MlMealSignal
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.label.ValueLabel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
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

    // 2026-11-21 00:00 UTC, a Saturday.
    private val t0 = 1_795_219_200_000L

    private class FakeStore(var failWith: Exception? = null, val blockForever: Boolean = false) : MlSampleStore {
        val written = mutableListOf<MlSample>()
        var calls = 0
        override suspend fun insertSamples(samples: List<MlSample>): Int {
            calls++
            if (blockForever) awaitCancellation()
            failWith?.let { throw it }
            written += samples
            return samples.size
        }

        override suspend fun countSamples(hostId: String): Int = written.count { it.hostId == hostId }

        override suspend fun hostStats(hostId: String, recentSinceMs: Long): MlHostSampleStats = throw UnsupportedOperationException("not used here")
        override suspend fun loadRegimeRows(fromMs: Long, toMs: Long): List<MlSampleRegimeRow> = throw UnsupportedOperationException("not used here")
        override suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow> =
            throw UnsupportedOperationException("not used here")
    }

    private class RecordingHistory : MlHistorySource {
        val windows = mutableListOf<HistoryWindow>()
        override suspend fun load(window: HistoryWindow): TreatmentHistory {
            windows += window
            return TreatmentHistory()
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

    /**
     * Ticks number [from] to [until] (excluded), one every 5 minutes from [t0], BG 100 + i.
     * Tick i closes the outcome window of tick i - 10, so after tick n the ticks 0 to n - 10 are resolved.
     */
    private fun TestScope.runTicks(capture: MlCapture, from: Int = 0, until: Int, host: String = "OPENAPS_SMB") {
        for (i in from until until) {
            clock = t0 + i * 5 * minute
            capture.record(request(clock, 100.0 + i, host))
            capture.recordFinal(host, clock, if (i == 0) 0.3 else 0.0)
            runCurrent() // let the writer run, as it would between two real ticks
        }
    }

    @Test
    fun a_tick_waits_for_its_outcome_window() = runTest {
        val store = FakeStore()
        val capture = capture(store)

        runTicks(capture, until = 10) // last tick at +45 min: the first tick is not closed yet
        assertEquals(10, capture.pendingCount("OPENAPS_SMB"))
        assertEquals(0, capture.samplesInMemory())

        runTicks(capture, from = 10, until = 11) // +50 min closes the first tick, it is held
        assertEquals(1, capture.samplesInMemory())
        assertEquals(0, store.calls)
    }

    @Test
    fun resolved_samples_are_written_as_one_batch_of_twelve() = runTest {
        val store = FakeStore()
        val history = RecordingHistory()
        val capture = capture(store, history = history)

        runTicks(capture, until = 21) // ticks 0 to 10 are resolved: 11 held
        assertEquals(11, capture.samplesInMemory())
        assertEquals(0, store.calls)

        runTicks(capture, from = 21, until = 22) // the 12th resolved sample sends the batch
        assertEquals(1, store.calls)
        assertEquals((0 until 12).map { t0 + it * 5 * minute }, store.written.map { it.timestamp })
        assertEquals(0, capture.samplesInMemory())

        val first = store.written.first()
        assertEquals(106.0, first.outcomeBg30Mgdl) // reading at +30 min
        assertEquals(t0 + 30 * minute, first.outcomeTimestampMs)
        assertEquals(0.3, first.deliveredSmbU)

        // The history is read once for the whole batch, over the window of all its ticks.
        assertEquals(listOf(HistoryWindow.forTicks(t0, t0 + 55 * minute)), history.windows)
    }

    @Test
    fun the_oldest_tick_not_yet_in_the_table_is_known() = runTest {
        val store = FakeStore()
        val capture = capture(store)
        assertNull(capture.oldestUnwrittenTickMs("OPENAPS_SMB"))

        runTicks(capture, until = 5) // waiting for their outcome
        assertEquals(t0, capture.oldestUnwrittenTickMs("OPENAPS_SMB"))
        assertNull(capture.oldestUnwrittenTickMs("AIMI"))

        runTicks(capture, from = 5, until = 21) // ticks 0 to 10 held, 11 to 20 waiting
        assertEquals(t0, capture.oldestUnwrittenTickMs("OPENAPS_SMB"))

        runTicks(capture, from = 21, until = 22) // ticks 0 to 11 written, 12 to 21 waiting
        assertEquals(12, store.written.size)
        assertEquals(t0 + 12 * 5 * minute, capture.oldestUnwrittenTickMs("OPENAPS_SMB"))
    }

    @Test
    fun a_batch_being_written_is_not_in_the_table_yet() = runTest {
        val store = FakeStore(blockForever = true)
        val capture = capture(store)

        runTicks(capture, until = 22) // the batch of ticks 0 to 11 is taken by the writer, which waits

        assertEquals(1, store.calls)
        assertEquals(0, capture.samplesInMemory())
        assertEquals(t0, capture.oldestUnwrittenTickMs("OPENAPS_SMB"))
    }

    @Test
    fun the_oldest_sample_waiting_sixty_minutes_sends_a_small_batch() = runTest {
        val store = FakeStore()
        val capture = capture(store)

        clock = t0
        capture.record(request(clock, 100.0))
        clock = t0 + 50 * minute // closes the tick at t0: it is held from now
        capture.record(request(clock, 110.0))
        runCurrent()
        assertEquals(1, capture.samplesInMemory())

        clock = t0 + 109 * minute // held 59 min: still waits (the tick at +50 min is resolved too)
        capture.record(request(clock, 120.0))
        runCurrent()
        assertEquals(0, store.calls)
        assertEquals(2, capture.samplesInMemory())

        clock = t0 + 110 * minute // held 60 min: the batch goes
        capture.record(request(clock, 121.0))
        runCurrent()
        assertEquals(1, store.calls)
        assertEquals(listOf(t0, t0 + 50 * minute), store.written.map { it.timestamp })
    }

    @Test
    fun the_outcome_uses_the_time_of_the_reading_not_of_the_run() = runTest {
        val store = FakeStore()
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
        runCurrent()

        val sample = store.written.first { it.timestamp == t0 }
        assertEquals(140.0, sample.outcomeBg30Mgdl)
        assertEquals(t0 + 20 * minute, sample.outcomeTimestampMs)
    }

    @Test
    fun at_most_256_samples_wait_in_memory_and_the_oldest_are_dropped() = runTest {
        // The writer never finishes its first batch: every later batch stays in memory.
        val store = FakeStore(blockForever = true)
        val capture = capture(store)

        runTicks(capture, until = 300) // ticks 0 to 289 are resolved: 290 samples
        assertEquals(1, store.calls) // the first 12 are taken by the writer, not counted in memory
        assertEquals(MlCapture.MAX_SAMPLES_IN_MEMORY, capture.samplesInMemory())
        assertEquals(290L - 12L - MlCapture.MAX_SAMPLES_IN_MEMORY, capture.droppedFromQueue)
    }

    @Test
    fun the_sample_carries_the_request_and_the_pre_cap_label() = runTest {
        val store = FakeStore()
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
    fun nothing_is_recorded_when_the_plugin_is_off() = runTest {
        val store = FakeStore()
        val capture = capture(store, enabled = { false })
        runTicks(capture, until = 40)
        assertEquals(0, store.calls)
        assertEquals(0, capture.pendingCount("OPENAPS_SMB"))
    }

    @Test
    fun an_unknown_host_is_not_recorded() = runTest {
        val store = FakeStore()
        val capture = capture(store)
        runTicks(capture, until = 40, host = "OPENAPS_AUTOISF")
        assertEquals(0, store.calls)
        assertEquals(0, capture.pendingCount("OPENAPS_AUTOISF"))
    }

    @Test
    fun hosts_are_kept_apart() = runTest {
        val store = FakeStore()
        val capture = capture(store)
        // From tick 10 on, each tick resolves one sample per host: 12 after tick 15.
        repeat(16) { i ->
            clock = t0 + i * 5 * minute
            capture.record(request(clock, 100.0 + i, host = "AIMI"))
            capture.record(request(clock, 200.0 + i, host = "OPENAPS_SMB"))
        }
        runCurrent()

        assertEquals(12, store.written.size)
        assertEquals(106.0, store.written.single { it.hostId == "AIMI" && it.timestamp == t0 }.outcomeBg30Mgdl)
        assertEquals(206.0, store.written.single { it.hostId == "OPENAPS_SMB" && it.timestamp == t0 }.outcomeBg30Mgdl)
    }

    @Test
    fun three_failed_writes_in_a_row_suspend_the_capture() = runTest {
        val store = FakeStore(failWith = IllegalStateException("disk full"))
        val errors = mutableListOf<String>()
        val capture = capture(store, errors = errors)

        // Batches go at ticks 21, 33 and 45: three batches, three failed writes.
        runTicks(capture, until = 46)
        assertEquals(3, store.calls)
        assertEquals(3L, capture.writeFailures)
        assertTrue(errors.all { it.startsWith("AIMI_ML sample insert failed") })

        // Suspended: further ticks are not even buffered.
        store.failWith = null
        val pendingBefore = capture.pendingCount("OPENAPS_SMB")
        clock += 5 * minute
        capture.record(request(clock, 120.0))
        runCurrent()
        assertEquals(pendingBefore, capture.pendingCount("OPENAPS_SMB"))
        assertEquals(3, store.calls)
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
        runCurrent()
    }

    private fun TestScope.storedFirst(first: MlSmbRequest): MlSample {
        val store = FakeStore()
        writeOne(capture(store), first)
        return store.written.single { it.timestamp == t0 }
    }

    @Test
    fun a_tick_recorded_twice_gives_one_sample_and_the_first_call_wins() = runTest {
        val store = FakeStore()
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
        runCurrent()

        val sample = store.written.single { it.hostId == "AIMI" && it.timestamp == t0 }
        assertEquals(MlHeadMode.VALUE, sample.headMode)
        assertEquals(0.4, sample.baselineSmbU)
    }

    @Test
    fun a_live_aimi_row_has_its_max_smb_and_gets_a_value_label() = runTest {
        val store = FakeStore()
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
        runCurrent()

        val s = store.written.single { it.hostId == "AIMI" && it.timestamp == t0 }
        assertEquals(1.0, s.maxSmbU)
        assertEquals(0.3, s.deliveredSmbU)
        assertEquals(140.0, s.outcomeBg30Mgdl)
        // D7-3: 0.3 + (140 - 130) / 45, inside [0, 1.0].
        val label = ValueLabel.compute(s.deliveredSmbU, s.outcomeBg30Mgdl, s.predBg30Mgdl, s.sensUsedMgdlPerU, s.maxSmbU)
        assertNotNull(label)
        assertEquals(0.3 + 10.0 / 45.0, label, 1e-9)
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
        val capture = capture(FakeStore(), enabled = { error("broken settings") }, errors = errors)

        capture.record(request(t0, 100.0))
        capture.recordFinal("OPENAPS_SMB", t0, 0.0)

        assertEquals(2, errors.size)
    }

    @Test
    fun the_tick_decision_goes_into_the_sample() = runTest {
        val store = FakeStore()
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
        runCurrent()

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
        val store = FakeStore()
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
        runCurrent()

        val influenced = store.written.first { it.timestamp == t0 }
        assertEquals(MlSample.DecisionOrigin.ML, influenced.decisionOrigin)
        assertEquals(0.02, influenced.predictedActiveU)
        assertEquals(0.42, influenced.labelSmbU!!, 1e-12) // host SMB 0.4 U + a(t) 0.02 U
        assertEquals(0.025, influenced.adjustmentCapU!!, 1e-12) // the cap really used, not stage 0
        assertNull(influenced.pluginValueU)

        val plain = store.written.first { it.timestamp == t0 + 50 * minute }
        assertEquals(0.05, plain.adjustmentCapU!!, 1e-12)
    }
}
