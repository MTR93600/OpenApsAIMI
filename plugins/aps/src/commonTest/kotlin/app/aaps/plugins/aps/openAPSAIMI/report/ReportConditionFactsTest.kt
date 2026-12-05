package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.plugins.aps.openAPSAIMI.physio.thyroid.ThyroidStatus as ThyroidModuleStatus
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CyclePhase
import app.aaps.plugins.aps.openAPSAIMI.wcycle.CycleTrackingMode
import app.aaps.plugins.aps.openAPSAIMI.wcycle.VerneuilStatus
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The cycle and condition sections of the report. Synthetic data only (see [ConditionSamples]). */
class ReportConditionFactsTest {

    private val first = LocalDate(2026, 9, 1)
    private val wcycleOn = ReportConditionsNow(wcycleEnabled = true)

    private fun dates(count: Int): List<LocalDate> = (0 until count).map { first.plus(DatePeriod(days = it)) }

    private fun tick(timeMs: Long, phase: CyclePhase?, inflammation: VerneuilStatus? = null) =
        HormonalTick(timeMs, phase, 3, CycleTrackingMode.FIXED_28, 1.0, 1.0, 1.0, inflammation, ThyroidModuleStatus.EUTHYROID)

    @Test
    fun `a day gets the phase of 70 percent of its ticks`() {
        val ticks = (0 until 288).map { tick(it * DayHormonal.SLOT_MS, if (it < 216) CyclePhase.LUTEAL else CyclePhase.MENSTRUATION) }
        val day = assertNotNull(DayHormonalAggregator.of(ticks))
        assertEquals(288, day.tickSlots)
        assertEquals(CyclePhase.LUTEAL, day.phase)
        assertTrue(day.usesCycle)
    }

    @Test
    fun `a mixed day or a day with less than 12 hours of ticks has no phase`() {
        val mixed = (0 until 288).map { tick(it * DayHormonal.SLOT_MS, if (it < 170) CyclePhase.LUTEAL else CyclePhase.MENSTRUATION) }
        assertNull(assertNotNull(DayHormonalAggregator.of(mixed)).phase)
        // 1-minute ticks over 11 hours: many ticks, but only 132 slots of 5 minutes.
        val short = (0 until 660).map { tick(it * 60_000L, CyclePhase.LUTEAL) }
        val shortDay = assertNotNull(DayHormonalAggregator.of(short))
        assertEquals(132, shortDay.tickSlots)
        assertNull(shortDay.phase)
        // UNKNOWN (WCycle off) is never a phase.
        val off = (0 until 288).map { tick(it * DayHormonal.SLOT_MS, CyclePhase.UNKNOWN) }
        assertNull(assertNotNull(DayHormonalAggregator.of(off)).phase)
        assertFalse(assertNotNull(DayHormonalAggregator.of(off)).usesCycle)
        assertNull(DayHormonalAggregator.of(emptyList()))
    }

    @Test
    fun `the line parser reads the cycle and condition fields and reads null as unknown`() {
        val line = """{"dataset_id":"x","generated_at":"2026-09-01T10:00:00Z","app_version":"1","schema_version":"1.4.0","event_id":"e1",""" +
            """"timestamp":1788256800000,"trigger":"loop","profile_isf_mgdl":40.0,"profile_basal_uph":1.0,"current_bg_mgdl":120.0,"cob_g":0.0,""" +
            """"iob_u":1.2,"cycle_phase":"LUTEAL","cycle_day":19,"cycle_tracking_mode":"CALENDAR_VARIABLE","contraceptive_type":"NONE",""" +
            """"wcycle_basal_mult":1.25,"wcycle_smb_mult":1.12,"wcycle_isf_mult":0.85,"thyroid_status":"HYPER_MILD","inflammation_status":"FLARE",""" +
            """"hr_now_bpm":null,"physio_snapshot_timestamp":5}"""
        val tick = assertNotNull(HormonalLineParser.parse(line))
        assertEquals(1_788_256_800_000L, tick.timeMs)
        assertEquals(CyclePhase.LUTEAL, tick.phase)
        assertEquals(19, tick.cycleDay)
        assertEquals(CycleTrackingMode.CALENDAR_VARIABLE, tick.trackingMode)
        assertEquals(1.25, tick.basalMult)
        assertEquals(1.12, tick.smbMult)
        assertEquals(0.85, tick.isfMult)
        assertEquals(ThyroidModuleStatus.HYPER_MILD, tick.thyroid)
        assertEquals(VerneuilStatus.FLARE, tick.inflammation)
        val noCycle = """{"timestamp":1788256800000,"cycle_phase":null,"cycle_day":null,"wcycle_isf_mult":null,"inflammation_status":"NONE"}"""
        val off = assertNotNull(HormonalLineParser.parse(noCycle))
        assertNull(off.phase)
        assertNull(off.cycleDay)
        assertNull(off.isfMult)
        assertEquals(VerneuilStatus.NONE, off.inflammation)
        assertNull(HormonalLineParser.parse("""{"physio_snapshot_timestamp":5}"""))
        assertNull(HormonalLineParser.parse("not json"))
    }

