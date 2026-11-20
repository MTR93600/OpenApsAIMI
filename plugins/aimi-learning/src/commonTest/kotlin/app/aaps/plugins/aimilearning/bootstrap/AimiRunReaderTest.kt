// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.history
import app.aaps.plugins.aimilearning.bootstrap.BootstrapFixtures.run
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AimiRunReaderTest {

    /** The scenario curve, 49 points would be stored; 13 are enough here. +30 min (index 6) is 141, end 172. */
    private val uam = "[120,124,128,131,135,138,141,145,150,155,160,166,172]"

    private val authority = "PRED_AUTHORITY: src=SCENARIO_UPLIFT predT=110 evT=172 pkpd=150 best=172 mealSupp=false uplift=true lead [FINAL]"
    private val snapshot = "DOSE_TERMINAL_SNAPSHOT: ev=172 minPred=110 src=SCENARIO_UPLIFT auth=true clamp=false plateauLift=false curves=true [FINAL]"

    private fun aimiResult(eventual: String = "172.6", log: List<String> = listOf(authority, snapshot), curve: String = uam): String {
        val logJson = log.joinToString(",") { "\"$it\"" }
        return """{"algorithm":"AIMI","runningDynamicIsf":false,"bg":120.0,"eventualBG":$eventual,"targetBG":100.0,"units":0.2,""" +
            """"variable_sens":48.0,"sensitivityRatio":1.0,"predBGs":{"IOB":[120,118],"UAM":$curve},"consoleLog":[$logJson]}"""
    }

    private fun read(result: String): RebuiltTick =
        (AimiRunReader.read(run(algorithm = "AIMI", result = result), history()) as ReadResult.Rebuilt).tick

    @Test
    fun a_proven_scenario_run_gives_the_uam_point_at_30_min() {
        val t = read(aimiResult())
        assertEquals("AIMI", t.hostId)
        assertEquals(141.0, t.predBg30Mgdl)
        assertEquals(RebuiltPredCurve.HOST_DEFINED, t.predCurve)
        assertEquals(48.0, t.sensUsedMgdlPerU)
    }

    @Test
    fun the_curve_is_host_defined_even_without_a_prediction() {
        val t = read(aimiResult(log = emptyList()))
        assertNull(t.predBg30Mgdl)
        assertEquals(RebuiltPredCurve.HOST_DEFINED, t.predCurve)
    }

    @Test
    fun clamp_reconcile_gives_no_prediction() {
        assertNull(read(aimiResult(log = listOf(authority, snapshot.replace("clamp=false", "clamp=true(LIFT)")))).predBg30Mgdl)
    }

    @Test
    fun plateau_lift_gives_no_prediction() {
        assertNull(read(aimiResult(log = listOf(authority, snapshot.replace("plateauLift=false", "plateauLift=true")))).predBg30Mgdl)
    }

    @Test
    fun curves_not_remapped_means_the_hybrid_won_and_gives_no_prediction() {
        assertNull(read(aimiResult(log = listOf(authority, snapshot.replace("curves=true", "curves=false")))).predBg30Mgdl)
    }

    @Test
    fun scenario_not_above_pkpd_gives_no_prediction() {
        assertNull(read(aimiResult(log = listOf(authority.replace("pkpd=150", "pkpd=172"), snapshot))).predBg30Mgdl)
    }

    @Test
    fun an_authority_line_after_the_snapshot_is_not_used() {
        assertNull(read(aimiResult(log = listOf(snapshot, authority))).predBg30Mgdl)
    }

    @Test
    fun eventual_moved_after_the_publish_gives_no_prediction() {
        assertNull(read(aimiResult(eventual = "180.0")).predBg30Mgdl)
    }

    @Test
    fun eventual_not_at_the_end_of_the_uam_curve_gives_no_prediction() {
        assertNull(read(aimiResult(curve = "[120,124,128,131,135,138,141,145,150,155,160,166,170]")).predBg30Mgdl)
    }

    @Test
    fun a_short_fallback_curve_gives_no_prediction() {
        val log = listOf(authority, snapshot.replace("ev=172", "ev=120"))
        assertNull(read(aimiResult(eventual = "120.0", log = log, curve = "[120,120,120]")).predBg30Mgdl)
    }

    @Test
    fun the_aimi_smb_interval_comes_from_the_profile() {
        assertEquals(3, read(aimiResult()).smbIntervalMin)
    }
}
