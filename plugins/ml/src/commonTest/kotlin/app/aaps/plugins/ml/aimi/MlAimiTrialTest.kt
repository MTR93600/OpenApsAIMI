// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.aimi

import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.ml.MlHistorySource
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The AIMI direct trial (spec 7 D7-19): start, stops, the model is kept. */
class MlAimiTrialTest {

    private val minute = 60_000L
    private val day = 24 * 60 * minute
    private var clock = 1_000_000_000_000L

    private class FakeStore : AimiTrialStore {

        override var modelId = ""
        override var startMs = 0L
        override var baseline = ""
        override var lastStop = ""
        override var stops = 0L
        override var added = ""
    }

    private class FakeHistory : MlHistorySource {

        var glucose: List<GlucoseEntry> = emptyList()

        override suspend fun load(window: HistoryWindow): TreatmentHistory = error("not used")

        override suspend fun loadGlucose(fromMs: Long, toMs: Long): List<GlucoseEntry> =
            glucose.filter { it.timestamp in fromMs..toMs }
    }

    private class Setup(val trial: MlAimiTrial, val store: FakeStore, val history: FakeHistory, val stops: MutableList<AimiTrialRules.Stop>)

    private fun TestScope.setup(allowed: () -> Boolean = { true }, outcomeStops: Boolean = true): Setup {
        val store = FakeStore()
        val history = FakeHistory()
        val stops = mutableListOf<AimiTrialRules.Stop>()
        val trial = MlAimiTrial(
            store, history, this, now = { clock }, isAllowed = allowed, outcomeStopsOn = { outcomeStops },
            notify = { stops += it }, log = {}, logError = {},
        )
        return Setup(trial, store, history, stops)
    }

    /** 14 days of 5-minute readings: [inRange] of every 10 at 120, the rest at 250. */
    private fun twoWeeks(inRange: Int = 9): List<GlucoseEntry> {
        val n = (14 * day / (5 * minute)).toInt()
        return List(n) { i -> GlucoseEntry(clock - i * 5 * minute, if (i % 10 < inRange) 120.0 else 250.0) }
    }

    @Test
    fun start_takes_the_14_day_baseline() = runTest {
        val s = setup()
        s.history.glucose = twoWeeks()
        assertEquals(MlAimiTrial.StartResult.STARTED, s.trial.start("m1"))
        assertEquals("m1", s.trial.modelId())
        val b = assertNotNull(AimiTrialRules.Baseline.decode(s.store.baseline))
        assertEquals(90.0, b.timeInRangePct, 0.1)
        assertEquals(clock, s.store.startMs)
    }

    @Test
    fun start_without_enough_readings_does_nothing() = runTest {
        val s = setup()
        s.history.glucose = twoWeeks().take(100)
        assertEquals(MlAimiTrial.StartResult.BASELINE_MISSING, s.trial.start("m1"))
        assertNull(s.trial.modelId())
    }

    @Test
    fun not_allowed_means_no_trial() = runTest {
        var allowed = false
        val s = setup(allowed = { allowed })
        s.history.glucose = twoWeeks()
        assertEquals(MlAimiTrial.StartResult.NOT_ALLOWED, s.trial.start("m1"))
        allowed = true
        assertEquals(MlAimiTrial.StartResult.STARTED, s.trial.start("m1"))
        allowed = false
        assertNull(s.trial.modelId()) // turning the setting off ends the trial at once
    }

    @Test
    fun a_low_after_the_model_gave_more_stops_and_keeps_the_model() = runTest {
        val s = setup()
        s.history.glucose = twoWeeks()
        s.trial.start("m1")
        val tick = clock + 5 * minute
        s.trial.recordDirect(tick, 0.8)
        s.trial.recordReference(tick, 0.5)
        // One reading is not a low: the trial goes on, and the second one ends it.
        s.trial.onTick(52.0, tick + 15 * minute)
        assertEquals("m1", s.trial.modelId())
        assertTrue(s.stops.isEmpty())
        s.trial.onTick(52.0, tick + 20 * minute)
        assertNull(s.trial.modelId())
        assertEquals(listOf<AimiTrialRules.Stop>(AimiTrialRules.Stop.Low(52.0)), s.stops)
        assertEquals(1L, s.store.stops)
        val status = s.trial.status()
        assertEquals(AimiTrialRules.CODE_LOW, status.lastStopCode)
        assertEquals("52.0", status.lastStopDetail)
        assertEquals(tick + 20 * minute, status.lastStopMs)
    }

    /**
     * The insulin the trial added was kept in memory only, so for one hour after a restart of the
     * app stop (a) saw nothing and a low did not end the trial.
     */
    @Test
    fun the_added_insulin_survives_a_restart_of_the_app() = runTest {
        val s = setup()
        s.history.glucose = twoWeeks()
        s.trial.start("m1")
        val tick = clock + 5 * minute
        s.trial.recordDirect(tick, 0.8)
        s.trial.recordReference(tick, 0.5)

        // The app starts again: another object, the same store.
        val stops = mutableListOf<AimiTrialRules.Stop>()
        val restarted = MlAimiTrial(
            s.store, s.history, this, now = { clock }, isAllowed = { true }, outcomeStopsOn = { true },
            notify = { stops += it }, log = {}, logError = {},
        )
        restarted.onTick(52.0, tick + 15 * minute)
        restarted.onTick(52.0, tick + 20 * minute)

        assertNull(restarted.modelId())
        assertEquals(listOf<AimiTrialRules.Stop>(AimiTrialRules.Stop.Low(52.0)), stops)
    }