    @Test
    fun `the event stream is read once and grouped by local day`() = runTest {
        val storage = InMemoryAimiStorage()
        val path = storage.file(EventStreamReportHormonalSource.EVENT_FILE)
        val start = DayAggregator.dayBounds(first, ConditionSamples.zone).startMs
        val lines = (0 until 300).joinToString("\n") { i -> """{"timestamp":${start + i * DayHormonal.SLOT_MS},"cycle_phase":"FOLLICULAR","inflammation_status":"NONE"}""" }
        storage.writeText(path, lines + "\n")
        val source = EventStreamReportHormonalSource(storage)
        val day = source.day(first, ConditionSamples.zone, nowMs = start)
        assertFalse(day.readFailed)
        assertEquals(288, day.hormonal?.tickSlots)
        assertEquals(CyclePhase.FOLLICULAR, day.hormonal?.phase)
        // The 12 ticks after midnight belong to the next day, which is not covered.
        val next = source.day(first.plus(DatePeriod(days = 1)), ConditionSamples.zone, nowMs = start)
        assertEquals(12, next.hormonal?.ticks)
        assertNull(next.hormonal?.phase)
        // No file: nothing recorded, and not a failure.
        assertEquals(ReportHormonalDay.NONE, EventStreamReportHormonalSource(InMemoryAimiStorage()).day(first, ConditionSamples.zone, 0L))
    }

    @Test
    fun `the cycle section is hidden when WCycle is off and no phase was recorded`() {
        val days = dates(10).map { ConditionSamples.day(it, 120.0, ConditionSamples.hormonal(CyclePhase.UNKNOWN)) }
        assertNull(ReportConditionFacts.cycle(dates(10), days, ReportConditionsNow.NONE))
        val report = ReportEngine.build(ReportPeriod.WEEK_1, dates(7), days, emptyList())
        assertNull(report.cycle)
        assertNull(report.conditions)
        // WCycle on now with no record yet: the section is there and says "not enough data".
        val cycle = assertNotNull(ReportConditionFacts.cycle(dates(10), days, wcycleOn))
        assertEquals(0, cycle.recordedDays)
        assertTrue(cycle.phases.none { it.stats.enough })
    }

    @Test
    fun `a phase needs 3 valid days before its numbers are shown`() {
        val two = dates(2).map { ConditionSamples.day(it, 120.0, ConditionSamples.hormonal(CyclePhase.LUTEAL)) }
        val luteal = assertNotNull(ReportConditionFacts.cycle(dates(2), two, wcycleOn)).phases.single { it.phase == CyclePhase.LUTEAL }
        assertEquals(2, luteal.stats.validDays)
        assertFalse(luteal.stats.enough)
        assertNull(luteal.stats.inRangePercent)
        assertNull(luteal.stats.insulin)
        val three = dates(3).map { ConditionSamples.day(it, 120.0, ConditionSamples.hormonal(CyclePhase.LUTEAL), steps = 8000, sleepMinutes = 420) }
        val shown = assertNotNull(ReportConditionFacts.cycle(dates(3), three, wcycleOn)).phases.single { it.phase == CyclePhase.LUTEAL }
        assertTrue(shown.stats.enough)
        assertEquals(100.0, assertNotNull(shown.stats.inRangePercent), 1e-6)
        assertEquals(120.0, assertNotNull(shown.stats.meanMgdl), 1e-6)
        assertEquals(26.0, assertNotNull(shown.stats.insulin).pumpTotalPerDay, 1e-6)
        assertEquals(24.0, assertNotNull(shown.stats.insulin).basalPerDay, 1e-6)
        assertEquals(8000.0, assertNotNull(shown.stats.stepsPerDay), 1e-6)
        assertEquals(420.0, assertNotNull(shown.stats.sleepMinutes), 1e-6)
        // A day with too little CGM is not a valid day.
        val poor = three.take(2) + ConditionSamples.day(dates(3).last(), 120.0, ConditionSamples.hormonal(CyclePhase.LUTEAL), readings = 100)
        val notEnough = assertNotNull(ReportConditionFacts.cycle(dates(3), poor, wcycleOn)).phases.single { it.phase == CyclePhase.LUTEAL }
        assertEquals(3, notEnough.stats.days)
        assertEquals(2, notEnough.stats.validDays)
        assertNull(notEnough.stats.inRangePercent)
    }

