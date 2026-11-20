// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSmbAdjuster
import app.aaps.core.interfaces.aps.ml.MlSmbAdjustment
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.plugins.aps.openAPSAIMI.orchestration.DoseTerminalSnapshot
import app.aaps.plugins.aps.openAPSAIMI.scenario.ScenarioProjectionCurve
import app.aaps.plugins.aps.openAPSSMB.SmbMlTick
import kotlin.math.abs

/**
 * What the AIMI tick knows when the ML plugin is called. Every value is read live from the tick.
 * A null value is replaced by the best value the tick object has itself (see [AimiMlTick]), or
 * sent as null. Never 0 for "unknown".
 */
internal class AimiMlTickState(
    val targetBgMgdl: Double? = null,
    /** The ISF the AIMI SMB paths dose with (`variableSensitivity`). */
    val sensUsedMgdlPerU: Double? = null,
    val iobU: Double? = null,
    val maxIobU: Double? = null,
    /** Spec 6, H6-1. See [AimiMlTick.predBg30]. */
    val predBg30Mgdl: Double? = null,
)

/**
 * One AIMI loop tick, as the AIMI ML plugin sees it. This is the AIMI host side of the contract in
 * docs/aimi-ml-plugin/spec-6-contrat-hote-et-amendements.md, section 3 (rules A1 to A12). It has the
 * same shape as the OpenAPS SMB host, [SmbMlTick].
 *
 * [OpenAPSAIMIPlugin] makes a new object for each tick and gives it to
 * [DetermineBasalaimiSMB2.determine_basal]. Simulations, replays and tests pass no object, so they
 * never call the plugin and run exactly as before.
 *
 * ## Where the baseline is taken (rules A3 to A6)
 *
 * The baseline is the `proposedUnits` that reaches `finalizeAndCapSMB` in [DetermineBasalaimiSMB2],
 * read just after the "Enable SMB" switch check and just before `decideFinalizeAndCapSmb`. Every
 * automatic SMB source of AIMI (the GlobalAIMI microbolus built from `SmbInstructionExecutor`,
 * Autodrive V3 and its HTR/RBT release, the Drift Terminator tap) ends in that function, and every
 * AIMI cap and guard (post-hypo authority, max IOB, max SMB, LGS, refractory interval, context and
 * thyroid gates, ...) is applied inside it. So an adjusted dose goes through all of them unchanged
 * (rule A8), and nothing after them changes the dose in the name of ML (rule A9).
 * Doses that do not go through `finalizeAndCapSMB` (legacy meal mode prebolus, meal advisor) are
 * never adjusted: on such a tick the plugin is told a baseline of 0.0. A dose marked as an explicit
 * user action is never adjusted either.
 *
 * ## Why [HOST_BASELINE_VERSION] is 1 and not 2
 *
 * Spec 6, section 3.5 gives AIMI version 2, which means the deterministic baseline of the executor
 * AFTER lot L6. L6 is not done. The value read today still contains things L6 must remove or move
 * before the caps:
 * - the old ML refinement `neuralnetwork5` (`AimiSmbTrainer.refine`, a 70/30 blend) when
 *   "ML training" is on, so the baseline is not free of ML (rule A4);
 * - the x1.7 / x1.5 hyper boosts applied right after that refinement in `SmbInstructionExecutor`,
 *   the x1.2 HighBG PKPD boost and the HighBgOverride floor.
 * Samples taken before L6 must not be mixed with samples taken after it, so this capture is
 * version 1. When L6 is delivered, raise it to 2 (rule A2, a regime event).
 *
 * ## Calls
 *
 * The tick calls [MlSmbAdjuster.adjust] exactly once (rules A5, A6) and [MlSmbAdjuster.reportFinal]
 * once (rule A10):
 * - [refineSmb], from `finalizeAndCapSMB`: the one `adjust` call with the baseline;
 * - [endOfTick], at the end of `determine_basal`: if the tick never reached `finalizeAndCapSMB`, the
 *   `adjust` call is made here with a baseline of 0.0, so the plugin still sees the tick;
 * - [finish], from [OpenAPSAIMIPlugin] after the loop interval hold: the same 0.0 call if it was not
 *   made yet (a tick that failed or was skipped), then `reportFinal` with the SMB really decided.
 *
 * An object is used for one tick only, and AIMI runs one tick at a time, so no locking is needed.
 */
