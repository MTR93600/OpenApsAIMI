// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MlCaptureTest {

    private val minute = 60_000L

    // 2026-11-21 00:00 UTC, a Saturday.
    private val t0 = 1_795_219_200_000L

    private class FakeStore(var failWith: Exception? = null) : MlSampleStore {
        val written = mutableListOf<MlSample>()
        var calls = 0
        override suspend fun insertSamples(samples: List<MlSample>): Int {
            calls++
            failWith?.let { throw it }
            written += samples
            return samples.size
        }

        override suspend fun countSamples(hostId: String): Int = written.count { it.hostId == hostId }
    }

    private var clock = t0

    private fun TestScope.capture(store: MlSampleStore, enabled: () -> Boolean = { true }, errors: MutableList<String> = mutableListOf()) =
        MlCapture(
            store = store,
            scope = backgroundScope,
            isEnabled = enabled,
            now = { clock },
            utcOffsetAt = { 0L },
            timeZone = { TimeZone.UTC },
            logError = { errors += it },
        )

    private fun request(timestamp: Long, bg: Double, host: String = "OPENAPS_SMB", baseline: Double = 0.4) = MlSmbRequest(
        hostId = host, hostBaselineVersion = 1, timestamp = timestamp, bgMgdl = bg,
        deltaMgdl5m = 2.0, shortAvgDeltaMgdl5m = 1.5, longAvgDeltaMgdl5m = Double.NaN, iobU = 1.2, cobG = 0.0,
        targetBgMgdl = 100.0, sensUsedMgdlPerU = 45.0, sensitivityRatio = 1.0, profileIsfMgdlPerU = 50.0,
        profileIcGPerU = 10.0, profileBasalUPerH = 0.8, insulinEndHours = 5.0, baselineSmbU = baseline,
        eventualBgMgdl = 160.0, predBg30Mgdl = 130.0, predCurve = MlPredCurve.IOB, maxIobU = 6.0, smbIntervalMin = 3,
    )

    /** One tick every 5 minutes from [t0], BG 100, 101, 102, ... */
    private fun TestScope.runTicks(capture: MlCapture, count: Int, host: String = "OPENAPS_SMB") {
        repeat(count) { i ->
            clock = t0 + i * 5 * minute
            capture.record(request(clock, 100.0 + i, host))
            capture.recordFinal(host, clock, if (i == 0) 0.3 else 0.0)
            runCurrent() // let the writer run, as it would between two real ticks
        }
    }

    @Test
    fun a_tick_is_written_once_its_outcome_window_is_closed() = runTest {
        val store = FakeStore()
        val capture = capture(store)

        runTicks(capture, count = 10) // last tick at +45 min: the first tick is not closed yet
        assertTrue(store.written.isEmpty())

        runTicks(capture, count = 11) // +50 min closes the first tick
        val sample = store.written.single()
        assertEquals(t0, sample.timestamp)
        assertEquals(106.0, sample.outcomeBg30Mgdl) // reading at +30 min
        assertEquals(t0 + 30 * minute, sample.outcomeTimestampMs)
        assertEquals(0.3, sample.deliveredSmbU)
    }

    @Test
    fun the_sample_carries_the_request_and_the_pre_cap_label() = runTest {
        val store = FakeStore()
        runTicks(capture(store), count = 11)

        val s = store.written.single()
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
        assertEquals(0, s.inResidualCorpus)
    }

    @Test
    fun nothing_is_recorded_when_the_plugin_is_off() = runTest {
        val store = FakeStore()
        runTicks(capture(store, enabled = { false }), count = 20)
        assertEquals(0, store.calls)
    }

    @Test
    fun an_unknown_host_is_not_recorded() = runTest {
        val store = FakeStore()
        runTicks(capture(store), count = 20, host = "OPENAPS_AUTOISF")
        assertEquals(0, store.calls)
    }

    @Test
    fun hosts_are_kept_apart() = runTest {
        val store = FakeStore()
        val capture = capture(store)
        repeat(11) { i ->
            clock = t0 + i * 5 * minute
            capture.record(request(clock, 100.0 + i, host = "AIMI"))
            capture.record(request(clock, 200.0 + i, host = "OPENAPS_SMB"))
        }
        runCurrent()

        assertEquals(106.0, store.written.single { it.hostId == "AIMI" }.outcomeBg30Mgdl)
        assertEquals(206.0, store.written.single { it.hostId == "OPENAPS_SMB" }.outcomeBg30Mgdl)
    }

    @Test
    fun three_failed_writes_in_a_row_suspend_the_capture() = runTest {
        val store = FakeStore(failWith = IllegalStateException("disk full"))
        val errors = mutableListOf<String>()
        val capture = capture(store, errors = errors)

        // Each tick from +50 min on closes one earlier tick: three closes, three failed writes.
        runTicks(capture, count = 13)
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

    @Test
    fun the_capture_never_throws_to_the_host() = runTest {
        val errors = mutableListOf<String>()
        val capture = capture(FakeStore(), enabled = { error("broken settings") }, errors = errors)

        capture.record(request(t0, 100.0))
        capture.recordFinal("OPENAPS_SMB", t0, 0.0)

        assertEquals(2, errors.size)
    }
}