    @Test
    fun `days with no record are only counted as estimated`() {
        val days = dates(3).map { ConditionSamples.day(it, 120.0, ConditionSamples.hormonal(CyclePhase.FOLLICULAR)) } +
            dates(10).drop(3).map { ConditionSamples.day(it, 200.0, hormonal = null) }
        val now = ReportConditionsNow(wcycleEnabled = true, estimatePhase = { CyclePhase.LUTEAL })
        val cycle = assertNotNull(ReportConditionFacts.cycle(dates(10), days, now))
        assertEquals(3, cycle.recordedDays)
        assertEquals(7, cycle.estimatedDays)
        val luteal = cycle.phases.single { it.phase == CyclePhase.LUTEAL }
        assertEquals(7, luteal.estimatedDays)
        assertEquals(0, luteal.stats.days)
        assertNull(luteal.stats.inRangePercent)
    }

    @Test
    fun `two cycles of different length are compared phase by phase`() {
        val phases = ConditionSamples.cyclePhases(28) + ConditionSamples.cyclePhases(30)
        val days = ConditionSamples.cycleDays(first, phases)
        val cycle = assertNotNull(ReportConditionFacts.cycle(dates(phases.size), days, wcycleOn))
        assertEquals(58, cycle.recordedDays)
        assertEquals(2, cycle.cycles.size)
        assertEquals(listOf(1, 2), cycle.cycles.map { it.number })
        cycle.cycles.forEach { row ->
            assertEquals(0.0, assertNotNull(row.inRangePercent[CyclePhase.LUTEAL]), 1e-6)
            assertEquals(100.0, assertNotNull(row.inRangePercent[CyclePhase.FOLLICULAR]), 1e-6)
        }
        // What WCycle applied: the mean of the daily medians, read only.
        val luteal = cycle.phases.single { it.phase == CyclePhase.LUTEAL }
        assertEquals(0.85, assertNotNull(luteal.isfMult), 1e-9)
        assertEquals(1.08, assertNotNull(cycle.phases.single { it.phase == CyclePhase.MENSTRUATION }.isfMult), 1e-9)
    }

    @Test
    fun `one cycle gives no comparison`() {
        val phases = ConditionSamples.cyclePhases(28)
        val cycle = assertNotNull(ReportConditionFacts.cycle(dates(28), ConditionSamples.cycleDays(first, phases), wcycleOn))
        assertEquals(emptyList(), cycle.cycles)
        assertTrue(cycle.phases.all { it.stats.enough })
    }

    @Test
    fun `the clearest differences between phases become reading aids`() {
        val phases = ConditionSamples.cyclePhases(28)
        val days = ConditionSamples.cycleDays(first, phases)
        val report = ReportEngine.build(ReportPeriod.WEEKS_4, dates(28), days, emptyList(), wcycleOn)
        val inRange = report.highlights.filterIsInstance<Highlight.CyclePhaseInRange>().single()
        assertEquals(CyclePhase.LUTEAL, inRange.lowPhase)
        assertEquals(0.0, inRange.lowPercent, 1e-6)
        assertEquals(100.0, inRange.highPercent, 1e-6)
        val insulin = report.highlights.filterIsInstance<Highlight.CyclePhaseInsulin>().single()
        assertEquals(CyclePhase.LUTEAL, insulin.morePhase)
        assertEquals(34.0, insulin.moreUnits, 1e-6)
        assertEquals(26.0, insulin.lessUnits, 1e-6)
        assertTrue(report.highlights.none { it is Highlight.CyclePhaseHypos })
        // Under the minimum: no reading aid at all.
        val few = ReportEngine.build(ReportPeriod.WEEK_1, dates(4), days.take(4), emptyList(), wcycleOn)
        assertTrue(few.highlights.none { it.isCycleOrCondition })
    }

    @Test
    fun `the conditions section is hidden when nothing is declared or recorded`() {
        val days = dates(7).map { ConditionSamples.day(it, 120.0, ConditionSamples.hormonal(inflammation = VerneuilStatus.NONE, thyroid = ThyroidModuleStatus.EUTHYROID)) }
        assertNull(ReportConditionFacts.conditions(dates(7), days, ReportConditionsNow.NONE))
        // Endometriosis set now is enough to show the section, even with no record.
        val declared = assertNotNull(ReportConditionFacts.conditions(dates(7), days, ReportConditionsNow(endometriosisEnabled = true)))
        assertTrue(declared.declared.endometriosis)
        assertFalse(declared.showInflammation)
        assertFalse(declared.showThyroid)
    }

