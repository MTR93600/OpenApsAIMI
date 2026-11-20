// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Reader of the runs stored by OpenAPS SMB (`GlucoseStatusSMB`, `OapsProfile`, `RT`).
 *
 * Prediction (spec 6 section 4.2, same rule as `SmbMlTick.selectPredCurve`): DetermineBasalSMB
 * stores eventualBG = max(IOB term, end of COBpredBGs, end of UAMpredBGs), and a later term wins
 * only when it is strictly higher. The IOB term itself is not stored, so the stored eventualBG is
 * compared with the stored curve ends: equal to the COB end gives COB, else equal to the UAM end
 * gives UAM, else IOB. Known limit: when the IOB term was exactly equal to the winning end, the
 * live host chose IOB and this reader chooses COB or UAM. The +30 min point is index 6.
 *
 * ISF used: without DynISF, `round(profile.sens / sensitivityRatio, 1)`, the same formula as
 * DetermineBasalSMB. With DynISF the dose uses `future_sens`, which is not stored as a number; it
 * is read from the "Dosing sensitivity: x" text the run writes in its reason. Not found: null.
 */
object SmbRunReader : HostRunReader(BootstrapHosts.OPENAPS_SMB) {

    private const val INDEX_30_MIN = 6
    private val dosingSensitivity = Regex("""Dosing sensitivity: (\d+(?:\.\d+)?)""")

    override fun sensUsed(run: RunJson): Double? {
        val result = run.result
        if (result.boolean("runningDynamicIsf") == true) {
            val reason = result.text("reason") ?: return null
            return dosingSensitivity.findAll(reason).lastOrNull()?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it.isFinite() }
        }
        val profileSens = run.profile?.finiteDouble("sens") ?: return null
        val ratio = result.finiteDouble("sensitivityRatio")?.takeIf { it > 0.0 } ?: return null
        return roundLikeOref(profileSens / ratio, 1)
    }

    override fun prediction(run: RunJson, eventualBgMgdl: Double?): Pair<Double?, RebuiltPredCurve?> {
        val eventual = eventualBgMgdl ?: return null to null
        val curves = run.result.obj("predBGs") ?: return null to null
        val cobEnd = curves.numberList("COB")?.lastOrNull()
        val uamEnd = curves.numberList("UAM")?.lastOrNull()
        val curve = when {
            cobEnd != null && cobEnd == eventual -> RebuiltPredCurve.COB
            uamEnd != null && uamEnd == eventual -> RebuiltPredCurve.UAM
            else                                 -> RebuiltPredCurve.IOB
        }
        val points = curves.numberList(curve.name) ?: return null to curve
        return points.getOrNull(INDEX_30_MIN) to curve
    }

    /**
     * DetermineBasalSMB writes `units` only when it gives an SMB (`if (microBolus > 0)`). A run that
     * reached the end of the decision (it stored its prediction curves) and has no `units` decided
     * no SMB: label 0.0, the same value the live host reports. A run without curves stopped early:
     * unknown.
     */
    override fun labelWithoutUnits(run: RunJson): Double? =
        if (run.result.obj("predBGs") != null) 0.0 else null

    /** Same bounds as DetermineBasalSMB and `SmbMlTick`: 1 to 10 minutes. */
    override fun smbIntervalMin(run: RunJson): Int? =
        run.profile?.long("SMBInterval")?.let { min(10L, max(1L, it)).toInt() }

    /** `DetermineBasalSMB.round(value, digits)`. */
    internal fun roundLikeOref(value: Double, digits: Int): Double {
        val scale = 10.0.pow(digits.toDouble())
        return (value * scale).roundToLong() / scale
    }
}
