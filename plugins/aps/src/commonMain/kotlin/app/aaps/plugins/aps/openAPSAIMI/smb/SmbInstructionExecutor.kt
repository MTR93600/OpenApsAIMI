package app.aaps.plugins.aps.openAPSAIMI.smb

import app.aaps.core.data.math.exp
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt0
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdLogRow
import app.aaps.plugins.aps.openAPSAIMI.pkpd.PkPdRuntime
import app.aaps.plugins.aps.openAPSAIMI.safety.HighBgOverride
import app.aaps.plugins.aps.openAPSAIMI.smb.SmbDampingUsecase
import app.aaps.plugins.aps.openAPSAIMI.smb.SmbQuantizer
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import kotlin.math.max
import kotlin.math.min

object SmbInstructionExecutor {

    data class Input(
        val rh: TextResolver,
        val preferences: Preferences,
        val csvFile: AimiPath,
        val rT: RT,
        val consoleLog: MutableList<String>,
        val consoleError: MutableList<String>,
        val combinedDelta: Double,
        val shortAvgDelta: Float,
        val longAvgDelta: Float,
        val profile: OapsProfileAimi,
        val glucoseStatus: GlucoseStatusAIMI,
        val bg: Double,
        val delta: Double,
        val iob: Float,
        val basalaimi: Float,
        val initialBasal: Double,
        val honeymoon: Boolean,
        val hourOfDay: Int,
        val mealTime: Boolean,
        val bfastTime: Boolean,
        val lunchTime: Boolean,
        val dinnerTime: Boolean,
        val highCarbTime: Boolean,
        val snackTime: Boolean,
        val sleepTime: Boolean,
        val recentSteps5Minutes: Int?,
        val recentSteps10Minutes: Int,
        val recentSteps30Minutes: Int,
        val recentSteps60Minutes: Int,
        val recentSteps180Minutes: Int,
        val averageBeatsPerMinute: Double,
        val averageBeatsPerMinute60: Double,
        val pumpAgeDays: Int,
        val sens: Double,
        val tp: Int,
        val variableSensitivity: Float,
        val targetBg: Double,
        val predictedBg: Float,
        val eventualBg: Double,
        val maxSmb: Double,
        val maxIob: Double,
        val predictedSmb: Float,
        val modelValue: Float,
        val mealData: MealData,
        val pkpdRuntime: PkPdRuntime?,
        val sportTime: Boolean,
        /** Sport thérapie ou activité AIMI : pas de HighBgOverride ni SMB forcé par override. */
        val exerciseInsulinLockout: Boolean = false,
        val lateFatRiseFlag: Boolean,
        val highCarbRunTime: Long?,
        val threshold: Double?,
        val dateUtil: DateUtil,
        val currentTime: Long,
        /** The local hour of the tick, 0 to 23. */
        val currentHour: Int,
        val windowSinceDoseInt: Int,
        val currentInterval: Int?,
        val insulinStep: Float,
        val highBgOverrideUsed: Boolean,
        val profileCurrentBasal: Double,
        val cob: Float,
        val globalReactivityFactor: Double,  // 🎯 NEW: From UnifiedReactivityLearner
        val isConfirmedHighRise: Boolean = false, // 🚀 NEW: For meal confirmation
        /** Min BG (mg/dL) in lookback window; used for post-hypo MPC/PI blend dampening. */
        val minBgLookbackMgdl: Double = Double.MAX_VALUE,
        /** A lookback minimum under this is a recent low for the blend. Lower in pregnancy (see `PostHypoThreshold`). */
        val postHypoLowMgdl: Double = SmbMpcPiBlend.POST_HYPO_BG_THRESHOLD_MGDL,
        /**
         * Spec 7 D7-19: the TFLite value of the tick when the ML direct trial gave [predictedSmb], else
         * null. Not null: the refinement (`neuralnetwork5`) does not change the dose; it runs on this
         * value only to build the reference.
         */
        val mlTrialUamModelU: Float? = null,
    )