    @Test
    fun `hidradenitis days are grouped by status with steps and sleep`() {
        val days = dates(4).map { ConditionSamples.day(it, 220.0, ConditionSamples.hormonal(inflammation = VerneuilStatus.FLARE), steps = 3000, sleepMinutes = 300) } +
            dates(10).drop(4).map { ConditionSamples.day(it, 120.0, ConditionSamples.hormonal(inflammation = VerneuilStatus.NONE), steps = 9000, sleepMinutes = 450) }
        val conditions = assertNotNull(ReportConditionFacts.conditions(dates(10), days, ReportConditionsNow.NONE))
        assertTrue(conditions.showInflammation)
        assertEquals(listOf(VerneuilStatus.NONE, VerneuilStatus.FLARE), conditions.inflammation.map { it.status })
        val flare = conditions.inflammation.single { it.status == VerneuilStatus.FLARE }.stats
        assertEquals(4, flare.validDays)
        assertEquals(0.0, assertNotNull(flare.inRangePercent), 1e-6)
        assertEquals(3000.0, assertNotNull(flare.stepsPerDay), 1e-6)
        assertEquals(300.0, assertNotNull(flare.sleepMinutes), 1e-6)
        val aid = ReportConditionFacts.highlights(null, conditions).filterIsInstance<Highlight.InflammationInRange>().single()
        assertEquals(VerneuilStatus.FLARE, aid.status)
        assertEquals(100.0, aid.nonePercent, 1e-6)
    }

    @Test
    fun `declared illness days are compared with the other days`() {
        val days = dates(3).map { ConditionSamples.day(it, 200.0, null, illnessMinutes = 240) } +
            dates(8).drop(3).map { ConditionSamples.day(it, 120.0, null, illnessMinutes = 0) }
        val conditions = assertNotNull(ReportConditionFacts.conditions(dates(8), days, ReportConditionsNow(verneuil = VerneuilStatus.ACTIVE)))
        val illness = assertNotNull(conditions.illness)
        assertEquals(8, illness.daysRead)
        assertEquals(3, illness.illness.days)
        assertEquals(0.0, assertNotNull(illness.illness.inRangePercent), 1e-6)
        assertEquals(5, illness.other.days)
        // Hidradenitis is set now but nothing was recorded: the group says so.
        assertTrue(conditions.showInflammation)
        assertEquals(emptyList(), conditions.inflammation)
    }

    @Test
    fun `a stored day keeps its cycle block and a failed read is never final`() {
        val hormonal = ConditionSamples.hormonal(CyclePhase.OVULATION, VerneuilStatus.QUIESCENT, ThyroidModuleStatus.NORMALIZING, isf = 1.05, basal = 1.0, adjustedTicks = 100)
            .copy(maxCycleDay = 14, trackingMode = CycleTrackingMode.PERIMENOPAUSE, smbMultMedian = 1.0)
        val day = ConditionSamples.day(first, 120.0, hormonal)
        assertTrue(day.isFinal)
        val back = assertNotNull(DayAggregateJson.decode(DayAggregateJson.encode(day)))
        assertEquals(hormonal, back.hormonal)
        assertEquals(4, DayAggregate.SCHEMA_VERSION)
        val failed = day.copy(hormonalReadFailed = true)
        assertFalse(failed.isFinal)
        assertTrue(assertNotNull(DayAggregateJson.decode(DayAggregateJson.encode(failed))).hormonalReadFailed)
        // A day with no block reads back with none.
        assertNull(assertNotNull(DayAggregateJson.decode(DayAggregateJson.encode(day.copy(hormonal = null)))).hormonal)
    }

    @Test
    fun `a day with a long-acting contraceptive or in menopause has no phase`() {
        val larc = ConditionSamples.hormonal(CyclePhase.LUTEAL).copy(trackingMode = CycleTrackingMode.NO_MENSES_LARC)
        assertNull(larc.phase)
        assertFalse(larc.usesCycle)
        assertNull(ConditionSamples.hormonal(CyclePhase.LUTEAL).copy(trackingMode = CycleTrackingMode.MENOPAUSE).phase)
        assertEquals(CyclePhase.LUTEAL, ConditionSamples.hormonal(CyclePhase.LUTEAL).copy(trackingMode = CycleTrackingMode.FIXED_28).phase)
        // Not a phase, not a mixed day, and the section is not shown for it when WCycle is off now.
        val days = dates(5).map { ConditionSamples.day(it, 120.0, larc) }
        assertNull(ReportConditionFacts.cycle(dates(5), days, ReportConditionsNow.NONE))
        val cycle = assertNotNull(ReportConditionFacts.cycle(dates(5), days, wcycleOn))
        assertEquals(0, cycle.recordedDays)
        assertEquals(0, cycle.mixedDays)
    }

