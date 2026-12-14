// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlMealSignal
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSmbAdjuster
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.aps.ml.MlSmbValue
import app.aaps.core.interfaces.aps.ml.MlValueState
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiRecentSteps
import app.aaps.plugins.aps.openAPSAIMI.orchestration.DoseTerminalSnapshot
import app.aaps.plugins.aps.openAPSAIMI.scenario.ScenarioProjectionCurve
import app.aaps.plugins.aps.openAPSSMB.SmbMlTick
import kotlin.math.abs
import kotlin.math.min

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
    /**
     * Steps of this tick as the step source gave them, before any "unknown reads as 0" rule
     * (spec 7 section 4). null: the steps were not read on this tick. A window that is null inside
     * is unknown.
     */
    val steps: AimiRecentSteps? = null,
    /**
     * True when the meal fields below were read for this tick. When false, the meal signal of the
     * request is unknown (null), never "no meal".
     */
    val mealFieldsRead: Boolean = false,
    /**
     * True when the meal phase of this tick was computed (`lastMealAbsorptionOutput` is not null), so
     * [rawFirstWave] is a real answer. When false, a UAM detection on this tick is unknown: a meal
     * signal that a detection could change is sent as unknown (null), never as "no meal".
     */
    val uamKnown: Boolean = false,
    /** Age in minutes of the last declared meal note (AIMI meal mode), or null when there is none. */
    val declaredMealAgeMin: Long? = null,
    /** Keyword of that note (for example "lunch"). */
    val declaredMealKeyword: String? = null,
    /** True while a meal is declared (the rule of `DynamicBasalStackCap.declaredMealActive`). */
    val declaredMealActive: Boolean = false,
    /** True when the raw meal classification of this tick saw a first wave (never a held copy). */
    val rawFirstWave: Boolean = false,
)

/**
 * The SMB caps the AIMI executor chooses from (`executeSmbInstruction`), read when the plugin value
 * is used. See [AimiMlTick.valueCapU].
 */
internal class AimiMlValueCap(
    val maxSmbU: Double,
    val maxSmbHighBgU: Double,
    val bgMgdl: Double,
    val honeymoon: Boolean,
    /** meal, lunch, dinner or high carb mode is on (the executor list, without bfast and snack). */
    val mealModeActive: Boolean,
)

/**
 * Time of the last unannounced meal AIMI detected, for the meal signal of the ML plugin only
 * (spec 7 section 5). [OpenAPSAIMIPlugin] keeps one object for its whole life and gives it to each
 * [AimiMlTick]. It is lost on a restart: the signal then reads "no UAM" until the next detection.
 * It never changes a dose.
 */
class AimiMlUamMemory {

    var lastDetectedAtMs: Long = 0L
        internal set
}

