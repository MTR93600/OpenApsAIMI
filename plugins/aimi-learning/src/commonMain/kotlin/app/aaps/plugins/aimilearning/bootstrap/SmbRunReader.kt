// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import app.aaps.plugins.aimilearning.training.TrainRunConstants
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Reader of the runs stored by OpenAPS SMB (`GlucoseStatusSMB`, `OapsProfile`, `RT`). The goal is
 * that a rebuilt row and the native row of the same tick (`SmbMlTick`, `MlCapture`) carry the same
 * features, prediction and baseline, so that both can be in one RESIDUAL run.
 *
 * Baseline (decision of 2026-11-22, version [TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION]):
 * the live host sends insulinReq / 2 (before maxBolus and the rounding) when the run reaches the
 * SMB block of DetermineBasalSMB (`microBolusAllowed && enableSMB && bg > threshold`, after the
 * max IOB check) and insulinReq / 2 > 0; in every other case it sends 0.0. The stored run does not
 * keep `microBolusAllowed`, `enableSMB` nor the threshold, but the SMB block, and only that block,
 * writes " insulinReq x" in the reason, with the same value it stores in `insulinReq`. So:
 * - the reason has no such text: the block was not reached, the baseline was 0.0;
 * - the reason has it once and its value is the stored `insulinReq`: max(0, insulinReq / 2)
 *   with the convention "not above 0 gives 0.0" of the host;
 * - anything else (no reason, the text twice, a value that does not match, no finite `insulinReq`):
 *   the baseline cannot be proven and the run gives no row ([RejectReason.NO_EXACT_HOST_BASELINE]).
 *
 * Prediction (spec 6 section 4.2, same rule as `SmbMlTick.selectPredCurve`): DetermineBasalSMB
 * stores eventualBG = max(IOB term, end of COBpredBGs, end of UAMpredBGs), and a later term wins
 * only when it is strictly higher, so on a tie the order is IOB, then COB, then UAM. When eventualBG
 * equals no stored curve end, it is the IOB term: IOB. When it equals the COB or the UAM end, the
 * IOB term (naive_eventualBG + deviation, not stored) is computed again from the stored inputs with
 * the same formulas as DetermineBasalSMB ([iobTermEventualBg]) and the live rule picks the curve.
 * If the IOB term cannot be computed, or is above eventualBG (it cannot be), the curve is unknown and
 * the row has no prediction. The +30 min point is index 6.
 *
 * ISF used: without DynISF, `round(profile.sens / sensitivityRatio, 1)`, the same formula as
 * DetermineBasalSMB. With DynISF the dose uses `future_sens`, which is not stored as a number; it
 * is read from the "Dosing sensitivity: x" text the run writes in its reason. Not found: null.
 *
 * ML use (spec 6 section 4.3): when the run reached the SMB block, the line `SmbMlTick` writes in
 * `consoleError` when it adds an adjustment ("ML: SMB before caps ...") marks the row as ML decided.
 * No `consoleError` at all: unknown, so the corpus counts the row as influenced.
 */
object SmbRunReader : HostRunReader(BootstrapHosts.OPENAPS_SMB) {

    private const val INDEX_30_MIN = 6
    private const val ML_APPLIED_PREFIX = "ML: SMB before caps "
    private val dosingSensitivity = Regex("""Dosing sensitivity: (\d+(?:\.\d+)?)""")

    /** " insulinReq x" of the SMB block; the value can be followed by ";" or "." (the next part of the reason). */
    private val smbBlockMark = Regex("""(?:^|\s)insulinReq (\S+?)[;.]?(?=\s|$)""")

