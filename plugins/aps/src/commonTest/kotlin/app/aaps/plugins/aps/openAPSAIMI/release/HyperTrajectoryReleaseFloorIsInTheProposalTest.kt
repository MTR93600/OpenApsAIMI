package app.aaps.plugins.aps.openAPSAIMI.release

import app.aaps.plugins.aps.openAPSAIMI.trajectory.TrajectoryType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The HTR floor is already inside the proposal, so nothing may apply it a second time.
 *
 * `deliverV3SmbFromRbt` passes `hyperReleaseFloorU = 0.0` and relies on exactly one property of
 * [HyperTrajectoryReleaseEvaluator]: when the result says `active`, `v3SmbAfterU` **is** `smbFloorU`.
 * The evaluator builds `v3SmbAfterU = max(v3SmbBeforeU, smbFloorU)` and reports `active` only when
 * `smbFloorU > v3SmbBeforeU + 0.02`, so the two always meet there.
 *
 * Before this was understood, the call site handed the same floor to `finalizeAndCapSMB`, which
 * re-applied it after the guards as the `RBT_FINALIZE_FLOOR` restore. Measured on one phone over
 * 2026-11-11 to 2026-12-20: 118 of 11331 ticks, 53.9 U put back, undoing the PKPD guard on 112 of
 * them and the PKPD throttle on 121. It was not hyperglycaemia work - 90 of those ticks (43.2 U)
 * sat at BG 100-140.
 *
 * If someone later changes the evaluator so the floor is no longer inside the proposal, this test
 * fails, and the call site has to pass the floor again.
 */
class HyperTrajectoryReleaseFloorIsInTheProposalTest {

    private fun input(v3SmbU: Double, bgMgdl: Double = 190.0, deltaMgdlPer5: Double = 8.0) =
        HyperTrajectoryReleaseEvaluator.Input(
            enabled = true,
            bgMgdl = bgMgdl,
            targetBgMgdl = 100.0,
            highBgPreferenceMgdl = 160.0,
            deltaMgdlPer5 = deltaMgdlPer5,
            shortAvgDeltaMgdlPer5 = deltaMgdlPer5,
            combinedDeltaMgdlPer5 = deltaMgdlPer5,
            floorTerminalMgdl = bgMgdl + 30.0,
            bestTerminalMgdl = bgMgdl + 50.0,
            tdd24hU = 45.0,
            iobU = 2.0,
            maxIobU = 12.0,
            maxSmbEffectiveU = 3.0,
            v3SmbU = v3SmbU,
            dwellAboveHighBgMinutes = 20,
            trajectoryType = TrajectoryType.OPEN_DIVERGING,
            minPredictedBgMgdl = 120.0,
        )

    /** The property the call site depends on, over the whole range of V3 proposals. */
    @Test
    fun an_active_release_always_proposes_exactly_its_own_floor() {
        var activeSeen = 0
        var inactiveSeen = 0
        var step = 0
        while (step <= 60) {
            val result = HyperTrajectoryReleaseEvaluator.evaluate(input(v3SmbU = step * 0.05))
            if (result.active) {
                activeSeen++
                assertEquals(
                    result.smbFloorU,
                    result.v3SmbAfterU,
                    1e-9,
                    "an active release must propose its floor, so the floor is already applied",
                )
            } else {
                inactiveSeen++
                // Not active means the floor adds nothing, so it may never raise the proposal either.
                assertTrue(
                    result.smbFloorU <= result.v3SmbAfterU + 1e-9,
                    "an inactive release must not hold a floor above its own proposal",
                )
            }
            step++
        }
        assertTrue(activeSeen > 0, "the grid must reach the active branch")
        assertTrue(inactiveSeen > 0, "the grid must reach the inactive branch")
    }

    /** The shape of the 2026-12-20 22:04 tick: V3 proposes nothing and the floor carries the dose. */
    @Test
    fun a_floor_carrying_the_whole_dose_is_still_only_the_proposal() {
        val result = HyperTrajectoryReleaseEvaluator.evaluate(input(v3SmbU = 0.0))
        assertTrue(result.active, "a zero V3 proposal under a positive floor must be an active release")
        assertTrue(result.smbFloorU > 0.0)
        assertEquals(result.smbFloorU, result.v3SmbAfterU, 1e-9)
        assertEquals(0.0, result.v3SmbBeforeU, 1e-9)
    }

    /** A proposal well above the floor leaves the release inactive, and the floor binds nothing. */
    @Test
    fun a_proposal_above_the_floor_leaves_the_release_inactive() {
        val result = HyperTrajectoryReleaseEvaluator.evaluate(input(v3SmbU = 3.0))
        assertTrue(!result.active)
        assertEquals(3.0, result.v3SmbAfterU, 1e-9)
    }
}