/**
 * One AIMI loop tick, as the AIMI ML plugin sees it. AIMI is the host of the VALUE mode:
 * docs/aimi-ml-plugin/spec-7-modele-valeur-aimi.md, section 2.1, on top of the host rules of
 * docs/aimi-ml-plugin/spec-6-contrat-hote-et-amendements.md, section 3.
 *
 * [OpenAPSAIMIPlugin] makes a new object for each tick and gives it to
 * [DetermineBasalaimiSMB2.determine_basal]. Simulations, replays and tests pass no object, so they
 * never call the plugin and run exactly as before.
 *
 * ## Entry point and rule D7-7
 *
 * The plugin value enters AIMI at ONE place: `calculateSMBFromModel` in [DetermineBasalaimiSMB2],
 * through [modelValue]. That is where the output of the shipped UAM model is made, and every path that
 * reads it (`work.predictedSMB`, the hypo and post-hypo guards, the executor, `neuralnetwork5`,
 * `finalizeAndCapSMB`) reads the plugin value in the same way (decision D7-8).
 *
 * Rule D7-7: the plugin value enters the dose UPSTREAM of every AIMI guard and cap. Today no cap
 * runs between the UAM model output and this point, and [modelValue] applies `min(value, maxSMB)` with
 * the same maxSMB choice as the executor. **If a cap is ever added upstream of
 * `calculateSMBFromModel`, it must also be applied to the plugin value here.** This rule is checked
 * in code review.
 *
 * ## Calls
 *
 * The tick calls [MlSmbAdjuster.predictValue] exactly once and [MlSmbAdjuster.reportFinal] once:
 * - [modelValue], from `calculateSMBFromModel`: the first call of the tick asks the plugin, with the
 *   UAM model output as the baseline. `calculateSMBFromModel` runs more than once per tick
 *   (`neuralnetwork5` calls it again), so the answer is kept for the whole tick;
 * - [endOfTick], at the end of `determine_basal`: if the tick never reached `calculateSMBFromModel`,
 *   the call is made here so the plugin still sees the tick. There is no UAM model output on such a
 *   tick, so the baseline is sent as NaN (stored as null: "not computed"), and the answer is ignored;
 * - [finish], from [OpenAPSAIMIPlugin] after the loop interval hold: the same call if it was not
 *   made yet (a tick that failed or was skipped), then `reportFinal` with the SMB really decided.
 *
 * An object is used for one tick only, and AIMI runs one tick at a time, so no locking is needed.
 */
