// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.COB_CURVE
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.IOB_CURVE
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.MINUTE
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.TICK
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.UAM_CURVE
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.history
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.run
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.smbResult
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SmbRunReaderTest {

    private fun rebuilt(r: StoredApsRun, h: TreatmentHistory = history()): RebuiltTick =
        (SmbRunReader.read(r, h) as ReadResult.Rebuilt).tick

    @Test
    fun a_complete_run_is_rebuilt_with_every_value() {
        val t = rebuilt(run())
        assertEquals("OPENAPS_SMB", t.hostId)
        assertEquals(120.0, t.bgMgdl)
        assertEquals(TICK - MINUTE, t.bgTimestampMs)
        assertEquals(2.0, t.deltaMgdl5m)
        assertEquals(1.5, t.shortAvgDeltaMgdl5m)
        assertEquals(1.0, t.longAvgDeltaMgdl5m)
        assertFalse(t.deltasRecalculated)
        assertEquals(1.2, t.iobU)
        assertEquals(8.0, t.cobG)
        assertEquals(100.0, t.targetBgMgdl)
        // round(50 / 1.25, 1), as DetermineBasalSMB.
        assertEquals(40.0, t.sensUsedMgdlPerU)
        assertEquals(1.25, t.sensitivityRatio)
        assertEquals(50.0, t.profileIsfMgdlPerU)
        assertEquals(10.0, t.profileIcGPerU)
        assertEquals(1.0, t.profileBasalUPerH)
        assertEquals(5.0, t.insulinEndHours)
        assertEquals(6.0, t.maxIobU)
        assertEquals(3, t.smbIntervalMin)
        assertEquals(144.0, t.eventualBgMgdl)
        assertEquals(RebuiltPredCurve.IOB, t.predCurve)
        assertEquals(136.0, t.predBg30Mgdl)
        // The exact host baseline: insulinReq 0.6 / 2.
        assertEquals(0.3, t.baselineSmbU!!, 1e-12)
        assertEquals(TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION, t.baselineFormulaVersion)
        assertEquals(0.05, t.adjustmentCapU!!, 1e-9)
        assertEquals(RebuiltMlUse.None, t.mlUse)
        assertEquals(0.3, t.labelSmbU)
        assertTrue(t.labelPresent)
        assertEquals(126.0, t.outcomeBg30Mgdl)
        assertEquals(TICK + 30 * MINUTE, t.outcomeTimestampMs)
        assertEquals(12, t.hourOfDay)
        assertEquals(1, t.isWeekend)
    }

    @Test
    fun cob_end_equal_to_eventual_gives_the_cob_curve() {
        val t = rebuilt(run(result = smbResult(eventual = "180.0", predBGs = """{"IOB":$IOB_CURVE,"COB":$COB_CURVE,"UAM":$UAM_CURVE}""")))
        assertEquals(RebuiltPredCurve.COB, t.predCurve)
        assertEquals(147.0, t.predBg30Mgdl)
    }

    @Test
    fun uam_end_equal_to_eventual_gives_the_uam_curve() {
        // eventualBG is the max of the three terms (DetermineBasalSMB), so in a real run the COB end
        // cannot be above it. The shared COB fixture ends at 180: here it ends below 170.
        val cobTo160 = "[120,124,128,132,137,142,147,152,156,158,159,160,160]"
        val t = rebuilt(run(result = smbResult(eventual = "170.0", predBGs = """{"IOB":$IOB_CURVE,"COB":$cobTo160,"UAM":$UAM_CURVE}""")))
        assertEquals(RebuiltPredCurve.UAM, t.predCurve)
        assertEquals(139.0, t.predBg30Mgdl)
    }

    @Test
    fun cob_and_uam_ends_equal_the_live_order_gives_cob() {
        val uamTo180 = "[120,123,126,129,132,135,139,142,145,148,150,152,180]"
        val t = rebuilt(run(result = smbResult(eventual = "180.0", predBGs = """{"IOB":$IOB_CURVE,"COB":$COB_CURVE,"UAM":$uamTo180}""")))
        assertEquals(RebuiltPredCurve.COB, t.predCurve)
    }

    @Test
    fun a_curve_shorter_than_7_points_gives_no_prediction() {
        val t = rebuilt(run(result = smbResult(predBGs = """{"IOB":[120,121,122]}""")))
        assertNull(t.predBg30Mgdl)
    }

    @Test
    fun no_prediction_curves_gives_no_prediction_and_no_curve() {
        val t = rebuilt(run(result = smbResult(predBGs = "null")))
        assertNull(t.predBg30Mgdl)
        assertNull(t.predCurve)
    }

    @Test
    fun dyn_isf_reads_the_dosing_sensitivity_from_the_reason() {
        val t = rebuilt(run(result = smbResult(dynIsf = true, reason = "COB: 0; Dosing sensitivity: 42.3 using current BG; insulinReq 0.6. ")))
        assertEquals(42.3, t.sensUsedMgdlPerU)
    }

    @Test
    fun dyn_isf_without_the_text_gives_no_isf_but_keeps_the_exact_baseline() {
        // The host baseline does not need the ISF: it is insulinReq / 2.
        val t = rebuilt(run(result = smbResult(dynIsf = true, reason = "COB: 0; insulinReq 0.6. ")))
        assertNull(t.sensUsedMgdlPerU)
        assertEquals(0.3, t.baselineSmbU!!, 1e-12)
    }

    @Test
    fun missing_result_json_is_a_rejected_row() {
        assertEquals(ReadResult.Rejected(RejectReason.NO_RESULT_JSON), SmbRunReader.read(run(result = null), history()))
        assertEquals(ReadResult.Rejected(RejectReason.NO_RESULT_JSON), SmbRunReader.read(run(result = "{\"cut"), history()))
    }

    @Test
    fun no_bg_anywhere_is_a_rejected_row() {
        val noBg = """{"runningDynamicIsf":false,"eventualBG":140.0}"""
        assertEquals(ReadResult.Rejected(RejectReason.NO_BG), SmbRunReader.read(run(result = noBg, status = null), history(readings = emptyList())))
    }

    @Test
    fun a_run_that_reached_its_decision_without_units_decided_no_smb() {
        // DetermineBasalSMB writes units only when it gives an SMB.
        val t = rebuilt(run(result = smbResult(units = null)))
        assertEquals(0.0, t.labelSmbU)
        assertTrue(t.labelPresent)
    }

    @Test
    fun a_run_that_stopped_early_without_units_has_an_absent_label() {
        val t = rebuilt(run(result = smbResult(units = null, predBGs = "null")))
        assertNull(t.labelSmbU)
        assertFalse(t.labelPresent)
    }

    @Test
    fun units_zero_is_a_real_zero_label() {
        assertEquals(0.0, rebuilt(run(result = smbResult(units = "0.0"))).labelSmbU)
    }

    @Test
    fun a_nan_label_is_kept_for_filter_f9() {
        assertTrue(rebuilt(run(result = smbResult(units = "NaN"))).labelSmbU!!.isNaN())
    }

    @Test
    fun a_status_without_delta_means_the_default_zero() {
        val t = rebuilt(run(status = """{"glucose":120.0,"date":${TICK - MINUTE}}"""))
        assertEquals(0.0, t.deltaMgdl5m)
        assertEquals(0.0, t.shortAvgDeltaMgdl5m)
        assertFalse(t.deltasRecalculated)
    }

    @Test
    fun no_status_gives_deltas_computed_from_the_readings() {
        val t = rebuilt(run(status = null))
        assertTrue(t.deltasRecalculated)
        // Readings rise 1 mg/dL per 5 min.
        assertEquals(1.0, t.deltaMgdl5m!!, 1e-9)
        assertEquals(1.0, t.shortAvgDeltaMgdl5m!!, 1e-9)
        assertEquals(1.0, t.longAvgDeltaMgdl5m!!, 1e-9)
        assertEquals(TICK, t.bgTimestampMs)
    }

    @Test
    fun missing_iob_and_meal_objects_fall_back_to_the_result() {
        val t = rebuilt(run(iob = null, meal = null))
        assertEquals(1.5, t.iobU)
        assertEquals(10.0, t.cobG)
    }

    @Test
    fun no_reading_in_the_outcome_window_gives_no_outcome() {
        val before = (-12..3).map { GlucoseEntry(TICK + it * 5 * MINUTE, 120.0) }
        val t = rebuilt(run(), history(readings = before))
        assertNull(t.outcomeBg30Mgdl)
        assertNull(t.outcomeTimestampMs)
    }

    @Test
    fun the_outcome_is_the_reading_nearest_30_min_and_the_earlier_on_a_tie() {
        val readings = listOf(GlucoseEntry(TICK + 27 * MINUTE, 101.0), GlucoseEntry(TICK + 33 * MINUTE, 102.0))
        val t = rebuilt(run(), history(readings = readings))
        assertEquals(101.0, t.outcomeBg30Mgdl)
    }

    @Test
    fun the_smb_interval_is_bounded_like_the_host() {
        val profile = BootstrapFixtures.SMB_PROFILE.replace("\"SMBInterval\":3", "\"SMBInterval\":15")
        assertEquals(10, rebuilt(run(profile = profile)).smbIntervalMin)
    }

    @Test
    fun the_proxy_baseline_is_never_negative() {
        assertEquals(0.0, HostRunReader.proxyBaseline(80.0, 100.0, 40.0))
        assertNull(HostRunReader.proxyBaseline(80.0, 100.0, 0.0))
    }
}