class AimiMlTick(
    private val adjuster: MlSmbAdjuster,
    /** End of insulin action of the effective profile, in hours. Not OapsProfileAimi.dia. */
    private val insulinEndHours: Double?,
) {

    private class Inputs(
        val timestamp: Long,
        val glucoseStatus: GlucoseStatus,
        val iobU: Double?,
        val cobG: Double?,
        val autosensRatio: Double?,
        val profile: OapsProfileAimi,
    )

    private var inputs: Inputs? = null
    private var adjustCalled = false
    private var finished = false

    /** Start of the tick: the inputs the request needs on every path. */
    internal fun begin(
        timestamp: Long,
        glucoseStatus: GlucoseStatus,
        iobU: Double?,
        mealData: MealData,
        autosensRatio: Double?,
        profile: OapsProfileAimi,
    ) {
        inputs = Inputs(timestamp, glucoseStatus, iobU, mealData.mealCOB, autosensRatio, profile)
    }

    /**
     * The one `adjust` call of a tick that reaches `finalizeAndCapSMB` (rules A6 to A9).
     *
     * [baselineU] is the `proposedUnits` of `finalizeAndCapSMB`, before all its caps and guards.
     *
     * Before lot L6 ([HOST_BASELINE_VERSION] 1) only an answer that LOWERS the SMB is applied. Some
     * AIMI caps run before this point and are not applied again by `finalizeAndCapSMB` (the
     * no-meal-evidence ceiling of Autodrive V3, the activity cap of the GlobalAIMI path). A positive
     * answer could go above them, which breaks rule A8. A lower dose can never go above a cap, and
     * never above max IOB, so it needs no clip. A positive answer is still sent and recorded by the
     * plugin, but the dose stays [baselineU]. L6 must give the pre-baseline ceilings before a
     * positive answer can be applied.
     *
     * [state] is read only to build the request. If it throws, the request is sent without it.
     *
     * Returns the value `finalizeAndCapSMB` then caps exactly as before: [baselineU] itself when the
     * answer is null, not usable, positive, or this is not the first call of the tick; else
     * [baselineU] + adjustment (lower than [baselineU], and at least half of it by rule A7).
     */
    internal fun refineSmb(
        baselineU: Double,
        rT: RT,
        log: (String) -> Unit,
        state: () -> AimiMlTickState,
    ): Double {
        // A6: never a second call. finalizeAndCapSMB can run twice in one tick (Autodrive V3, then the
        // GlobalAIMI microbolus); only the first one is adjusted.
        if (adjustCalled) return baselineU
        // A5: no SMB wanted means the plugin is told 0.0 and any answer is ignored. The ML never
        // creates a dose from a zero baseline.
        val wantsSmb = baselineU.isFinite() && baselineU > 0.0
        val answer = callAdjust(request(rT, if (wantsSmb) baselineU else 0.0, readState(state, log)), log) ?: return baselineU
        if (!wantsSmb) {
            if (answer.adjustmentU != 0.0) log("ML: adjustment ${answer.adjustmentU} U ignored, no SMB wanted on this tick")
            return baselineU
        }
        // A7: the same independent barrier as the OpenAPS SMB host.
        val rejectReason = SmbMlTick.rejectReason(answer, baselineU)
        if (rejectReason != null) {
            log("ML: adjustment ${answer.adjustmentU} U ignored ($rejectReason)")
            return baselineU
        }
        // A8 before L6: only a lower dose is applied (see the KDoc).
        if (answer.adjustmentU > 0.0) {
            log("ML: adjustment +${answer.adjustmentU} U not applied, AIMI applies only lower doses before lot L6")
            return baselineU
        }
        log("ML: SMB before caps $baselineU U + ${answer.adjustmentU} U (cap ${answer.capU} U, model ${answer.modelId})")
        return baselineU + answer.adjustmentU
    }

    /**
     * End of `determine_basal`, still inside the tick. If the tick did not reach
     * `finalizeAndCapSMB`, the plugin gets its one `adjust` call now, with a baseline of 0.0
     * (rule A5) and the prediction of the tick.
     */
    internal fun endOfTick(rT: RT, log: (String) -> Unit, state: () -> AimiMlTickState) {
        if (adjustCalled) return
        val answer = callAdjust(request(rT, 0.0, readState(state, log)), log)
        if (answer != null && answer.adjustmentU != 0.0) log("ML: adjustment ${answer.adjustmentU} U ignored, no SMB on this tick")
    }

    /**
     * End of the tick, after the last change [OpenAPSAIMIPlugin] makes to the SMB. Makes the 0.0
     * `adjust` call if no other call was made (a tick that failed or was skipped), then reports the
     * SMB really decided (rule A10): rT.units, or 0.0 when there is no SMB.
     */
    fun finish(rT: RT, log: (String) -> Unit) {
        if (finished) return
        finished = true
        if (!adjustCalled) {
            val answer = callAdjust(request(rT, 0.0, null), log)
            if (answer != null && answer.adjustmentU != 0.0) log("ML: adjustment ${answer.adjustmentU} U ignored, no SMB on this tick")
        }
        val finalSmbU = rT.units ?: 0.0
        try {
            adjuster.reportFinal(HOST_ID, timestamp(rT), finalSmbU.takeIf { it.isFinite() })
        } catch (e: Exception) {
            log("ML: reportFinal failed: ${e.message}")
        }
    }

    // A12: the plugin promises never to throw. A loop tick must not be lost if it does anyway.
    private fun callAdjust(request: MlSmbRequest, log: (String) -> Unit): MlSmbAdjustment? {
        adjustCalled = true
        return try {
            adjuster.adjust(request)
        } catch (e: Exception) {
            log("ML: adjust failed, SMB unchanged: ${e.message}")
            null
        }
    }

    private fun readState(state: () -> AimiMlTickState, log: (String) -> Unit): AimiMlTickState? =
        try {
            state()
        } catch (e: Exception) {
            log("ML: tick values not readable: ${e.message}")
            null
        }

    private fun timestamp(rT: RT): Long = inputs?.timestamp ?: rT.timestamp ?: 0L

    /** The request of spec 6, section 3.2. Values the tick did not compute are null, never 0. */
    private fun request(rT: RT, baselineSmbU: Double, state: AimiMlTickState?): MlSmbRequest {
        val inputs = inputs
        val glucoseStatus = inputs?.glucoseStatus
        val profile = inputs?.profile
        return MlSmbRequest(
            hostId = HOST_ID,
            hostBaselineVersion = HOST_BASELINE_VERSION,
            timestamp = timestamp(rT),
            bgMgdl = glucoseStatus?.glucose ?: rT.bg ?: Double.NaN,
            // The +30 min outcome is matched on the time of the reading, not of the tick.
            bgTimestamp = glucoseStatus?.date?.takeIf { it > 0L } ?: timestamp(rT),
            deltaMgdl5m = glucoseStatus?.delta.finiteOrNull(),
            shortAvgDeltaMgdl5m = glucoseStatus?.shortAvgDelta.finiteOrNull(),
            longAvgDeltaMgdl5m = glucoseStatus?.longAvgDelta.finiteOrNull(),
            iobU = state?.iobU.finiteOrNull() ?: inputs?.iobU.finiteOrNull(),
            cobG = inputs?.cobG.finiteOrNull(),
            targetBgMgdl = state?.targetBgMgdl.finiteOrNull() ?: rT.targetBG.finiteOrNull(),
            sensUsedMgdlPerU = (state?.sensUsedMgdlPerU.finiteOrNull() ?: rT.variable_sens.finiteOrNull())?.takeIf { it > 0.0 },
            sensitivityRatio = rT.sensitivityRatio.finiteOrNull() ?: inputs?.autosensRatio.finiteOrNull(),
            profileIsfMgdlPerU = profile?.sens.finiteOrNull(),
            profileIcGPerU = profile?.carb_ratio.finiteOrNull(),
            profileBasalUPerH = profile?.current_basal.finiteOrNull(),
            insulinEndHours = insulinEndHours.finiteOrNull(),
            baselineSmbU = baselineSmbU,
            eventualBgMgdl = rT.eventualBG.finiteOrNull(),
            predBg30Mgdl = state?.predBg30Mgdl.finiteOrNull(),
            // Spec 6, section 4.2 and H6-1: the same value for every AIMI row.
            predCurve = MlPredCurve.HOST_DEFINED,
            maxIobU = state?.maxIobU.finiteOrNull() ?: profile?.max_iob.finiteOrNull(),
            // AIMI computes its SMB interval with a function that logs and reads preferences. It is
            // not called here, so that the plugin call changes nothing in the tick.
            smbIntervalMin = null,
        )
    }

    companion object {

        /** Rule A1. Written in the sample table, the registry and the model artifact. Never change it. */
        const val HOST_ID = "AIMI"

        /**
         * Rule A2. 1 = the pre-L6 value read at the start of `finalizeAndCapSMB` (see the class
         * KDoc). Raise it to 2 when lot L6 delivers the deterministic baseline.
         */
        const val HOST_BASELINE_VERSION = 1

        /** Index of the +30 min point in a curve with one point every 5 minutes (index 0 = now). */
        private const val INDEX_30_MIN = 6

        /** Two terminals closer than this are the same value (spec 6, H6-1). */
        private const val SAME_TERMINAL_MGDL = 0.5

        /**
         * The +30 min prediction on the curve that gave this tick's eventualBG (spec 6, H6-1), or null.
         * Read after the last dose terminal publish that came before the call.
         *
         * - No dose terminal snapshot, or the snapshot was lifted by the clamp reconcile or by the
         *   high plateau floor lift: eventualBG is on no curve, so null (case c).
         * - [tickEventualMgdl] (rT.eventualBG) moved away from the snapshot after the publish: null.
         * - Scenario wins: eventualBG equals the end of [scenarioBest] and is above the PKPD eventual:
         *   the 7th point of [scenarioBest].
         * - Hybrid: the end of [hybrid] equals the PKPD eventual, and eventualBG equals it too:
         *   the 7th point of [hybrid].
         * - Anything else, or a curve shorter than 7 points: null.
         */
        internal fun predBg30(
            tickEventualMgdl: Double?,
            snapshot: DoseTerminalSnapshot?,
            pkpdEventualMgdl: Double?,
            scenarioBest: ScenarioProjectionCurve?,
            hybrid: List<Double>?,
        ): Double? {
            if (snapshot == null) return null
            if (snapshot.clampReconciled || snapshot.plateauFloorLifted) return null
            val eventual = tickEventualMgdl.finiteOrNull() ?: return null
            if (!snapshot.eventualMgdl.isFinite() || abs(eventual - snapshot.eventualMgdl) > SAME_TERMINAL_MGDL) return null
            val pkpd = pkpdEventualMgdl.finiteOrNull() ?: return null
            if (scenarioBest != null) {
                val scenarioTerminal = scenarioBest.terminalMgdl
                if (scenarioTerminal.isFinite() && abs(eventual - scenarioTerminal) <= SAME_TERMINAL_MGDL && scenarioTerminal > pkpd)
                    return scenarioBest.pointsMgdl.getOrNull(INDEX_30_MIN)?.toDouble()
            }
            val hybridEnd = hybrid?.lastOrNull().finiteOrNull() ?: return null
            if (abs(hybridEnd - pkpd) <= SAME_TERMINAL_MGDL && abs(eventual - pkpd) <= SAME_TERMINAL_MGDL)
                return hybrid?.getOrNull(INDEX_30_MIN).finiteOrNull()
            return null
        }

        private fun Double?.finiteOrNull(): Double? = this?.takeIf { it.isFinite() }
    }
}
