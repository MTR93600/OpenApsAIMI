package app.aaps.plugins.aps.openAPSSMB

import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfile
import app.aaps.core.interfaces.aps.Predictions
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlMealSignal
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSmbAdjuster
import app.aaps.core.interfaces.aps.ml.MlSmbAdjustment
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One loop run of [DetermineBasalSMB], as the AIMI ML plugin sees it.
 * This is the host side of the contract in docs/aimi-ml-plugin/spec-6-contrat-hote-et-amendements.md,
 * section 3 (rules A1 to A12). The plugin side is [MlSmbAdjuster].
 *
 * [OpenAPSSMBPlugin] makes a new object for each run and gives it to `determine_basal`. The object
 * makes sure that the run calls [MlSmbAdjuster.adjust] exactly once (rules A5, A6) and
 * [MlSmbAdjuster.reportFinal] once, at the end (rule A10):
 * - when the run reaches the SMB calculation, [refineSmb] calls `adjust` with insulinReq / 2,
 *   before the maxBolus cap and before the rounding to the bolus step. An adjusted SMB is then
 *   bounded by the max IOB headroom again, because oref applied that limit before the adjustment;
 * - when the run returns before that point (bad CGM data, low glucose suspend, IOB above max IOB,
 *   SMB not enabled, ...), [finish] calls `adjust` with a baseline of 0.0, so the plugin still
 *   sees the tick.
 *
 * The AIMI comparison and simulation code also runs [DetermineBasalSMB]. It passes no tick, so a
 * simulation never calls the plugin.
 *
 * An object is used for one run only, and the loop runs one run at a time, so no locking is needed.
 */