    @Test
    fun `a recorded day with no phase is never estimated`() {
        val days = dates(4).map { ConditionSamples.day(it, 120.0, ConditionSamples.hormonal(CyclePhase.UNKNOWN)) }
        val now = ReportConditionsNow(wcycleEnabled = true, estimatePhase = { CyclePhase.LUTEAL })
        val cycle = assertNotNull(ReportConditionFacts.cycle(dates(6), days, now))
        // Only the 2 days with no record at all get an estimate.
        assertEquals(2, cycle.estimatedDays)
    }

    @Test
    fun `a missed menstruation or a long gap starts a new cycle`() {
        fun recorded(offsets: List<Int>, phase: CyclePhase) = offsets.map { ConditionSamples.day(first.plus(DatePeriod(days = it)), 120.0, ConditionSamples.hormonal(phase)) }
        // Follicular then luteal, then follicular again with no menstruation in between: two cycles.
        val backwards = recorded(listOf(0, 1, 2), CyclePhase.FOLLICULAR) + recorded(listOf(3, 4, 5), CyclePhase.LUTEAL) +
            recorded(listOf(6, 7, 8), CyclePhase.FOLLICULAR)
        assertEquals(2, ReportConditionFacts.cycles(backwards).size)
        // The same phase on both sides of a gap of 20 days: two cycles too.
        val gap = recorded(listOf(0, 1, 2), CyclePhase.LUTEAL) + recorded(listOf(23, 24, 25), CyclePhase.LUTEAL)
        assertEquals(2, ReportConditionFacts.cycles(gap).size)
        // A short gap inside one phase stays one cycle.
        val short = recorded(listOf(0, 1, 2), CyclePhase.LUTEAL) + recorded(listOf(5, 6, 7), CyclePhase.LUTEAL)
        assertEquals(emptyList(), ReportConditionFacts.cycles(short))
    }

    @Test
    fun `a rebuilt day keeps the stored cycle block when the event stream no longer has it`() {
        val hormonal = ConditionSamples.hormonal(CyclePhase.LUTEAL)
        val stored = ConditionSamples.day(first, 120.0, hormonal)
        val rebuilt = ConditionSamples.day(first, 130.0, hormonal = null)
        assertEquals(hormonal, ReportDays.keepRecordedHormonal(stored, rebuilt).hormonal)
        assertEquals(rebuilt.glucose, ReportDays.keepRecordedHormonal(stored, rebuilt).glucose)
        // A new record wins, and nothing is kept for another day.
        val fresh = ConditionSamples.hormonal(CyclePhase.FOLLICULAR)
        assertEquals(fresh, ReportDays.keepRecordedHormonal(stored, rebuilt.copy(hormonal = fresh)).hormonal)
        val otherDay = ConditionSamples.day(first.plus(DatePeriod(days = 1)), 130.0, hormonal = null)
        assertNull(ReportDays.keepRecordedHormonal(stored, otherDay).hormonal)
        assertNull(ReportDays.keepRecordedHormonal(null, rebuilt).hormonal)
    }

    @Test
    fun `an unknown status name in a stored day is dropped and the day is kept`() {
        val day = ConditionSamples.day(first, 120.0, ConditionSamples.hormonal(CyclePhase.LUTEAL, VerneuilStatus.FLARE))
        val line = DayAggregateJson.encode(day).replace("\"FLARE\"", "\"RENAMED\"")
        val back = assertNotNull(DayAggregateJson.decode(line))
        assertEquals(CyclePhase.LUTEAL, back.hormonal?.phase)
        assertEquals(emptyMap(), back.hormonal?.inflammationTicks)
    }

    @Test
    fun `the app scoped fallback file is read when the shared file does not exist`() = runTest {
        val storage = InMemoryAimiStorage()
        val start = DayAggregator.dayBounds(first, ConditionSamples.zone).startMs
        val lines = (0 until 288).joinToString("\n") { i -> """{"timestamp":${start + i * DayHormonal.SLOT_MS},"cycle_phase":"OVULATION"}""" }
        storage.writeText(storage.fallbackFile(EventStreamReportHormonalSource.EVENT_FILE), lines + "\n")
        val day = EventStreamReportHormonalSource(storage).day(first, ConditionSamples.zone, nowMs = start)
        assertEquals(CyclePhase.OVULATION, day.hormonal?.phase)
    }
}