    data class Hooks(
        val refineSmb: (Float, Float, Float, Float, OapsProfileAimi) -> Float,
        // ❌ adjustFactors REMOVED: UnifiedReactivityLearner replaces time-based factors
        val calculateAdjustedDia: (Float, Int, Int?, Float, Float, Float, Double) -> Double,
        val costFunction: (Double, Double, Double, Int, Double, Double) -> Double,
        val applySafety: (MealData, Float, Double?, StringBuilder?, PkPdRuntime?, Boolean, Boolean, Boolean) -> Float,
        val runtimeToMinutes: (Long?) -> Int,
        val computeHypoThreshold: (Double, Int?) -> Double,
        val isBelowHypo: (Double, Double, Double, Double, Double) -> Boolean,
        /** Stages the training row of this tick. The label is NOT passed: it is stamped at the tick tail. */
        val logDataMl: (Float) -> Unit,
        val logData: (Float, Float) -> Unit,
        /** Takes the row of the PK/PD log of this tick. The executor writes no file. */
        val logPkpd: (PkPdLogRow) -> Unit,
        val roundBasal: (Double) -> Double,
        val roundDouble: (Double, Int) -> Double,
        /** Spec 7 D7-19: the SMB AIMI proposes without any plugin model, before its guards (the reference). */
        val reportReference: (Float) -> Unit = {},
    )

    data class Result(
        val predictedSmb: Float,
        val basal: Double,
        val finalSmb: Float,
        val highBgOverrideUsed: Boolean,
        val newSmbInterval: Int?
    )

    /** The result of the `neuralnetwork5` step: the dose that goes on, the reference of D7-19, the raw refined value. */
    internal data class MlRefineStep(val doseU: Float, val referenceU: Float, val refinedU: Float)

    /**
     * Spec 7 D7-19. Without a trial ([trialTfliteU] null) [refine] runs on [predictedSmb] and its value
     * is the dose, as before. With a trial [refine] runs on the TFLite value only to build the
     * reference, and the dose stays [predictedSmb] (the trial value). The reference is the refined
     * value, or the value it was given when the refinement is not a finite number.
     */
    internal fun mlRefineStep(predictedSmb: Float, trialTfliteU: Float?, refine: (Float) -> Float): MlRefineStep {
        val input = trialTfliteU ?: predictedSmb
        val refined = refine(input)
        val reference = refined.takeIf { it.isFinite() } ?: input
        return MlRefineStep(doseU = if (trialTfliteU == null) refined else predictedSmb, referenceU = reference, refinedU = refined)
    }