class SmbMlTick(
    private val adjuster: MlSmbAdjuster,
    /** End of insulin action of the effective profile, in hours. Not OapsProfile.dia, which is "AMA only". */
    private val insulinEndHours: Double?,
) {

    private class Inputs(
        val timestamp: Long,
        val glucoseStatus: GlucoseStatus,
        val iobU: Double?,
        val mealData: MealData,
        val profile: OapsProfile,
    )

    private var inputs: Inputs? = null
    private var adjustCalled = false
    private var finished = false

    /** naive_eventualBG + deviation: the IOB term of eventualBG. null until the predictions are done. */
    private var iobTermEventualBg: Double? = null

    /** The ISF that turns BG into a dose on this run. null until the predictions are done. */
    private var sensUsed: Double? = null

    /** Start of the run: the inputs the request needs on every path. */
    internal fun begin(timestamp: Long, glucoseStatus: GlucoseStatus, iobU: Double?, mealData: MealData, profile: OapsProfile) {
        inputs = Inputs(timestamp, glucoseStatus, iobU, mealData, profile)
    }

    /**
     * Called once the predictions and eventualBG are final.
     * [iobTermEventualBg] is naive_eventualBG + deviation, before COB and UAM can raise it (spec 6, section 4.2).
     * [sensUsed] is the ISF really used for the dose: the "future" dynamic ISF in DynISF mode, else the
     * autosens adjusted profile ISF.
     */
    internal fun notePrediction(iobTermEventualBg: Double, sensUsed: Double) {
        this.iobTermEventualBg = iobTermEventualBg
        this.sensUsed = sensUsed
    }

    /**
     * The one `adjust` call of a run that reaches the SMB calculation (rules A6 to A9).
     *
     * [baselineU] is insulinReq / 2, before maxBolus and before the rounding. [iobHeadroomU] is
     * max(0, max_iob - iob): oref already cut insulinReq to it, but the adjustment is added after that
     * cut, so it must be applied again here or an adjusted SMB could take IOB above max_iob.
     *
     * Returns the value the caller then caps and rounds exactly as before: [baselineU] itself when the
     * answer is null or not usable, else min([baselineU] + adjustment, [iobHeadroomU]).
     * No weighting, no boost after the caps.
     */
    internal fun refineSmb(baselineU: Double, iobHeadroomU: Double, rT: RT): Double {
        // A6: never a second call. Should not happen, the caller has only one SMB calculation.
        if (adjustCalled) return baselineU
        // A5: a negative insulinReq means no SMB is wanted. The plugin is then told 0.0, and any
        // answer is ignored: the ML never creates a dose the host does not want.
        val wantsSmb = baselineU.isFinite() && baselineU > 0.0
        val answer = callAdjust(request(rT, if (wantsSmb) baselineU else 0.0), rT) ?: return baselineU
        if (!wantsSmb) {
            if (answer.adjustmentU != 0.0) log(rT, "ML: adjustment ${answer.adjustmentU} U ignored, no SMB wanted on this run")
            return baselineU
        }
        val rejectReason = rejectReason(answer, baselineU)
        if (rejectReason != null) {
            log(rT, "ML: adjustment ${answer.adjustmentU} U ignored ($rejectReason)")
            return baselineU
        }
        // Max IOB: never more than the headroom oref computed. A NaN headroom gives 0, so no SMB.
        val headroomU = if (iobHeadroomU.isFinite()) max(0.0, iobHeadroomU) else 0.0
        val refinedU = min(baselineU + answer.adjustmentU, headroomU)
        // The history import (`SmbRunReader` in :plugins:aimi-learning) reads this line to mark the row
        // as ML decided. Change both together.
        log(rT, "ML: SMB before caps $baselineU U + ${answer.adjustmentU} U (cap ${answer.capU} U, model ${answer.modelId})")
        if (refinedU < baselineU + answer.adjustmentU) log(rT, "ML: adjusted SMB cut to the max IOB headroom $headroomU U")
        return refinedU
    }

    /**
     * End of the run. If the run did not reach the SMB calculation, the plugin still gets its one
     * `adjust` call, with a baseline of 0.0 (rule A5). Then the final SMB after all caps of this
     * algorithm is reported (rule A10): rT.units, or 0.0 when the run gives no SMB.
     */
    internal fun finish(rT: RT) {
        if (finished) return
        finished = true
        if (!adjustCalled) {
            val answer = callAdjust(request(rT, 0.0), rT)
            if (answer != null && answer.adjustmentU != 0.0)
                log(rT, "ML: adjustment ${answer.adjustmentU} U ignored, no SMB on this run")
        }
        val finalSmbU = rT.units ?: 0.0
        try {
            adjuster.reportFinal(HOST_ID, timestamp(rT), finalSmbU.takeIf { it.isFinite() })
        } catch (e: Exception) {
            log(rT, "ML: reportFinal failed: ${e.message}")
        }
    }

    // A12: the plugin promises never to throw. A loop run must not be lost if it does anyway.
    private fun callAdjust(request: MlSmbRequest, rT: RT): MlSmbAdjustment? {
        adjustCalled = true
        return try {
            adjuster.adjust(request)
        } catch (e: Exception) {
            log(rT, "ML: adjust failed, SMB unchanged: ${e.message}")
            null
        }
    }

    private fun timestamp(rT: RT): Long = inputs?.timestamp ?: rT.timestamp ?: 0L

    /** The request of spec 6, section 3.2. Values the run did not compute are null, never 0. */
    private fun request(rT: RT, baselineSmbU: Double): MlSmbRequest {
        val inputs = inputs
        val glucoseStatus = inputs?.glucoseStatus
        val profile = inputs?.profile
        val iobTerm = iobTermEventualBg
        val predCurve = iobTerm?.let { selectPredCurve(it, rT.predBGs?.COB?.lastOrNull(), rT.predBGs?.UAM?.lastOrNull()) }
        // Meal signal (spec 7 section 5): this host only sees carbs. Without meal data it did not
        // look, so the age stays null (unknown), never "no meal".
        val mealSignalAgeMin = inputs?.let { carbsMealSignalAgeMin(it.mealData.lastCarbTime, it.timestamp) }
        val hasMealSignal = mealSignalAgeMin != null && mealSignalAgeMin < MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN
        return MlSmbRequest(
            hostId = HOST_ID,
            hostBaselineVersion = HOST_BASELINE_VERSION,
            timestamp = timestamp(rT),
            bgMgdl = glucoseStatus?.glucose ?: rT.bg ?: Double.NaN,
            // The +30 min outcome is matched on the time of the reading, not of the loop run.
            // No glucose status, or one without a time: the tick time is the best we have.
            bgTimestamp = glucoseStatus?.date?.takeIf { it > 0L } ?: timestamp(rT),
            deltaMgdl5m = glucoseStatus?.delta.finiteOrNull(),
            shortAvgDeltaMgdl5m = glucoseStatus?.shortAvgDelta.finiteOrNull(),
            longAvgDeltaMgdl5m = glucoseStatus?.longAvgDelta.finiteOrNull(),
            iobU = inputs?.iobU.finiteOrNull(),
            cobG = inputs?.mealData?.mealCOB.finiteOrNull(),
            targetBgMgdl = rT.targetBG.finiteOrNull(),
            sensUsedMgdlPerU = sensUsed.finiteOrNull(),
            sensitivityRatio = rT.sensitivityRatio.finiteOrNull(),
            profileIsfMgdlPerU = profile?.sens.finiteOrNull(),
            profileIcGPerU = profile?.carb_ratio.finiteOrNull(),
            profileBasalUPerH = profile?.current_basal.finiteOrNull(),
            insulinEndHours = insulinEndHours.finiteOrNull(),
            baselineSmbU = baselineSmbU,
            eventualBgMgdl = rT.eventualBG.finiteOrNull(),
            predBg30Mgdl = predCurve?.let { predBg30(rT.predBGs, it) },
            predCurve = predCurve,
            maxIobU = profile?.max_iob.finiteOrNull(),
            // The same bounds DetermineBasalSMB puts on the SMB interval.
            smbIntervalMin = profile?.let { min(10, max(1, it.SMBInterval)) },
            // No steps on this host: no source, so the steps stay unknown (spec 7 section 4).
            stepsAvailable = false,
            mealSignal = if (hasMealSignal) MlMealSignal.CARBS else null,
            mealSignalTag = null,
            mealSignalAgeMin = mealSignalAgeMin,
            // Decision D7-5: this host keeps the residual mode of spec 6.
            headMode = MlHeadMode.RESIDUAL,
            // The SMB cap of this host (maxBolus) is computed later inside determine_basal and is not
            // known here. The VALUE label does not apply to the residual mode: unknown.
            maxSmbU = null,
        )
    }

    private fun log(rT: RT, message: String) {
        rT.consoleError?.add(message)
    }

    companion object {

        /** Rule A1. Written in the sample table, the registry and the model artifact. Never change it. */
        const val HOST_ID = "OPENAPS_SMB"

        /**
         * Rule A2. Raise it each time the definition of the baseline (insulinReq / 2) changes. The history
         * import rebuilds this baseline from the stored run (`SmbRunReader`) and writes
         * `BootstrapVersions.OPENAPS_SMB_HOST_BASELINE_VERSION`: change both together.
         */
        const val HOST_BASELINE_VERSION = 1

        /**
         * Rule A7: the largest cap this host accepts (spec 4). The 0.50 U extension for a fast rise is
         * NOT accepted: this host cannot yet check the rise context itself, so it does not trust the
         * plugin's claim. An answer with a larger cap is ignored.
         */
        const val MAX_CAP_U = 0.15

        /** Rule A7: the host's own relative bound (spec 4). |adjustment| is at most this part of the baseline. */
        const val MAX_RELATIVE_ADJUSTMENT = 0.5

        /** Index of the +30 min point in a prediction with one point every 5 minutes. */
        private const val INDEX_30_MIN = 6

        /**
         * Which curve gave eventualBG (spec 6, section 4.2). DetermineBasalSMB sets
         * eventualBG = max(naive_eventualBG + deviation, end of COBpredBGs, end of UAMpredBGs),
         * in that order, and a later term wins only when it is strictly higher. So on a tie the order
         * is IOB, then COB, then UAM. A null end means that curve did not take part on this run.
         */
        internal fun selectPredCurve(iobTermEventualBg: Double, cobEnd: Int?, uamEnd: Int?): MlPredCurve {
            var curve = MlPredCurve.IOB
            var eventualBg = iobTermEventualBg
            if (cobEnd != null && cobEnd > eventualBg) {
                curve = MlPredCurve.COB
                eventualBg = cobEnd.toDouble()
            }
            if (uamEnd != null && uamEnd > eventualBg) curve = MlPredCurve.UAM
            return curve
        }

        /** The +30 min point of the chosen curve, or null when the curve is shorter than 7 points. */
        internal fun predBg30(predictions: Predictions?, curve: MlPredCurve): Double? {
            val points = when (curve) {
                MlPredCurve.IOB -> predictions?.IOB
                MlPredCurve.COB -> predictions?.COB
                MlPredCurve.UAM -> predictions?.UAM
                MlPredCurve.ZT  -> predictions?.ZT
                MlPredCurve.HOST_DEFINED -> null
            }
            return points?.getOrNull(INDEX_30_MIN)?.toDouble()
        }

        /**
         * Why an answer must not be used (rule A7), or null when it can be used.
         * [baselineU] is the baseline sent to the plugin. The answer is used only when all values are
         * finite, 0 <= cap <= [MAX_CAP_U], |adjustment| <= cap and |adjustment| <= [MAX_RELATIVE_ADJUSTMENT] * baseline.
         */
        internal fun rejectReason(answer: MlSmbAdjustment, baselineU: Double): String? = when {
            !answer.adjustmentU.isFinite() || !answer.capU.isFinite() || !baselineU.isFinite() -> "value not finite"
            answer.capU < 0.0                                         -> "negative cap ${answer.capU} U"
            answer.capU > MAX_CAP_U                                   -> "cap ${answer.capU} U above $MAX_CAP_U U"
            abs(answer.adjustmentU) > answer.capU                     -> "above its cap ${answer.capU} U"
            abs(answer.adjustmentU) > MAX_RELATIVE_ADJUSTMENT * baselineU -> "above ${MAX_RELATIVE_ADJUSTMENT * 100} % of the baseline $baselineU U"
            else                                                      -> null
        }

        /**
         * Age in whole minutes of the carbs meal signal (spec 7 section 5), from `MealData.lastCarbTime`.
         * AAPS fills that time with the newest carbs entry that is not 0 g, inside the absorption window
         * (at least 4 hours, so the whole 120 minute window is covered). 0 means no such entry.
         *
         * Known gap (spec 7 section 8, open question): AAPS counts every entry with an amount that is
         * not 0, so a NEGATIVE carbs entry (a correction of an earlier entry) also sets
         * `lastCarbTime` and gives a CARBS signal here. This is the same for both hosts (AIMI uses this
         * function too). `IobCobCalculatorPlugin` is not changed for the plugin.
         *
         * Returns [MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN] when there is no entry or the entry is 120 minutes
         * old or more, so "no meal signal" is a known value. An entry a few seconds after the tick (the
         * meal data is read just before the run) counts as 0 minutes old.
         */
        internal fun carbsMealSignalAgeMin(lastCarbTime: Long, tickMs: Long): Int {
            if (lastCarbTime <= 0L) return MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN
            val ageMin = max(0L, tickMs - lastCarbTime) / 60_000L
            return if (ageMin >= MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN) MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN else ageMin.toInt()
        }

        private fun Double?.finiteOrNull(): Double? = this?.takeIf { it.isFinite() }
    }
}
