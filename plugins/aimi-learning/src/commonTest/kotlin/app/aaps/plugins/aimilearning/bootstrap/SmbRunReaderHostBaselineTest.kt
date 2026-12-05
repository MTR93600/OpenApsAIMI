// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.COB_CURVE
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.IOB_CURVE
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.TICK
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.UAM_CURVE
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.history
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.run
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.smbResult
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The exact host baseline (version 1), the tie rule of the prediction curve and the ML marks of
 * [SmbRunReader]. Every JSON is synthetic.
 */
class SmbRunReaderHostBaselineTest {

    private fun rebuilt(r: StoredApsRun): RebuiltTick = (SmbRunReader.read(r, history()) as ReadResult.Rebuilt).tick

    private fun rejected(r: StoredApsRun): RejectReason = (SmbRunReader.read(r, history()) as ReadResult.Rejected).reason

    private fun status(delta: Double) = """{"glucose":120.0,"delta":$delta,"shortAvgDelta":$delta,"longAvgDelta":$delta,"date":${TICK - 60_000L}}"""

    private val allCurves = """{"IOB":$IOB_CURVE,"COB":$COB_CURVE,"UAM":$UAM_CURVE}"""

    // Baseline

    @Test
    fun the_smb_block_mark_gives_half_of_the_stored_insulin_req() {
        val t = rebuilt(run(result = smbResult(insulinReq = "0.75", reason = "Eventual BG 144 >= 120;  insulinReq 0.75. Microbolusing 0.35U. ")))
        assertEquals(0.375, t.baselineSmbU)
        assertEquals(TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION, t.baselineFormulaVersion)
    }

    @Test
    fun a_mark_followed_by_a_semicolon_is_read() {
        val t = rebuilt(run(result = smbResult(reason = "x; insulinReq 0.6; maxBolus 0.5; setting 30m low temp of 0.0U/h. ")))
        assertEquals(0.3, t.baselineSmbU)
    }

    @Test
    fun no_smb_block_mark_means_the_host_sent_zero() {
        // insulinReq is stored also when SMB is off or BG is under the threshold: the block was not reached.
        val t = rebuilt(run(result = smbResult(insulinReq = "0.6", reason = "Eventual BG 144 >= 120, no temp, setting 1.6U/hr. ")))
        assertEquals(0.0, t.baselineSmbU)
        assertEquals(TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION, t.baselineFormulaVersion)
        assertEquals(0.0, t.adjustmentCapU)
    }

    @Test
    fun the_temp_basal_text_about_insulin_req_is_not_the_mark() {
        val t = rebuilt(run(result = smbResult(reason = "30m@2.00 > 2 * insulinReq. Setting temp basal of 1.2U/hr. ")))
        assertEquals(0.0, t.baselineSmbU)
    }

    @Test
    fun a_negative_insulin_req_in_the_block_means_zero() {
        val t = rebuilt(run(result = smbResult(insulinReq = "-0.2", units = null, reason = "x insulinReq -0.2. ")))
        assertEquals(0.0, t.baselineSmbU)
    }

    @Test
    fun a_run_that_stopped_early_has_a_zero_baseline() {
        val t = rebuilt(run(result = smbResult(insulinReq = null, units = null, predBGs = "null", reason = "CGM is calibrating, in ??? state, or noise is high")))
        assertEquals(0.0, t.baselineSmbU)
    }

    @Test
    fun a_mark_that_does_not_match_the_stored_value_is_rejected() {
        assertEquals(RejectReason.NO_EXACT_HOST_BASELINE, rejected(run(result = smbResult(insulinReq = "0.61", reason = "x insulinReq 0.6. "))))
    }

    @Test
    fun the_mark_written_twice_is_rejected() {
        assertEquals(RejectReason.NO_EXACT_HOST_BASELINE, rejected(run(result = smbResult(reason = "x insulinReq 0.6. y insulinReq 0.6. "))))
    }

    @Test
    fun a_mark_without_a_stored_insulin_req_is_rejected() {
        assertEquals(RejectReason.NO_EXACT_HOST_BASELINE, rejected(run(result = smbResult(insulinReq = null))))
        assertEquals(RejectReason.NO_EXACT_HOST_BASELINE, rejected(run(result = smbResult(insulinReq = "NaN", reason = "x insulinReq NaN. "))))
    }

    @Test
    fun no_reason_or_a_blank_reason_is_rejected() {
        assertEquals(RejectReason.NO_EXACT_HOST_BASELINE, rejected(run(result = smbResult(reason = null))))
        assertEquals(RejectReason.NO_EXACT_HOST_BASELINE, rejected(run(result = smbResult(reason = "  "))))
    }

    @Test
    fun a_missing_bg_is_still_counted_as_no_bg_first() {
        val noBg = """{"runningDynamicIsf":false,"eventualBG":140.0}"""
        assertEquals(RejectReason.NO_BG, (SmbRunReader.read(run(result = noBg, status = null), history(readings = emptyList())) as ReadResult.Rejected).reason)
    }

    // Prediction curve on a tie

    @Test
    fun iob_term_equal_to_the_cob_end_gives_the_iob_curve() {
        // IOB 0: naive 120. Deltas 10: deviation 60. IOB term 180 = COB end = eventualBG.
        val t = rebuilt(run(result = smbResult(eventual = "180.0", predBGs = allCurves), status = status(10.0), iob = """[{"iob":0.0}]"""))
        assertEquals(RebuiltPredCurve.IOB, t.predCurve)
        assertEquals(136.0, t.predBg30Mgdl)
    }

