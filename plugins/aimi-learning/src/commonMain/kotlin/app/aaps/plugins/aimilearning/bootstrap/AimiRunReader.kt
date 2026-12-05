// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import kotlin.math.floor

/**
 * Reader of the runs stored by AIMI (`GlucoseStatusAIMI`, `OapsProfileAimi`, `RT`).
 *
 * ISF used: `resultJson.variable_sens`, the ISF the AIMI SMB paths dose with (same fallback as
 * `AimiMlTick`). SMB interval: `profileJson.SMBInterval` (spec 1 section 3.3; the live AIMI host sends null).
 *
 * Prediction (spec 6 H6-1): AIMI's eventualBG is on no stored curve in most cases. The hybrid PKPD
 * curve (case a) is never stored, and a reconciled or floor value (case c) is on no curve. Only the
 * scenario case (b) can be rebuilt: the chosen scenario is published in `predBGs.UAM`. The +30 min
 * point of that curve is used only when the stored run proves it, at the 1 mg/dL precision of the
 * stored values. All of these must hold, else the prediction is null (the row then stays out of the
 * corpus):
 * 1. the last `DOSE_TERMINAL_SNAPSHOT` line of `consoleLog` says `clamp=false`, `plateauLift=false`
 *    and `curves=true` (the scenario curves were written into predBGs);
 * 2. the last `PRED_AUTHORITY:` line before it gives a scenario terminal `best` above the PKPD
 *    eventual `pkpd` (both whole numbers, so `best > pkpd` is a proof);
 * 3. eventualBG did not move after that publish: its whole part equals the `ev` of the snapshot line,
 *    and the last point of `predBGs.UAM` (the scenario points are cut to whole numbers);
 * 4. `predBGs.UAM` has at least 7 points and the 7th (+30 min) is a number.
 * Known limit: the live rule compares doubles within 0.5 mg/dL; the stored logs only give whole
 * numbers, so this check works within 1 mg/dL.
 */
object AimiRunReader : HostRunReader(BootstrapHosts.AIMI) {

    private const val INDEX_30_MIN = 6
    private const val SNAPSHOT_PREFIX = "DOSE_TERMINAL_SNAPSHOT:"
    private const val AUTHORITY_PREFIX = "PRED_AUTHORITY:"

    private val evValue = Regex("""\bev=(-?\d+)""")
    private val clampValue = Regex("""\bclamp=(true|false)""")
    private val plateauValue = Regex("""\bplateauLift=(true|false)""")
    private val curvesValue = Regex("""\bcurves=(true|false)""")
    private val pkpdValue = Regex("""\bpkpd=(-?\d+)""")
    private val bestValue = Regex("""\bbest=(-?\d+)""")

    override fun sensUsed(run: RunJson): Double? = run.result.finiteDouble("variable_sens")

    override fun smbIntervalMin(run: RunJson): Int? = run.profile?.long("SMBInterval")?.toInt()?.takeIf { it > 0 }

    override fun prediction(run: RunJson, eventualBgMgdl: Double?): Pair<Double?, RebuiltPredCurve?> =
        scenarioPredBg30(run.result.textList("consoleLog"), eventualBgMgdl, run.result.obj("predBGs")?.numberList("UAM")) to
            RebuiltPredCurve.HOST_DEFINED

    /** The rule of the class KDoc. Null whenever one condition is not proven. */
    internal fun scenarioPredBg30(consoleLog: List<String>?, eventualBgMgdl: Double?, uam: List<Double?>?): Double? {
        val log = consoleLog ?: return null
        val eventual = eventualBgMgdl ?: return null
        val points = uam ?: return null
        val snapshotIndex = log.indexOfLast { it.startsWith(SNAPSHOT_PREFIX) }
        if (snapshotIndex < 0) return null
        val snapshot = log[snapshotIndex]
        if (flag(clampValue, snapshot) != false) return null
        if (flag(plateauValue, snapshot) != false) return null
        if (flag(curvesValue, snapshot) != true) return null
        val authority = log.subList(0, snapshotIndex).lastOrNull { it.startsWith(AUTHORITY_PREFIX) } ?: return null
        val pkpd = number(pkpdValue, authority) ?: return null
        val best = number(bestValue, authority) ?: return null
        if (best <= pkpd) return null
        val eventualWhole = floor(eventual).toLong()
        if (number(evValue, snapshot) != eventualWhole) return null
        val last = points.lastOrNull() ?: return null
        if (floor(last).toLong() != eventualWhole) return null
        return points.getOrNull(INDEX_30_MIN)
    }

    private fun flag(regex: Regex, line: String): Boolean? = regex.find(line)?.groupValues?.get(1)?.toBooleanStrictOrNull()

    private fun number(regex: Regex, line: String): Long? = regex.find(line)?.groupValues?.get(1)?.toLongOrNull()
}