    @Test
    fun insulin_older_than_the_window_does_not_survive_a_restart() = runTest {
        val s = setup()
        s.history.glucose = twoWeeks()
        s.trial.start("m1")
        val tick = clock + 5 * minute
        s.trial.recordDirect(tick, 0.8)
        s.trial.recordReference(tick, 0.5)

        val stops = mutableListOf<AimiTrialRules.Stop>()
        val restarted = MlAimiTrial(
            s.store, s.history, this, now = { clock }, isAllowed = { true }, outcomeStopsOn = { true },
            notify = { stops += it }, log = {}, logError = {},
        )
        val late = tick + AimiTrialRules.ADDED_WINDOW_MS + minute
        restarted.onTick(52.0, late)
        restarted.onTick(52.0, late + 5 * minute)

        assertEquals("m1", restarted.modelId())
        assertTrue(stops.isEmpty())
        assertEquals("", s.store.added)
    }

    @Test
    fun the_added_window_is_written_and_read_back() {
        val window = listOf(10L to 0.25, 20L to -0.5)
        assertEquals(window, MlAimiTrial.decodeAdded(MlAimiTrial.encodeAdded(window)))
        assertEquals(emptyList(), MlAimiTrial.decodeAdded(""))
        assertEquals(emptyList(), MlAimiTrial.decodeAdded("bad,:1.0,2:,3"))
    }

    @Test
    fun a_low_when_the_model_gave_less_does_not_stop() = runTest {
        val s = setup()
        s.history.glucose = twoWeeks()
        s.trial.start("m1")
        val tick = clock + 5 * minute
        s.trial.recordDirect(tick, 0.3)
        s.trial.recordReference(tick, 0.5)
        s.trial.onTick(52.0, tick + 5 * minute)
        assertEquals("m1", s.trial.modelId())
        assertTrue(s.stops.isEmpty())
    }

    @Test
    fun a_reference_of_another_tick_is_not_paired() = runTest {
        val s = setup()
        s.history.glucose = twoWeeks()
        s.trial.start("m1")
        s.trial.recordDirect(clock + 5 * minute, 0.8)
        s.trial.recordReference(clock + 10 * minute, 0.0)
        s.trial.onTick(50.0, clock + 15 * minute)
        assertEquals("m1", s.trial.modelId())
    }

    @Test
    fun the_user_can_stop_the_trial_without_counting_a_stop() = runTest {
        val s = setup()
        s.history.glucose = twoWeeks()
        s.trial.start("m1")
        s.trial.stopByUser()
        assertNull(s.trial.modelId())
        assertEquals(0L, s.store.stops)
        assertTrue(s.stops.isEmpty())
    }

    @Test
    fun b_more_time_below_stops_off_the_tick() = runTest {
        val s = setup()
        // baseline: no reading under 70.
        s.history.glucose = twoWeeks()
        s.trial.start("m1")
        // the last 24 h: 1 in 10 under 70.
        clock += day
        s.history.glucose = List(288) { i -> GlucoseEntry(clock - i * 5 * minute, if (i % 10 == 0) 60.0 else 120.0) }
        val stop = assertIs<AimiTrialRules.Stop.Below>(s.trial.checkOutcomes())
        assertEquals(10.0, stop.pct, 0.1)
        assertNull(s.trial.modelId())
        assertEquals(1, s.stops.size)
    }

    @Test
    fun c_much_less_time_in_range_over_24_hours_stops() = runTest {
        val s = setup()
        s.history.glucose = twoWeeks(inRange = 9)
        s.trial.start("m1")
        // A full 24 h after the start with half of the readings at 250: 50 % < 90 - 15.
        clock += day
        s.history.glucose = List(288) { i -> GlucoseEntry(clock - i * 5 * minute, if (i % 2 == 0) 120.0 else 250.0) }
        assertIs<AimiTrialRules.Stop.Range>(s.trial.checkOutcomes())
        assertNull(s.trial.modelId())
    }

    @Test
    fun with_the_setting_off_time_in_range_never_stops_the_trial() = runTest {
        val s = setup(outcomeStops = false)
        s.history.glucose = twoWeeks(inRange = 9)
        s.trial.start("m1")
        clock += day
        s.history.glucose = List(288) { i -> GlucoseEntry(clock - i * 5 * minute, if (i % 2 == 0) 60.0 else 250.0) }
        assertNull(s.trial.checkOutcomes())
        assertEquals("m1", s.trial.modelId())
    }

    @Test
    fun less_than_24_hours_after_the_start_is_not_judged() = runTest {
        val s = setup()
        s.history.glucose = twoWeeks(inRange = 9)
        s.trial.start("m1")
        clock += 12 * 60 * minute
        s.history.glucose = List(144) { i -> GlucoseEntry(clock - i * 5 * minute, 250.0) }
        assertNull(s.trial.checkOutcomes())
        assertEquals("m1", s.trial.modelId())
    }

    @Test
    fun no_check_without_a_trial() = runTest {
        val s = setup()
        assertNull(s.trial.checkOutcomes())
        s.trial.onTick(40.0, clock)
        assertTrue(s.stops.isEmpty())
        assertEquals(0L, s.store.stops)
    }
}