    @Test
    fun iob_term_below_the_cob_end_gives_the_cob_curve() {
        // Deltas 9: deviation 54, IOB term 174 < 180.
        val t = rebuilt(run(result = smbResult(eventual = "180.0", predBGs = allCurves), status = status(9.0), iob = """[{"iob":0.0}]"""))
        assertEquals(RebuiltPredCurve.COB, t.predCurve)
        assertEquals(147.0, t.predBg30Mgdl)
    }

    @Test
    fun iob_term_equal_to_the_uam_end_gives_the_iob_curve() {
        // IOB 1.0 with ISF round(50 / 1.25, 1) = 40: naive 80. Deltas 15: deviation 90. IOB term 170 = UAM end.
        val iobAndUam = """{"IOB":$IOB_CURVE,"UAM":$UAM_CURVE}"""
        val t = rebuilt(run(result = smbResult(eventual = "170.0", predBGs = iobAndUam), status = status(15.0), iob = """[{"iob":1.0}]"""))
        assertEquals(RebuiltPredCurve.IOB, t.predCurve)
        assertEquals(136.0, t.predBg30Mgdl)
    }

    @Test
    fun a_tie_without_the_iob_inputs_gives_no_prediction() {
        val t = rebuilt(run(result = smbResult(eventual = "180.0", predBGs = allCurves), iob = null))
        assertNull(t.predCurve)
        assertNull(t.predBg30Mgdl)
    }

    @Test
    fun an_iob_term_above_eventual_bg_gives_no_prediction() {
        // Deltas 20: IOB term 240, which eventualBG 180 cannot be under.
        val t = rebuilt(run(result = smbResult(eventual = "180.0", predBGs = allCurves), status = status(20.0), iob = """[{"iob":0.0}]"""))
        assertNull(t.predCurve)
        assertNull(t.predBg30Mgdl)
    }

    @Test
    fun the_iob_term_follows_the_deviation_fallbacks_of_oref() {
        // minDelta -5 gives -30, minAvgDelta -2 gives -12, longAvgDelta 1 gives 6.
        val term = SmbRunReader.iobTermEventualBg(120.0, -5.0, -2.0, 1.0, iobU = 0.0, activity = 0.0, sens = 40.0, profileSens = 50.0, dynIsf = false)
        assertEquals(126.0, term)
    }

    @Test
    fun the_iob_term_uses_insulin_activity_and_the_dyn_isf() {
        // bgi = round(-0.01 * 45 * 5, 2) = -2.25, deviation = round(6 * 5.25) = 32, naive = 120 - 45 = 75.
        val term = SmbRunReader.iobTermEventualBg(120.0, 3.0, 3.0, 3.0, iobU = 1.0, activity = 0.01, sens = 45.0, profileSens = 50.0, dynIsf = true)
        assertEquals(107.0, term)
    }

    @Test
    fun a_negative_iob_without_dyn_isf_uses_the_smaller_isf() {
        val oref = SmbRunReader.iobTermEventualBg(120.0, 0.0, 0.0, 0.0, iobU = -1.0, activity = 0.0, sens = 60.0, profileSens = 50.0, dynIsf = false)
        assertEquals(170.0, oref)
        val dyn = SmbRunReader.iobTermEventualBg(120.0, 0.0, 0.0, 0.0, iobU = -1.0, activity = 0.0, sens = 60.0, profileSens = 50.0, dynIsf = true)
        assertEquals(180.0, dyn)
    }

    @Test
    fun the_winning_curve_needs_the_iob_term_only_on_a_tie() {
        assertEquals(RebuiltPredCurve.IOB, SmbRunReader.winningCurve(150.0, 140.0, 145.0) { error("not needed") })
        assertEquals(RebuiltPredCurve.COB, SmbRunReader.winningCurve(150.0, 150.0, 150.0) { 120.0 })
        assertEquals(RebuiltPredCurve.UAM, SmbRunReader.winningCurve(150.0, 140.0, 150.0) { 120.0 })
    }

    // ML marks

    @Test
    fun an_applied_adjustment_in_the_log_marks_the_row_as_ml_decided() {
        val log = """["CR:10.0","ML: SMB before caps 0.3 U + 0.04 U (cap 0.05 U, model smb-test-1)"]"""
        val t = rebuilt(run(result = smbResult(consoleError = log)))
        assertEquals(RebuiltMlUse.Applied(adjustmentU = 0.04, modelId = "smb-test-1"), t.mlUse)
        // The baseline stays the host baseline, before the adjustment.
        assertEquals(0.3, t.baselineSmbU)
    }

    @Test
    fun an_unreadable_ml_line_is_applied_with_an_unknown_adjustment() {
        val t = rebuilt(run(result = smbResult(consoleError = """["ML: SMB before caps broken"]""")))
        assertEquals(RebuiltMlUse.Applied(adjustmentU = null, modelId = null), t.mlUse)
    }

    @Test
    fun an_ignored_answer_is_not_an_ml_decision() {
        val t = rebuilt(run(result = smbResult(consoleError = """["ML: adjustment 0.2 U ignored (cap 0.2 U above 0.15 U)"]""")))
        assertEquals(RebuiltMlUse.None, t.mlUse)
    }

    @Test
    fun no_console_log_in_the_smb_block_is_unknown() {
        assertEquals(RebuiltMlUse.Unknown, rebuilt(run(result = smbResult(consoleError = null))).mlUse)
    }

    @Test
    fun no_console_log_outside_the_smb_block_is_no_ml_use() {
        val t = rebuilt(run(result = smbResult(consoleError = null, reason = "Eventual BG 144 >= 120, no temp, setting 1.6U/hr. ")))
        assertEquals(RebuiltMlUse.None, t.mlUse)
    }
}