class AimiMlTick(
    private val adjuster: MlSmbAdjuster,
    /** End of insulin action of the effective profile, in hours. Not OapsProfileAimi.dia. */
    private val insulinEndHours: Double?,
    private val uamMemory: AimiMlUamMemory = AimiMlUamMemory(),
) {

    private class Inputs(
        val timestamp: Long,
        val glucoseStatus: GlucoseStatus,
        val iobU: Double?,
        val cobG: Double?,
        val lastCarbTimeMs: Long,
        val slopeFromMinDeviation: Double,
        val autosensRatio: Double?,
        val profile: OapsProfileAimi,
    )

    private var inputs: Inputs? = null

    /** True once the plugin has been called on this tick (one call per tick). */
    private var called = false

    /** The answer of the one [MlSmbAdjuster.predictValue] call of [modelValue], kept for the tick. */
    private var valueAnswer: MlSmbValue? = null

    /**
     * The SMB cap of [valueCapU], read once on the first [modelValue] call that has an rT and kept
     * for the whole tick. A later call (`neuralnetwork5`) can see maxSMB raised by the meal advisor
     * one-shot, so the cap is never read again. null: not finite.
     */
    private var tickCapU: Double? = null

    /** True when the cap could not be read on the first call: the UAM model value is kept for the whole tick. */
    private var tickCapFailed = false
    private var finished = false

    /**
     * Spec 7 D7-19: the UAM model value of the tick when the dose came from the direct trial, else null.
     * Set by [modelValue] only when the direct answer was really used.
     */
    private var directUamModelU: Float? = null

    /** The reference reported on this tick, so it is sent once only. */
    private var referenceReported = false

    /** Start of the tick: the inputs the request needs on every path. */
    internal fun begin(
        timestamp: Long,
        glucoseStatus: GlucoseStatus,
        iobU: Double?,
        mealData: MealData,
        autosensRatio: Double?,
        profile: OapsProfileAimi,
    ) {
        inputs = Inputs(
            timestamp = timestamp,
            glucoseStatus = glucoseStatus,
            iobU = iobU,
            cobG = mealData.mealCOB,
            lastCarbTimeMs = mealData.lastCarbTime,
            slopeFromMinDeviation = mealData.slopeFromMinDeviation,
            autosensRatio = autosensRatio,
            profile = profile,
        )
    }

    /**
     * The VALUE mode entry point (spec 7 section 2.1), called by `calculateSMBFromModel` with
     * [uamModelU], the output of the shipped UAM model that the host computed in any case.
     *
     * Rule D7-7 (see the class KDoc): the value returned here is used UPSTREAM of every AIMI guard
     * and cap, which all still apply to it. A cap added one day upstream of this point must also be
     * applied to the plugin value here.
     *
     * - The first call of the tick that has an [rT] calls [MlSmbAdjuster.predictValue] once, with
     *   the UAM model output as the baseline. Later calls of the same tick reuse that answer and never
     *   call the plugin again. A call without [rT] before that (none today) does not call the
     *   plugin and returns [uamModelU].
     * - The plugin value is used only when the answer is [MlValueState.ACTIVE], finite and >= 0,
     *   and then as `min(value, maxSMB)`, maxSMB from [cap] and [valueCapU]. [cap] is read once, on
     *   the first call (before the request is built, the request carries it as
     *   [MlSmbRequest.maxSmbU]), and that cap is used for every later call of the tick.
     * - Anything else (no answer, [MlValueState.SHADOW], NaN, a negative value, an exception in the
     *   plugin, in [state] or in [cap]) returns [uamModelU] itself: exactly the behaviour without the
     *   plugin.
     */
    internal fun modelValue(
        uamModelU: Float,
        rT: RT?,
        cap: () -> AimiMlValueCap,
        log: (String) -> Unit,
        state: () -> AimiMlTickState,
    ): Float {
        val firstCall = !called
        if (firstCall) {
            if (rT == null) return uamModelU
            tickCapU = try {
                valueCapU(cap(), inputs?.slopeFromMinDeviation)
            } catch (e: Exception) {
                tickCapFailed = true
                log("ML: SMB cap not readable, UAM model value kept: ${e.message}")
                null
            }
            valueAnswer = callPredict(request(rT, uamModelU.toDouble(), readState(state, log), MlHeadMode.VALUE, maxSmbU = tickCapU), log)
        }
        val answer = valueAnswer ?: return uamModelU
        if (tickCapFailed) return uamModelU
        val capU = tickCapU
        val chosen = chooseValue(uamModelU, answer, capU)
        // The direct trial gave the dose (the same test as [chooseValue]): the host must not refine it (D7-19).
        directUamModelU = if (answer.direct && answer.state == MlValueState.ACTIVE && usable(answer.valueU) && capU != null && usable(capU)) uamModelU else null
        if (firstCall) {
            val model = answer.modelId
            when {
                answer.state != MlValueState.ACTIVE -> log("ML: value ${answer.valueU} U in shadow, UAM model value $uamModelU U kept (model $model)")
                !usable(answer.valueU)              -> log("ML: value ${answer.valueU} U ignored, UAM model value $uamModelU U kept (model $model)")
                capU == null || !usable(capU)       -> log("ML: no usable SMB cap ($capU), UAM model value $uamModelU U kept (model $model)")
                else                                -> log("ML: value $chosen U used instead of the UAM model value $uamModelU U (plugin ${answer.valueU} U, cap $capU U, model $model)")
            }
        }
        return chosen
    }

    /**
     * Spec 7 D7-19: the UAM model value of the tick when the direct trial gave the dose (the host then skips
     * `neuralnetwork5` for the dose and runs it on this value only to build the reference), else null.
     */
    internal fun directTrialUamModelU(): Float? = directUamModelU

    /**
     * Spec 7 D7-19: reports the SMB AIMI would propose without any plugin model (UAM model refined by
     * `neuralnetwork5`), before the guards. Once per tick; a failure only logs.
     */
    internal fun reportReference(rT: RT, referenceU: Float, log: (String) -> Unit) {
        if (referenceReported) return
        referenceReported = true
        try {
            adjuster.reportReference(HOST_ID, timestamp(rT), referenceU.toDouble().takeIf { it.isFinite() })
        } catch (e: Exception) {
            log("ML: reportReference failed: ${e.message}")
        }
    }

    /**
     * End of `determine_basal`, still inside the tick. If the tick did not reach
     * `calculateSMBFromModel`, the plugin gets its one call now, with no baseline (NaN) and the
     * prediction of the tick. The answer is ignored: there is no model value to replace.
     */
    internal fun endOfTick(rT: RT, log: (String) -> Unit, state: () -> AimiMlTickState) {
        if (called) return
        callPredict(request(rT, Double.NaN, readState(state, log), MlHeadMode.VALUE), log)
    }

    /**
     * End of the tick, after the last change [OpenAPSAIMIPlugin] makes to the SMB. Makes the call
     * with no baseline if no other call was made (a tick that failed or was skipped), then reports the
     * SMB really decided (rule A10): rT.units, or 0.0 when there is no SMB.
     */
    fun finish(rT: RT, log: (String) -> Unit) {
        if (finished) return
        finished = true
        if (!called) callPredict(request(rT, Double.NaN, null, MlHeadMode.VALUE), log)
        val finalSmbU = rT.units ?: 0.0
        try {
            adjuster.reportFinal(HOST_ID, timestamp(rT), finalSmbU.takeIf { it.isFinite() })
        } catch (e: Exception) {
            log("ML: reportFinal failed: ${e.message}")
        }
    }

    // A12: the plugin promises never to throw. A loop tick must not be lost if it does anyway.
    private fun callPredict(request: MlSmbRequest, log: (String) -> Unit): MlSmbValue? {
        called = true
        return try {
            adjuster.predictValue(request)
        } catch (e: Exception) {
            log("ML: predictValue failed, UAM model value kept: ${e.message}")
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

    /** The request of spec 6 section 3.2 and spec 7. Values the tick did not compute are null, never 0. */
    private fun request(rT: RT, baselineSmbU: Double, state: AimiMlTickState?, headMode: MlHeadMode, maxSmbU: Double? = null): MlSmbRequest {
        val inputs = inputs
        val glucoseStatus = inputs?.glucoseStatus
        val profile = inputs?.profile
        val steps = state?.steps
        // Spec 7 section 4.1: available only when all six windows are known (a measured 0 is known).
        val stepsAvailable = steps != null && steps.allKnown
        val meal = if (state != null && state.mealFieldsRead && inputs != null) mealSignalOf(state, inputs) else null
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
            // Spec 7 section 4: no source, or a partial answer, means null and not available, never 0 steps.
            steps5m = if (stepsAvailable) steps?.steps5 else null,
            steps10m = if (stepsAvailable) steps?.steps10 else null,
            steps15m = if (stepsAvailable) steps?.steps15 else null,
            steps30m = if (stepsAvailable) steps?.steps30 else null,
            steps60m = if (stepsAvailable) steps?.steps60 else null,
            steps180m = if (stepsAvailable) steps?.steps180 else null,
            stepsAvailable = stepsAvailable,
            mealSignal = meal?.kind,
            mealSignalTag = meal?.tag,
            mealSignalAgeMin = meal?.ageMin,
            headMode = headMode,
            maxSmbU = maxSmbU.finiteOrNull(),
        )
    }

    /**
     * The meal signal of this tick (spec 7 section 5). A first wave with no declared meal and no carbs
     * is a UAM detection: its time is kept in [uamMemory] for the next ticks.
     */
    private fun mealSignalOf(state: AimiMlTickState, inputs: Inputs): AimiMlMealSignal? {
        val nowMs = inputs.timestamp
        val carbsAgeMin = SmbMlTick.carbsMealSignalAgeMin(inputs.lastCarbTimeMs, nowMs)
        // Meal phase not computed: a detection on this tick is unknown. When one was possible (no
        // declared meal, no carbs), the signal is unknown, never "no meal" or an older detection.
        if (!state.uamKnown && isUamDetection(rawFirstWave = true, declaredMealActive = state.declaredMealActive, carbsAgeMin = carbsAgeMin)) return null
        if (state.uamKnown && isUamDetection(state.rawFirstWave, state.declaredMealActive, carbsAgeMin)) uamMemory.lastDetectedAtMs = nowMs
        return mealSignal(
            nowMs = nowMs,
            carbsAgeMin = carbsAgeMin,
            declaredMealAgeMin = state.declaredMealAgeMin,
            declaredMealKeyword = state.declaredMealKeyword,
            lastUamDetectedAtMs = uamMemory.lastDetectedAtMs,
        )
    }

    /** One meal signal: [kind] and [tag] are null when [ageMin] is [MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN] (no signal). */
    internal class AimiMlMealSignal(val kind: MlMealSignal?, val tag: String?, val ageMin: Int)

    companion object {

        /** Rule A1. Written in the sample table, the registry and the model artifact. Never change it. */
        const val HOST_ID = "AIMI"

        /**
         * Rule A2. 3 = VALUE mode (spec 7 section 2.1, point 6): the baseline is the output of
         * the shipped UAM model. Versions 1 and 2 belong to the RESIDUAL capture of spec 6.
         */
        const val HOST_BASELINE_VERSION = 3

        /** Index of the +30 min point in a curve with one point every 5 minutes (index 0 = now). */
        private const val INDEX_30_MIN = 6

        /** Two terminals closer than this are the same value (spec 6, H6-1). */
        private const val SAME_TERMINAL_MGDL = 0.5

        /** BG above which the executor may use the high BG cap on a rise (`executeSmbInstruction`). */
        private const val HIGH_BG_CAP_MIN_BG_MGDL = 120.0

        /** BG above which the executor uses the high BG cap in a meal mode. */
        private const val MEAL_MODE_CAP_MIN_BG_MGDL = 100.0

        /** Minimal UAM slope for the high BG cap. */
        private const val HIGH_BG_CAP_MIN_SLOPE = 1.0

        private fun usable(valueU: Double): Boolean = valueU.isFinite() && valueU >= 0.0

        /**
         * The dose of the tick in VALUE mode (spec 7 section 2.1, point 3): the plugin value only when
         * [answer] is [MlValueState.ACTIVE], finite and >= 0, and then `min(value, capU)`. In every
         * other case [uamModelU] itself, unchanged.
         */
        internal fun chooseValue(uamModelU: Float, answer: MlSmbValue?, capU: Double?): Float {
            if (answer == null || answer.state != MlValueState.ACTIVE) return uamModelU
            if (!usable(answer.valueU)) return uamModelU
            val cap = capU?.takeIf { usable(it) } ?: return uamModelU
            return min(answer.valueU, cap).toFloat()
        }

        /**
         * maxSMB for the plugin value: the same choice as `executeSmbInstruction`.
         * - the high BG cap when BG > 120 with a UAM slope >= 1 and no honeymoon, or in a meal, lunch,
         *   dinner or high carb mode with BG > 100;
         * - else the normal cap.
         *
         * The meal advisor one-shot raise (to 10 U and more) is not known yet at this point of the tick,
         * so it is never used here: the value can only be lower than what the executor would allow.
         * An unknown slope never selects the high BG cap. Returns null when the cap is not finite.
         */
        internal fun valueCapU(cap: AimiMlValueCap, slopeFromMinDeviation: Double?): Double? {
            val rising = slopeFromMinDeviation != null && slopeFromMinDeviation.isFinite() && slopeFromMinDeviation >= HIGH_BG_CAP_MIN_SLOPE
            val useHighBgCap = (cap.bgMgdl > HIGH_BG_CAP_MIN_BG_MGDL && !cap.honeymoon && rising) ||
                (cap.mealModeActive && cap.bgMgdl > MEAL_MODE_CAP_MIN_BG_MGDL)
            return (if (useHighBgCap) cap.maxSmbHighBgU else cap.maxSmbU).finiteOrNull()
        }

        /**
         * A UAM detection (spec 7 section 5, `UAM_DETECTED`): the raw meal classification saw a first
         * wave, no meal is declared, and no carbs were entered in the last 120 minutes. The FIRST_WAVE
         * of an announced meal is not a detection: that meal already has its own signal.
         */
        internal fun isUamDetection(rawFirstWave: Boolean, declaredMealActive: Boolean, carbsAgeMin: Int): Boolean =
            rawFirstWave && !declaredMealActive && carbsAgeMin >= MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN

        /**
         * The last meal signal of the last 120 minutes (spec 7 section 5).
         * - [carbsAgeMin]: from `SmbMlTick.carbsMealSignalAgeMin`, 120 when there is none. AAPS does not
         *   count 0 g entries in `MealData.lastCarbTime`. Known gap (spec 7 section 8, open question):
         *   AAPS counts every entry that is not 0 g, so a NEGATIVE carbs entry also gives a CARBS
         *   signal. `IobCobCalculatorPlugin` is not changed for the plugin.
         * - [declaredMealAgeMin] and [declaredMealKeyword]: the last AIMI meal mode note; the keyword is
         *   the tag.
         * - [lastUamDetectedAtMs]: 0 when AIMI never detected one.
         *
         * The newest signal wins. On the same age, carbs come first, then the meal mode, then UAM.
         * With no signal younger than 120 minutes: no kind and an age of 120.
         */
        internal fun mealSignal(
            nowMs: Long,
            carbsAgeMin: Int,
            declaredMealAgeMin: Long?,
            declaredMealKeyword: String?,
            lastUamDetectedAtMs: Long,
        ): AimiMlMealSignal {
            val window = MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN
            var best = AimiMlMealSignal(null, null, window)
            if (carbsAgeMin in 0 until window) best = AimiMlMealSignal(MlMealSignal.CARBS, null, carbsAgeMin)
            val mealAge = declaredMealAgeMin?.takeIf { it in 0L until window.toLong() }?.toInt()
            if (mealAge != null && mealAge < best.ageMin) best = AimiMlMealSignal(MlMealSignal.MEAL_MODE, declaredMealKeyword, mealAge)
            if (lastUamDetectedAtMs > 0L) {
                val uamAgeMs = nowMs - lastUamDetectedAtMs
                if (uamAgeMs >= 0L) {
                    val uamAge = uamAgeMs / 60_000L
                    if (uamAge < best.ageMin) best = AimiMlMealSignal(MlMealSignal.UAM_DETECTED, null, uamAge.toInt())
                }
            }
            return best
        }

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
         *
         * When these rules give null, [pkpdEventualSeries] is tried: the PKPD hybrid series of the last
         * `computePkpdPredictions` of the tick, whose last point that call wrote to rT.eventualBG. When
         * eventualBG still equals that last point, eventualBG is on this curve: its 7th point. This is
         * the tick that stopped on a safety return (HardBrake, LGS) before any dose terminal was
         * published: the prediction was made, only the snapshot is missing. A value lifted by the
         * clamp or the plateau floor is on no curve, so it does not match and stays null.
         */
        internal fun predBg30(
            tickEventualMgdl: Double?,
            snapshot: DoseTerminalSnapshot?,
            pkpdEventualMgdl: Double?,
            scenarioBest: ScenarioProjectionCurve?,
            hybrid: List<Double>?,
            pkpdEventualSeries: List<Int>? = null,
        ): Double? =
            predBg30FromSnapshot(tickEventualMgdl, snapshot, pkpdEventualMgdl, scenarioBest, hybrid)
                ?: predBg30FromEventualSeries(tickEventualMgdl, pkpdEventualSeries)

        private fun predBg30FromSnapshot(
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

        private fun predBg30FromEventualSeries(tickEventualMgdl: Double?, series: List<Int>?): Double? {
            val eventual = tickEventualMgdl.finiteOrNull() ?: return null
            val end = series?.lastOrNull() ?: return null
            if (abs(eventual - end) > SAME_TERMINAL_MGDL) return null
            return series.getOrNull(INDEX_30_MIN)?.toDouble()
        }

        private fun Double?.finiteOrNull(): Double? = this?.takeIf { it.isFinite() }
    }
}
