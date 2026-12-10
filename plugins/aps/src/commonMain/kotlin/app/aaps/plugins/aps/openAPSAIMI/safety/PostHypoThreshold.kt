package app.aaps.plugins.aps.openAPSAIMI.safety

import kotlin.math.min

/**
 * The glucose under which a PAST value counts as a hypo for the post-hypo guards: the post-hypo
 * classifier (70), the rebound guard (75), the post-hypo projection cap, the Autodrive recovery and the
 * MPC/PI blend. These guards hold insulin back for 30 to 75 minutes after a low.
 *
 * In pregnancy the glucose range is about 65-140 mg/dL, so a value of 65-75 is in range, not a hypo.
 * When the pregnancy mode is applied, these guards use [PREGNANCY_MGDL] instead, never a higher value.
 *
 * The guards that act BEFORE a low are not changed: no SMB under 80/90, the LGS tiers, the zero basal
 * on a fall, the control barrier. They keep insulin away from the low end of the range.
 */
object PostHypoThreshold {

    /** A past value under this is a hypo during pregnancy (owner decision 2026-12-10). */
    const val PREGNANCY_MGDL: Double = 65.0

    /** [defaultMgdl] of the guard, or [PREGNANCY_MGDL] when the pregnancy mode is applied and it is lower. */
    fun mgdl(defaultMgdl: Double, pregnancyApplied: Boolean): Double =
        if (pregnancyApplied) min(defaultMgdl, PREGNANCY_MGDL) else defaultMgdl
}