    fun execute(input: Input, hooks: Hooks): Result {
        var predictedSmb = input.predictedSmb
        var basal = input.initialBasal

        val trainingEnabled = input.preferences.get(BooleanKey.OApsAIMIMLtraining)
        val trialTflite = input.mlTrialUamModelU
        if (trainingEnabled) {
            // 🧠 ML Refinement (O(1) — no disk IO, model is pre-loaded in memory)
            // AimiSmbTrainer returns predictedSmb unchanged if model is null/circuit open/throws.
            // D7-19: with the direct trial the refinement runs on the TFLite value, for the reference only.
            val step = mlRefineStep(predictedSmb, trialTflite) { value ->
                hooks.refineSmb(input.combinedDelta.toFloat(), input.shortAvgDelta, input.longAvgDelta, value, input.profile)
            }
            hooks.reportReference(step.referenceU)
            if (trialTflite == null) {
                val isModelActive = step.refinedU != predictedSmb
                input.rT.reason.appendLine(
                    input.rh.gs(
                        ApsStrings.reason_ai_file,
                        if (isModelActive) "✔" else "⏳",
                        aimiFmt2(step.refinedU.takeIf { it.isFinite() } ?: predictedSmb)
                    )
                )
            } else {
                input.rT.reason.appendLine(input.rh.gs(ApsStrings.reason_ml_direct_trial, aimiFmt2(predictedSmb), aimiFmt2(step.referenceU)))
            }
            predictedSmb = step.doseU

            val maxIobPref = input.preferences.get(DoubleKey.ApsSmbMaxIob)
            if (input.bg > 170 && input.delta > 4 && input.iob < maxIobPref) {
                input.rT.reason.appendLine(
                    input.rh.gs(
                        ApsStrings.reason_boost_hyper,
                        input.bg.toInt(),
                        input.delta
                    )
                )
                predictedSmb *= 1.7f
            } else if (input.bg > 150 && input.delta > 3 && input.iob < maxIobPref) {
                input.rT.reason.appendLine(
                    input.rh.gs(
                        ApsStrings.reason_boost_hyper_2,
                        input.bg.toInt(),
                        input.delta
                    )
                )
                predictedSmb *= 1.5f
            }

            basal = when {
                input.honeymoon && input.bg < 170 -> input.basalaimi * 1.0
                else -> input.basalaimi.toDouble()
            }
            basal = hooks.roundBasal(basal)
        } else {
            hooks.reportReference(trialTflite ?: predictedSmb)
            input.rT.reason.appendLine(input.rh.gs(ApsStrings.reason_ml_training))
        }

        var smbToGive = if (input.bg > 130 && input.delta > 2 && predictedSmb == 0.0f) {
            input.modelValue
        } else {
            predictedSmb
        }
        if (input.honeymoon && input.bg < 170) {
            smbToGive *= 0.8f
        }

        // ❌ TIME-BASED REACTIVITY REMOVED (replaced by UnifiedReactivityLearner in DetermineBasalAIMI2)
        // Previously: morningFactor, afternoonFactor, eveningFactor, hyperFactor
        // Now: UnifiedReactivityLearner.globalFactor is applied BEFORE this executor

        // ✅ MEAL-CONTEXT FACTORS (NOW RESPECTING REACTIVITY!)
        // These adjust SMB for specific meal types (breakfast vs dinner etc.)
        // 🔧 FIX: Multiply by globalReactivityFactor to respect user's learned reactivity preference
        // ✅ MEAL-CONTEXT FACTORS (NOW STRICTLY RESPECTING MANUAL PREFS)
        // 🔧 FIX: Decouple Prefs from GlobalFactor initially to resolve conflicts properly
        val hcfRaw = input.preferences.get(DoubleKey.OApsAIMIHCFactor) / 100.0
        val mealRaw = input.preferences.get(DoubleKey.OApsAIMIMealFactor) / 100.0
        val bfRaw = input.preferences.get(DoubleKey.OApsAIMIBFFactor) / 100.0
        val lunchRaw = input.preferences.get(DoubleKey.OApsAIMILunchFactor) / 100.0
        val dinRaw = input.preferences.get(DoubleKey.OApsAIMIDinnerFactor) / 100.0
        val snackRaw = input.preferences.get(DoubleKey.OApsAIMISnackFactor) / 100.0
        val sleepRaw = input.preferences.get(DoubleKey.OApsAIMIsleepFactor) / 100.0

        // 🧠 Centralized Reactivity Resolver
        fun resolveFactor(manualFactor: Double, learnerFactor: Double, modeName: String): Double {
            // 1. If Manual Mode is Neutral (1.0), fully trust Learner
            if (kotlin.math.abs(manualFactor - 1.0) < 0.01) {
                input.consoleLog.add(
                    "🧠 React: mode=$modeName manual=${aimiFmt2(manualFactor)} learner=${aimiFmt2(learnerFactor)} => resolved=${aimiFmt2(learnerFactor)} (neutral-manual)"
                )
                return learnerFactor
            }

            // 2. Conflict Resolution: User vs Learner
            val userWantsLess = manualFactor < 1.0
            val learnerWantsMore = learnerFactor > 1.0

            val userWantsMore = manualFactor > 1.0
            val learnerWantsLess = learnerFactor < 1.0

            val resolved = if (userWantsLess && learnerWantsMore) {
                // User says "Easy", Learner says "Push" -> Trust User + 10% cap on Learner
                // Ex: User 0.7, Learner 1.5 -> 0.7 * 1.1 = 0.77 (Instead of 1.05)
                manualFactor * learnerFactor.coerceAtMost(1.1)
            } else if (userWantsMore && learnerWantsLess) {
                // User says "Push", Learner says "Easy" -> Trust User + 10% floor on Learner
                manualFactor * learnerFactor.coerceAtLeast(0.9)
            } else {
                // Aligned (both Up or both Down) -> Combine fully
                manualFactor * learnerFactor
            }

            // Log decision for transparency
            input.consoleLog.add(
                "🧠 React: mode=$modeName(${aimiFmt2(manualFactor)}) learn=${aimiFmt2(learnerFactor)} => final=${aimiFmt2(resolved)}"
            )

            return resolved
        }

        val highcarbfactor = resolveFactor(hcfRaw, input.globalReactivityFactor, "HighCarb")
        val mealfactor = resolveFactor(mealRaw, input.globalReactivityFactor, "Meal")
        val bfastfactor = resolveFactor(bfRaw, input.globalReactivityFactor, "Breakfast")
        val lunchfactor = resolveFactor(lunchRaw, input.globalReactivityFactor, "Lunch")
        val dinnerfactor = resolveFactor(dinRaw, input.globalReactivityFactor, "Dinner")
        val snackfactor = resolveFactor(snackRaw, input.globalReactivityFactor, "Snack")
        val sleepfactor = resolveFactor(sleepRaw, input.globalReactivityFactor, "Sleep")
        // No-Mode default: Pure Learner
        val defaultFactor = input.globalReactivityFactor

        // Capture factor BEFORE calculation to use it in Safety Override logic
        val factors = when {
            input.highCarbTime -> highcarbfactor
            input.mealTime -> mealfactor
            input.bfastTime -> bfastfactor
            input.lunchTime -> lunchfactor
            input.dinnerTime -> dinnerfactor
            input.snackTime -> snackfactor
            input.sleepTime -> sleepfactor
            else -> defaultFactor
        }.coerceIn(0.60, 1.60)

        val manualSelected = when {
            input.highCarbTime -> hcfRaw
            input.mealTime -> mealRaw
            input.bfastTime -> bfRaw
            input.lunchTime -> lunchRaw
            input.dinnerTime -> dinRaw
            input.snackTime -> snackRaw
            input.sleepTime -> sleepRaw
            else -> 1.0
        }
        input.consoleLog.add(
            "🧠 ReactTrace: mode=${when {
                input.highCarbTime -> "HighCarb"
                input.mealTime -> "Meal"
                input.bfastTime -> "Breakfast"
                input.lunchTime -> "Lunch"
                input.dinnerTime -> "Dinner"
                input.snackTime -> "Snack"
                input.sleepTime -> "Sleep"
                else -> "Default"
            }} manual=${aimiFmt2(manualSelected)} learner=${aimiFmt2(input.globalReactivityFactor)} resolved=${aimiFmt2(factors)}"
        )

        fun Float.atLeast(min: Float) = if (this < min) min else this

        val base = smbToGive

        // Apply meal-context factors
        smbToGive = when {
            input.honeymoon && input.bg > 160 && input.delta > 4 && input.iob < 0.7 && (input.hourOfDay == 23 || input.hourOfDay in 0..10) ->
                base.atLeast(0.15f)

            // ⚠️ Safety Override: Very fast rise > 120 -> Force Basal-level SMB
            // BUT: Respect factor if it's explicitly REDUCING (safety first)
            // This now covers ALL modes and Normal mode (defaultFactor)
            !input.honeymoon && input.bg > 120 && input.delta > 8 && input.iob < 1.0 && base < 0.05f -> {
                 val safeCapped = input.profileCurrentBasal.toFloat()
                 if (factors < 1.0) safeCapped * factors.toFloat()
                 else safeCapped
            }

            // ✅ Meal factors now respect properly resolved reactivity
            input.highCarbTime -> base * highcarbfactor.toFloat()
            input.mealTime -> base * mealfactor.toFloat()
            input.bfastTime -> base * bfastfactor.toFloat()
            input.lunchTime -> base * lunchfactor.toFloat()
            input.dinnerTime -> base * dinnerfactor.toFloat()
            input.snackTime -> base * snackfactor.toFloat()
            input.sleepTime -> base * sleepfactor.toFloat()

            // 🔧 FIX: Apply globalReactivityFactor in normal mode too!
            else -> base * defaultFactor.toFloat()
        }.coerceAtLeast(0f)

        val currentHour = input.currentHour
        val adjustedDIAInMinutes = hooks.calculateAdjustedDia(
            input.profile.dia.toFloat(),
            currentHour,
            input.recentSteps5Minutes,
            input.averageBeatsPerMinute.toFloat(),
            input.averageBeatsPerMinute60.toFloat(),
            input.pumpAgeDays.toFloat(),
            input.iob.toDouble()
        )
        input.consoleLog.add(
            input.rh.gs(ApsStrings.console_dia_adjusted, adjustedDIAInMinutes)
        )
        val actCurr = input.profile.sensorLagActivity
        val actFuture = input.profile.futureActivity
        val td = adjustedDIAInMinutes
        val deltaGross = hooks.roundDouble(
            (input.glucoseStatus.delta + actCurr * input.sens).coerceIn(0.0, 35.0),
            1
        )
        // Avoid over-amplifying by applying a softened factor in act-target path.
        val actTargetFactor = (1.0 + (factors - 1.0) * 0.5).coerceIn(0.80, 1.30)
        val actTarget = deltaGross / input.sens * actTargetFactor.toFloat()
        val postHypoRecent = input.minBgLookbackMgdl < input.postHypoLowMgdl
        val deltaScore = SmbMpcPiBlend.computeDeltaScore(
            delta = input.glucoseStatus.delta,
            bg = input.bg,
            targetBg = input.targetBg,
            postHypoRecent = postHypoRecent,
        )
        var actMissing = hooks.roundDouble(
            SmbMpcPiBlend.computeActMissing(
                delta = input.glucoseStatus.delta,
                actCurr = actCurr.toDouble(),
                actFuture = actFuture.toDouble(),
                smbToGive = smbToGive.toDouble(),
                actTarget = actTarget.toDouble(),
            ),
            4
        )

        val tpD = input.tp.toDouble()
        val tdD = td.coerceAtLeast(tpD * 2.1)
        val tau = tpD * (1 - tpD / tdD) / (1 - 2 * tpD / tdD)
        val a = 2 * tau / tdD
        val s = 1 / (1 - a + (1 + a) * exp(-tdD / tau))
        var aimiInsReq = actMissing / (s / (tau * tau) * tpD * (1 - tpD / tdD) * exp(-tpD / tau))

        aimiInsReq = aimiInsReq.coerceAtLeast(0.0)
        aimiInsReq = if (aimiInsReq < smbToGive) aimiInsReq else smbToGive.toDouble()
        // 🔒 SAFETY: Cap strict ici aussi pour éviter qu'une heuristique interne ne dépasse le maxSMB
        aimiInsReq = kotlin.math.min(aimiInsReq, input.maxSmb)
        val finalInsulinDose = hooks.roundDouble(aimiInsReq.coerceAtLeast(0.0), 2)

        val doseMin = 0.0
        val doseMax = input.maxSmb
        val horizon = 30
        val insulinSensitivity = input.variableSensitivity.toDouble()

        var optimalDose = doseMin
        var bestCost = Double.MAX_VALUE
        val nSteps = 20

        for (i in 0..nSteps) {
            val candidate = doseMin + i * (doseMax - doseMin) / nSteps
            val cost = hooks.costFunction(
                basal,
                input.bg,
                input.targetBg,
                horizon,
                insulinSensitivity,
                candidate
            )
            if (cost < bestCost) {
                bestCost = cost
                optimalDose = candidate
            }
        }

        val baseKp = 0.2
        val kp = baseKp * (0.5 + deltaScore)
        val error = input.bg - input.targetBg
        val correction = kp * error

        val optimalBasalMpc = (optimalDose + correction).coerceIn(doseMin, doseMax)
        val alpha = SmbMpcPiBlend.computeAlpha(deltaScore)
        val piDoseForBlend = finalInsulinDose.coerceAtLeast(0.0)
        if (postHypoRecent && input.glucoseStatus.delta > SmbMpcPiBlend.FAST_RISE_DELTA_THRESHOLD) {
            input.rT.reason.append(" | Post-hypo blend dampen (minBG<70)")
        }
        input.rT.reason.appendLine(
            input.rh.gs(
                ApsStrings.reason_mpc_pi,
                optimalBasalMpc,
                alpha * 100,
                piDoseForBlend,
                (1 - alpha) * 100
            )
        )
        run {
            val mpcUsed = alpha * optimalBasalMpc.coerceAtLeast(0.0)
            val piUsed = (1 - alpha) * piDoseForBlend
            val denom = mpcUsed + piUsed
            val mpcShare = if (denom > 1e-6) 100.0 * mpcUsed / denom else 0.0
            input.rT.reason.append(" | MPC utile: ${aimiFmt0(mpcShare)}% (alpha=${aimiFmt0(100 * alpha)}%)")
        }
        var smbDecision = SmbMpcPiBlend.blendMpcPi(
            optimalBasalMpc = optimalBasalMpc,
            piDose = piDoseForBlend,
            alpha = alpha,
        ).toFloat()

        val suspectedLateFatMeal = input.highCarbTime && hooks.runtimeToMinutes(input.highCarbRunTime) > 90
        smbDecision = hooks.applySafety(
            input.mealData,
            smbDecision,
            input.threshold,
            input.rT.reason,
            input.pkpdRuntime,
            input.sportTime,
            suspectedLateFatMeal,
            input.isConfirmedHighRise
        )
        input.rT.reason.appendLine(
            input.rh.gs(ApsStrings.smb_final, aimiFmt2(smbDecision))
        )
        val hypoGuard = input.threshold ?: hooks.computeHypoThreshold(
            input.profile.min_bg,
            input.profile.lgsThreshold
        )

        val mealModeRun =
            input.mealTime || input.bfastTime || input.lunchTime || input.dinnerTime || input.highCarbTime
        val hyperPlateauActive = (input.bg >= 130.0 && input.predictedBg.toDouble() >= 130.0) &&
            (input.delta < 1.0 && input.combinedDelta < 3.0) &&
            (input.iob < input.maxSmb)

        val highBgRiseActive =
            ((input.bg >= 120.0 && (input.delta >= 1.5 || input.combinedDelta >= 2.0)) || hyperPlateauActive) &&
                (input.iob < input.maxSmb) &&
                !hooks.isBelowHypo(input.bg, input.predictedBg.toDouble(), input.eventualBg, hypoGuard, input.delta)
        val dampingOut = SmbDampingUsecase.run(
            input.pkpdRuntime,
            SmbDampingUsecase.Input(
                smbDecision = smbDecision.toDouble(),
                exercise = input.sportTime,
                suspectedLateFatMeal = input.lateFatRiseFlag,
                mealModeRun = mealModeRun,
                highBgRiseActive = highBgRiseActive,
                // Best available time-since-meal at this call site: high-carb meal runtime (0 when unknown →
                // full late-fat damping at the preference floor). Lets SmbDamping ramp toward neutral post-meal.
                elapsedSinceMealMin = hooks.runtimeToMinutes(input.highCarbRunTime).toDouble()
            )
        )
        var smbAfterDamping = dampingOut.smbAfterDamping
        val audit = dampingOut.audit
        val dampedRaw = smbAfterDamping
        val isT3cBrittleMode = input.preferences.get(BooleanKey.OApsAIMIT3cBrittleMode)

        input.pkpdRuntime?.let { runtime ->
                        if (!isT3cBrittleMode &&
                                input.bg >= 120.0 &&
                                input.delta >= 0.0 &&
                                runtime.tailFraction < 0.30 &&
                                runtime.fusedIsf <= runtime.profileIsf
                            ) {
                                val boostFactor = 1.20
                                val boosted = smbAfterDamping * boostFactor
                                input.rT.reason.append(
                                        "\nHighBG PKPD boost: tail=${aimiFmt0(runtime.tailFraction * 100.0)}%, scale=${aimiFmt2(runtime.pkpdScale)} → SMB ×${aimiFmt2(boostFactor)} (${aimiFmt2(smbAfterDamping)}→${aimiFmt2(boosted)})"
                                        )
                                smbAfterDamping = boosted
                            } else if (isT3cBrittleMode && runtime.fusedIsf <= runtime.profileIsf) {
                                input.rT.reason.append("\n[T3c Mode] HighBG PKPD boost (20%) is DISABLED.")
                            }
                    }
        var highBgOverrideFlag = false
        var highBgOverrideUsed = input.highBgOverrideUsed
        var newInterval = input.currentInterval

        HighBgOverride.apply(
            bg = input.bg,
            delta = input.delta,
            predictedBg = input.predictedBg.toDouble(),
            eventualBg = input.eventualBg,
            hypoGuard = hypoGuard,
            iob = input.iob.toDouble(),
            maxSmb = input.maxSmb,
            currentDose = smbAfterDamping,
            pumpStep = input.insulinStep.toDouble(),
            exerciseInsulinLockout = input.exerciseInsulinLockout
        ).also { res ->
            smbAfterDamping = res.dose
            if (res.overrideUsed) {
                highBgOverrideFlag = true
                highBgOverrideUsed = true
                newInterval = res.newInterval ?: newInterval
            }
        }

        val finalSmb = SmbQuantizer.quantizeToPumpStep(
            smbAfterDamping.toFloat(),
            input.insulinStep
        )

        val quantized = finalSmb.toDouble()

        val activity = input.pkpdRuntime?.activity
        val activityPct = (activity?.relativeActivity ?: 0.0) * 100.0
        val anticipationPct = (activity?.anticipationWeight ?: 0.0) * 100.0
        val freshnessPct = (activity?.let { (1.0 - it.postWindowFraction).coerceIn(0.0, 1.0) } ?: 0.0) * 100.0
        val activityStage = activity?.stage?.name ?: "n/a"
        input.rT.reason.append(
            "\nPKPD: DIA=${input.pkpdRuntime?.params?.diaHrs?.let { aimiFmt0(it * 60.0) } ?: "n/a"} min, Peak=${input.pkpdRuntime?.params?.peakMin?.let { aimiFmt0(it) } ?: "n/a"} min, Tail=${aimiFmt0((input.pkpdRuntime?.tailFraction ?: 0.0) * 100.0)}%, Activity=${aimiFmt0(activityPct)}% ($activityStage, anticip=${aimiFmt0(anticipationPct)}%, fresh=${aimiFmt0(freshnessPct)}%), ISF(fused)=${input.pkpdRuntime?.fusedIsf?.let { aimiFmt0(it) } ?: "n/a"} (profile=${input.pkpdRuntime?.profileIsf?.let { aimiFmt0(it) } ?: "n/a"}, TDD=${input.pkpdRuntime?.tddIsf?.let { aimiFmt0(it) } ?: "n/a"}, scale=${aimiFmt2(input.pkpdRuntime?.pkpdScale ?: Double.NaN)})"
        )

        val bypassTag = if (audit?.mealBypass == true) " [BYPASS]" else ""
        val highBgTag = if (highBgOverrideFlag) " (HighBG override)" else ""
        if (audit != null) {
            input.rT.reason.append(
                "\nSMB: proposed=${aimiFmt2(smbDecision)} → damped=${aimiFmt2(dampedRaw)} [tail${if (audit.tailApplied) "✔" else "✘"}×${aimiFmt2(audit.tailMult)} (relief=${aimiFmt0(audit.activityRelief * 100.0)}%, ${audit.activityStage.name}), ex${if (audit.exerciseApplied) "✔" else "✘"}×${aimiFmt2(audit.exerciseMult)}, late${if (audit.lateFatApplied) "✔" else "✘"}×${aimiFmt2(audit.lateFatMult)}] → quantized=${aimiFmt2(quantized)}$highBgTag$bypassTag"
            )
        } else {
            input.rT.reason.append(
                "\nSMB: proposed=${aimiFmt2(smbDecision)} → damped=${aimiFmt2(dampedRaw)} → quantized=${aimiFmt2(quantized)}$highBgTag$bypassTag"
            )
        }

        hooks.logDataMl(predictedSmb)
        hooks.logData(predictedSmb, finalSmb)

        input.pkpdRuntime?.let { runtime ->
            val dateStr = input.dateUtil.dateAndTimeString(input.currentTime)
            val epochMin = input.currentTime / 60000
            val tailMultLog = audit?.tailMult
            val exMultLog = audit?.exerciseMult
            val lateMultLog = audit?.lateFatMult

            hooks.logPkpd(
                PkPdLogRow(
                    dateStr = dateStr,
                    epochMin = epochMin,
                    bg = input.bg,
                    delta5 = input.delta,
                    iobU = input.iob.toDouble(),
                    carbsActiveG = input.cob.toDouble(),
                    windowMin = input.windowSinceDoseInt,
                    diaH = runtime.params.diaHrs,
                    peakMin = runtime.params.peakMin,
                    fusedIsf = runtime.fusedIsf,
                    tddIsf = runtime.tddIsf,
                    profileIsf = runtime.profileIsf,
                    tailFrac = runtime.tailFraction,
                    smbProposedU = smbDecision.toDouble(),
                    smbFinalU = quantized,
                    tailMult = tailMultLog,
                    exerciseMult = exMultLog,
                    lateFatMult = lateMultLog,
                    highBgOverride = highBgOverrideFlag,
                    lateFatRise = input.lateFatRiseFlag,
                    quantStepU = input.insulinStep.toDouble(),
                    activityStage = activityStage,
                    activityRelief = audit?.activityRelief,
                    activityFraction = activity?.relativeActivity,
                    anticipation = activity?.anticipationWeight
                )
            )
        }

        return Result(
            predictedSmb = predictedSmb,
            basal = basal,
            finalSmb = finalSmb,
            highBgOverrideUsed = highBgOverrideUsed,
            newSmbInterval = newInterval
        )
    }
}