    /** The line of `SmbMlTick.refineSmb`: "ML: SMB before caps b U + a U (cap c U, model m)". */
    private val mlApplied = Regex("""^ML: SMB before caps \S+ U \+ (\S+) U \(cap \S+ U, model (.*)\)$""")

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
        val curve = winningCurve(eventual, cobEnd, uamEnd) { iobTerm(run) } ?: return null to null
        val points = curves.numberList(curve.name) ?: return null to curve
        return points.getOrNull(INDEX_30_MIN) to curve
    }

    override fun readBaseline(run: RunJson, eventualBgMgdl: Double?, targetBgMgdl: Double?, sensMgdlPerU: Double?): BaselineRead {
        val reason = run.result.text("reason")?.takeIf { it.isNotBlank() } ?: return BaselineRead.NotExact
        val marks = smbBlockMark.findAll(reason).toList()
        if (marks.isEmpty()) return BaselineRead.Known(0.0, TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION)
        if (marks.size > 1) return BaselineRead.NotExact
        val stored = run.result.finiteDouble("insulinReq") ?: return BaselineRead.NotExact
        val written = marks.single().groupValues[1].toDoubleOrNull() ?: return BaselineRead.NotExact
        if (written != stored) return BaselineRead.NotExact
        // Rule A5 of the host: no SMB wanted (insulinReq / 2 not above 0) is sent as 0.0.
        val half = stored / 2
        return BaselineRead.Known(if (half > 0.0) half else 0.0, TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION)
    }

    override fun mlUse(run: RunJson): RebuiltMlUse {
        // The host asks the plugin for an adjustment only in the SMB block.
        val reason = run.result.text("reason") ?: return RebuiltMlUse.None
        if (smbBlockMark.find(reason) == null) return RebuiltMlUse.None
        val log = run.result.textList("consoleError") ?: return RebuiltMlUse.Unknown
        val line = log.lastOrNull { it.startsWith(ML_APPLIED_PREFIX) } ?: return RebuiltMlUse.None
        val match = mlApplied.find(line) ?: return RebuiltMlUse.Applied(adjustmentU = null, modelId = null)
        return RebuiltMlUse.Applied(
            adjustmentU = match.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() },
            modelId = match.groupValues[2].takeIf { it.isNotEmpty() },
        )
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

    /**
     * The curve that gave eventualBG, with the order of `SmbMlTick.selectPredCurve`. [iobTerm] is
     * only computed on a tie with a curve end. Null when the curve cannot be known.
     */
    internal fun winningCurve(eventualBgMgdl: Double, cobEnd: Double?, uamEnd: Double?, iobTerm: () -> Double?): RebuiltPredCurve? {
        if (cobEnd != eventualBgMgdl && uamEnd != eventualBgMgdl) return RebuiltPredCurve.IOB
        val term = iobTerm() ?: return null
        // eventualBG is the max of the three terms: an IOB term above it means the inputs are not the run's.
        if (term > eventualBgMgdl) return null
        var curve = RebuiltPredCurve.IOB
        var best = term
        if (cobEnd != null && cobEnd > best) {
            curve = RebuiltPredCurve.COB
            best = cobEnd
        }
        if (uamEnd != null && uamEnd > best) curve = RebuiltPredCurve.UAM
        return curve
    }

    /** The inputs of [iobTermEventualBg] from the stored run, or null when one is missing. */
    private fun iobTerm(run: RunJson): Double? {
        val status = run.glucoseStatus ?: return null
        val iobNow = run.iobNow ?: return null
        val profile = run.profile ?: return null
        val dynIsf = run.result.boolean("runningDynamicIsf") ?: return null
        val profileSens = profile.finiteDouble("sens") ?: return null
        val sensOrNull =
            if (dynIsf) profile.finiteDouble("variable_sens")
            else run.result.finiteDouble("sensitivityRatio")?.takeIf { it > 0.0 }?.let { roundLikeOref(profileSens / it, 1) }
        val sens = sensOrNull ?: return null
        return iobTermEventualBg(
            bgMgdl = status.finiteDouble("glucose") ?: return null,
            delta = status.withDefault("delta") ?: return null,
            shortAvgDelta = status.withDefault("shortAvgDelta") ?: return null,
            longAvgDelta = status.withDefault("longAvgDelta") ?: return null,
            iobU = iobNow.withDefault("iob") ?: return null,
            activity = iobNow.withDefault("activity") ?: return null,
            sens = sens,
            profileSens = profileSens,
            dynIsf = dynIsf,
        )
    }

    /**
     * naive_eventualBG + deviation of DetermineBasalSMB: the IOB term of eventualBG, before COB and
     * UAM can raise it. Same formulas and the same rounding, step by step. [sens] is the ISF of the
     * predictions (`variable_sens` in DynISF mode, else the autosens adjusted profile ISF), not the
     * dosing ISF.
     */
    internal fun iobTermEventualBg(
        bgMgdl: Double,
        delta: Double,
        shortAvgDelta: Double,
        longAvgDelta: Double,
        iobU: Double,
        activity: Double,
        sens: Double,
        profileSens: Double,
        dynIsf: Boolean,
    ): Double {
        val minDelta = min(delta, shortAvgDelta)
        val minAvgDelta = min(shortAvgDelta, longAvgDelta)
        val bgi = roundLikeOref(-activity * sens * 5, 2)
        var deviation = (30 / 5 * (minDelta - bgi)).roundToInt()
        if (deviation < 0) {
            deviation = (30 / 5 * (minAvgDelta - bgi)).roundToInt()
            if (deviation < 0) deviation = (30 / 5 * (longAvgDelta - bgi)).roundToInt()
        }
        val naiveEventualBg =
            if (dynIsf || iobU > 0) roundLikeOref(bgMgdl - iobU * sens, 0)
            else roundLikeOref(bgMgdl - iobU * min(sens, profileSens), 0)
        return naiveEventualBg + deviation
    }

    /** `DetermineBasalSMB.round(value, digits)`. */
    internal fun roundLikeOref(value: Double, digits: Int): Double {
        val scale = 10.0.pow(digits.toDouble())
        return (value * scale).roundToLong() / scale
    }
}
