// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.enrich

import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.HOUR
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.MINUTE
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.TICK
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.facts
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.flatProfile
import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.history
import app.aaps.plugins.aimilearning.history.BolusEntry
import app.aaps.plugins.aimilearning.history.CarbsEntry
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.RunningModeEntry
import app.aaps.plugins.aimilearning.history.TempBasalEntry
import app.aaps.plugins.aimilearning.history.TempTargetEntry
import app.aaps.plugins.aimilearning.history.TherapyEventEntry
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SampleFiltersTest {

    private fun exclusion(
        f: SampleFacts = facts(),
        h: TreatmentHistory = history(),
        tddUncomputable: Boolean = false,
        tddDivergent: Boolean = false,
    ) = SampleFilters.apply(f, h, tddUncomputable, tddDivergent).exclusionFlags

    private fun regime(f: SampleFacts = facts(), h: TreatmentHistory = history()) = SampleFilters.apply(f, h, false, false).regimeFlags

    private fun te(offsetMs: Long, kind: TherapyEventEntry.Kind) = TherapyEventEntry(TICK + offsetMs, kind)

    @Test
    fun a_clean_tick_has_no_flag() {
        val r = SampleFilters.apply(facts(), history(), tddUncomputable = false, tddDivergent = false)
        assertEquals(0, r.exclusionFlags)
        assertEquals(0, r.regimeFlags)
        assertEquals(0.4, r.labelSmbU)
    }

    @Test
    fun f1_unknown_delta() {
        assertEquals(ExclusionFlags.F1_CGM_GAP, exclusion(facts(deltaMgdl5m = null)))
        assertEquals(ExclusionFlags.F1_CGM_GAP, exclusion(facts(shortAvgDeltaMgdl5m = null)))
        assertEquals(ExclusionFlags.F1_CGM_GAP, exclusion(facts(longAvgDeltaMgdl5m = null)))
    }

    @Test
    fun f1_no_reading_within_ten_minutes() {
        val far = listOf(GlucoseEntry(TICK - 11 * MINUTE, 120.0), GlucoseEntry(TICK + 11 * MINUTE, 120.0))
        assertEquals(ExclusionFlags.F1_CGM_GAP, exclusion(h = history(glucose = far)))
        val near = listOf(GlucoseEntry(TICK - 10 * MINUTE, 120.0), GlucoseEntry(TICK + 5 * MINUTE, 120.0))
        assertEquals(0, exclusion(h = history(glucose = near)))
    }

    @Test
    fun f1_more_than_twenty_minutes_between_the_readings_around_the_tick() {
        val gap = listOf(GlucoseEntry(TICK - 5 * MINUTE, 120.0), GlucoseEntry(TICK + 16 * MINUTE, 120.0))
        assertEquals(ExclusionFlags.F1_CGM_GAP, exclusion(h = history(glucose = gap)))
        val ok = listOf(GlucoseEntry(TICK - 5 * MINUTE, 120.0), GlucoseEntry(TICK + 15 * MINUTE, 120.0))
        assertEquals(0, exclusion(h = history(glucose = ok)))
    }

    @Test
    fun f2_no_outcome() {
        assertEquals(ExclusionFlags.F2_NO_OUTCOME, exclusion(facts(outcomeBg30Mgdl = null)))
    }

    @Test
    fun f4_running_mode_that_stops_the_loop() {
        val open = RunningModeEntry(TICK - HOUR, 0, stopsClosedLoop = true)
        assertEquals(ExclusionFlags.F4_OPEN_LOOP_OR_SUSPENDED, exclusion(h = history(runningModes = listOf(open))))
        val closed = RunningModeEntry(TICK - HOUR, 0, stopsClosedLoop = false)
        assertEquals(0, exclusion(h = history(runningModes = listOf(closed))))
        // A suspend that has ended proves nothing at the tick.
        val endedSuspend = RunningModeEntry(TICK - HOUR, 30 * MINUTE, stopsClosedLoop = true)
        assertEquals(0, exclusion(h = history(runningModes = listOf(closed, endedSuspend))))
    }

    @Test
    fun f4_pump_suspend_temp_basal() {
        val suspend = TempBasalEntry(TICK - 10 * MINUTE, HOUR, 0.0, isAbsolute = true, isPumpSuspend = true)
        assertEquals(ExclusionFlags.F4_OPEN_LOOP_OR_SUSPENDED, exclusion(h = history(tempBasals = listOf(suspend))))
        val zeroTemp = TempBasalEntry(TICK - 10 * MINUTE, HOUR, 0.0, isAbsolute = true, isPumpSuspend = false)
        assertEquals(0, exclusion(h = history(tempBasals = listOf(zeroTemp))))
    }

    @Test
    fun f4_no_running_mode_record_proves_nothing() {
        assertEquals(0, exclusion(h = history(runningModes = emptyList())))
    }

    @Test
    fun f5_either_branch() {
        assertEquals(ExclusionFlags.F5_TDD, exclusion(tddUncomputable = true))
        assertEquals(ExclusionFlags.F5_TDD, exclusion(tddDivergent = true))
    }

    @Test
    fun f6_smb_shadow_bounds_are_strict() {
        fun withSmbAt(offsetMs: Long, interval: Int? = 3, kind: BolusEntry.Kind = BolusEntry.Kind.SMB) =
            exclusion(facts(smbIntervalMin = interval), history(boluses = listOf(BolusEntry(TICK + offsetMs, 0.2, kind))))

        assertEquals(ExclusionFlags.F6_SMB_SHADOW, withSmbAt(-2 * MINUTE))
        assertEquals(0, withSmbAt(-3 * MINUTE)) // tick - interval is outside the shadow
        assertEquals(0, withSmbAt(0)) // the SMB of the tick itself
        assertEquals(0, withSmbAt(-1 * MINUTE, kind = BolusEntry.Kind.NORMAL))
        assertEquals(ExclusionFlags.F6_SMB_SHADOW, withSmbAt(-4 * MINUTE, interval = 5))
        assertEquals(ExclusionFlags.F6_SMB_SHADOW, withSmbAt(-2 * MINUTE, interval = null)) // default 3 min
        assertEquals(0, withSmbAt(-4 * MINUTE, interval = null))
    }

    @Test
    fun f8_bg_range() {
        assertEquals(ExclusionFlags.F8_BG_RANGE, exclusion(facts(bgMgdl = 39.9)))
        assertEquals(ExclusionFlags.F8_BG_RANGE, exclusion(facts(bgMgdl = 400.1)))
        assertEquals(0, exclusion(facts(bgMgdl = 40.0)))
        assertEquals(0, exclusion(facts(bgMgdl = 400.0)))
    }

    @Test
    fun f9_aberrant_label_is_removed_never_cut() {
        for (bad in listOf(15.1, -0.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            val r = SampleFilters.apply(facts(labelSmbU = bad), history(), false, false)
            assertEquals(ExclusionFlags.F9_LABEL_ABERRANT, r.exclusionFlags)
            assertNull(r.labelSmbU)
        }
        assertEquals(0, exclusion(facts(labelSmbU = 15.0)))
        assertEquals(0, exclusion(facts(labelSmbU = null))) // unknown is not aberrant
    }

    @Test
    fun f10_sensor_warmup() {
        assertEquals(ExclusionFlags.F10_SENSOR_WARMUP, exclusion(h = history(therapyEvents = listOf(te(-29 * MINUTE, TherapyEventEntry.Kind.SENSOR_STARTED)))))
        assertEquals(ExclusionFlags.F10_SENSOR_WARMUP, exclusion(h = history(therapyEvents = listOf(te(0, TherapyEventEntry.Kind.SENSOR_CHANGE)))))
        // 30 min before is outside (tick - 30 min, tick]; it only marks the regime.
        val atLimit = SampleFilters.apply(facts(), history(therapyEvents = listOf(te(-30 * MINUTE, TherapyEventEntry.Kind.SENSOR_STARTED))), false, false)
        assertEquals(0, atLimit.exclusionFlags)
        assertEquals(RegimeFlags.SENSOR_EVENT_NEAR, atLimit.regimeFlags)
        // A sensor stop is no warm-up.
        assertEquals(0, exclusion(h = history(therapyEvents = listOf(te(-5 * MINUTE, TherapyEventEntry.Kind.SENSOR_STOPPED)))))
    }

    @Test
    fun f11_label_window_disturbed() {
        val w = ExclusionFlags.F11_LABEL_WINDOW_DISTURBED
        assertEquals(w, exclusion(h = history(carbs = listOf(CarbsEntry(TICK + 30 * MINUTE, 10.0)))))
        assertEquals(w, exclusion(h = history(boluses = listOf(BolusEntry(TICK + 10 * MINUTE, 2.0, BolusEntry.Kind.NORMAL)))))
        assertEquals(w, exclusion(h = history(tempTargets = listOf(TempTargetEntry(TICK + 5 * MINUTE, HOUR)))))
        // Not in (tick, tick + 30 min], or not a disturbance.
        assertEquals(0, exclusion(h = history(carbs = listOf(CarbsEntry(TICK + 31 * MINUTE, 10.0)))))
        assertEquals(0, exclusion(h = history(carbs = listOf(CarbsEntry(TICK + 10 * MINUTE, 0.0)))))
        assertEquals(0, exclusion(h = history(boluses = listOf(BolusEntry(TICK + 10 * MINUTE, 0.3, BolusEntry.Kind.SMB)))))
        assertEquals(0, exclusion(h = history(tempTargets = listOf(TempTargetEntry(TICK + 5 * MINUTE, 0)))))
    }

    @Test
    fun several_filters_set_several_bits() {
        assertEquals(
            ExclusionFlags.F2_NO_OUTCOME or ExclusionFlags.F8_BG_RANGE,
            exclusion(facts(outcomeBg30Mgdl = null, bgMgdl = 401.0)),
        )
    }

    @Test
    fun regime_profile_switch_near() {
        assertEquals(RegimeFlags.PROFILE_SWITCH_NEAR, regime(h = history(profiles = listOf(flatProfile(), flatProfile(from = TICK + 30 * MINUTE)))))
        assertEquals(RegimeFlags.PROFILE_SWITCH_NEAR, regime(h = history(profiles = listOf(flatProfile(), flatProfile(from = TICK - 30 * MINUTE)))))
        assertEquals(0, regime(h = history(profiles = listOf(flatProfile(), flatProfile(from = TICK + 31 * MINUTE)))))
    }

    @Test
    fun regime_pump_and_sensor_events_near() {
        assertEquals(RegimeFlags.PUMP_EVENT_NEAR, regime(h = history(therapyEvents = listOf(te(-30 * MINUTE, TherapyEventEntry.Kind.CANNULA_CHANGE)))))
        assertEquals(RegimeFlags.PUMP_EVENT_NEAR, regime(h = history(therapyEvents = listOf(te(20 * MINUTE, TherapyEventEntry.Kind.OCCLUSION)))))
        assertEquals(RegimeFlags.SENSOR_EVENT_NEAR, regime(h = history(therapyEvents = listOf(te(30 * MINUTE, TherapyEventEntry.Kind.SENSOR_STOPPED)))))
        assertEquals(0, regime(h = history(therapyEvents = listOf(te(31 * MINUTE, TherapyEventEntry.Kind.INSULIN_CHANGE)))))
    }

    @Test
    fun regime_temp_target_active() {
        assertEquals(RegimeFlags.TEMP_TARGET_ACTIVE, regime(h = history(tempTargets = listOf(TempTargetEntry(TICK - 10 * MINUTE, HOUR)))))
        assertEquals(0, regime(h = history(tempTargets = listOf(TempTargetEntry(TICK - 2 * HOUR, HOUR)))))
    }

    @Test
    fun f7_iob_saturation_is_a_mark_not_an_exclusion() {
        val f = facts(iobU = 5.96, maxIobU = 6.0, labelSmbU = 0.0, baselineSmbU = 0.3)
        val r = SampleFilters.apply(f, history(), false, false)
        assertEquals(RegimeFlags.IOB_SATURATION_SUSPECTED, r.regimeFlags)
        assertEquals(0, r.exclusionFlags)
        assertEquals(0, regime(facts(iobU = 5.96, maxIobU = 6.0, labelSmbU = 0.1, baselineSmbU = 0.3)))
        assertEquals(0, regime(facts(iobU = 5.9, maxIobU = 6.0, labelSmbU = 0.0, baselineSmbU = 0.3)))
        assertEquals(0, regime(facts(iobU = 5.96, maxIobU = null, labelSmbU = 0.0, baselineSmbU = 0.3)))
    }

    @Test
    fun f7_smb_saturation_is_a_mark_not_an_exclusion() {
        val r = SampleFilters.apply(facts(baselineSmbU = 2.0, labelSmbU = 1.0, adjustmentCapU = 0.05), history(), false, false)
        assertEquals(RegimeFlags.SMB_SATURATION_SUSPECTED, r.regimeFlags)
        assertEquals(0, r.exclusionFlags)
        assertEquals(0, regime(facts(baselineSmbU = 2.0, labelSmbU = 0.9, adjustmentCapU = 0.05)))
        assertEquals(0, regime(facts(baselineSmbU = 1.04, labelSmbU = 1.0, adjustmentCapU = 0.05)))
    }
}
