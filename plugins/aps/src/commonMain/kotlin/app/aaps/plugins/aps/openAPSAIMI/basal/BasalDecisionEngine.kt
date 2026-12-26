package app.aaps.plugins.aps.openAPSAIMI.basal

import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.AIMIAdaptiveBasal
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt0
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt1
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.model.*
import app.aaps.plugins.aps.openAPSAIMI.safety.SafetyDecision
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.AppScope
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

@SingleIn(AppScope::class)
class BasalDecisionEngine @Inject constructor(
    private val rh: TextResolver,
    private val aimiAdaptiveBasal: AIMIAdaptiveBasal,
    private val basalPlanner: BasalPlanner
) {

    data class Input(
        val bg: Double,
        val profileCurrentBasal: Double,
        val basalEstimate: Double,
        val tdd7P: Double,
        val tdd7Days: Double,
        val variableSensitivity: Double,
        val profileSens: Double,
        /**
         * Commanded sensitivity before any floor, mg/dL per U, or null when unknown.
         *
         * The numerator of the meal-window boost. Not [profileSens]: that one is the commanded value
         * AFTER the floors, so the stress floor raised it and made a protective gesture add insulin —
         * on the tick of 2026-09-21 22:12 the boost was 2.78x instead of 1.69x, 65 % larger.
         *
         * Not the static profile block either, which was the first attempt: the commanded value is
         * bounded below at 0.5 x profile and therefore usually sits UNDER the profile block. Measured
         * on 3083 ticks of three packages, the static value is the larger one on 32.7 % of them, and
         * using it would have grown this basal by a median factor of 1.69, with the largest boost
         * going from 5.13 to 9.31. This value can never be larger than [profileSens], so the fix can
         * only ever make the basal smaller or leave it where it was.
         */
        val preFloorCommandedSens: Double? = null,
        val predictedBg: Double,
        val targetBg: Double, // Added targetBg
        val minBg: Double, // Min BG from profile for LGS fallback
        val lgsThreshold: Double, // Added for Hypo safety
        val eventualBg: Double,
        val iob: Double,
        val maxIob: Double,
        val allowMealHighIob: Boolean,
        val safetyDecision: SafetyDecision,
        val mealData: MealData,
        val delta: Double,
        val shortAvgDelta: Double,
        val longAvgDelta: Double,
        val combinedDelta: Double,
        val bgAcceleration: Double,
        val slopeFromMaxDeviation: Double,
        val slopeFromMinDeviation: Double,
        val forcedBasal: Double,
        val forcedMealActive: Boolean,
        val isMealActive: Boolean,
        val runtimeMinValue: Int,
        val snackTime: Boolean,
        val snackRuntimeMin: Int,
        val fastingTime: Boolean,
        val sportTime: Boolean,
        val honeymoon: Boolean,
        val pregnancyEnable: Boolean,
        val mealTime: Boolean,
        val mealRuntimeMin: Int,
        val bfastTime: Boolean,
        val bfastRuntimeMin: Int,
        val lunchTime: Boolean,
        val lunchRuntimeMin: Int,
        val dinnerTime: Boolean,
        val dinnerRuntimeMin: Int,
        val highCarbTime: Boolean,
        val highCarbRuntimeMin: Int,
        val timenow: Int,
        val sixAmHour: Int,
        /** Steps in the last 5 minutes. `null` means unknown: no step-driven branch may fire on it. */
        val recentSteps5Minutes: Int?,
        val nightMode: Boolean,
        val modesCondition: Boolean,
        val autodrive: Boolean,
        val currentTemp: CurrentTemp,
        val glucoseStatus: GlucoseStatusAIMI?,
        val featuresCombinedDelta: Double?,
        val smbToGive: Double,
        val zeroSinceMin: Int,
        val minutesSinceLastChange: Int,
        val pumpCaps: PumpCaps,
        val auditorConfidence: Double = 0.0,
        /**
         * Horizon de projection du lot 1, en minutes ; `null` = ancienne formulation P+D du
         * [DynamicBasalController]. Renseigné depuis `BooleanKey.OApsAIMIBasalProjectedError`.
         */
        val projectionHorizonMin: Double? = null,
        /**
         * Predicted 5-min delta for the meal-onset detector of the forced early-meal TBR. `null` = the
         * old behaviour, which passed [delta] twice, so one noisy 5-min step decided alone.
         * Set from `BooleanKey.OApsAIMIForcedTbrRealPredDelta`.
         */
        val predictedDelta: Double? = null,
        /** Hold the PI fallback multiplier at ×1.0 when the stack can reach 70, see [DynamicBasalStackCap]. */
        val dynamicStackCapArmed: Boolean = false,
        /** A meal is declared (mode active or note in the last 3–4 h): the stack cap never acts. */
        val declaredMealActive: Boolean = false,
        /** ISF used by the stack cap; `null` disables it. */
        val stackCapIsf: Double? = null,
        /** Let [EngineHyperRateBound] act on the branches it is wired to. Off = shadow only. */
        val engineHyperBoundArmed: Boolean = false,
    )

    data class Helpers(
        val calculateRate: (Double, Double, Double, String) -> Double,
        val calculateBasalRate: (Double, Double, Double) -> Double,
        val detectMealOnset: (Float, Float, Float, Float, Float) -> Boolean,
        val round: (Double, Int) -> Double
    )

    data class Decision(
        val rate: Double,
        val duration: Int,
        val overrideSafety: Boolean,
        /** Stack cap verdict on the PI fallback, `null` when that path did not run. Export only. */
        val piStackCap: DynamicBasalStackCap.Verdict? = null,
        /** [EngineHyperRateBound] verdict, `null` when neither hyper branch ran. Export only. */
        val hyperBound: EngineHyperRateBound.Verdict? = null,
    )

    companion object {
        /** Absolute IOB ceiling (U) above which the early-meal forced TBR is suppressed (anti-stacking). */
        private const val FORCED_TBR_MAX_IOB_U = 3.0
        /** eventualBg must clear the LGS threshold by this margin (mg/dL) before forcing a high TBR. */
        private const val FORCED_TBR_HYPO_MARGIN_MGDL = 15.0
        /** At night, only a genuinely steep rise (delta ≥ this, mg/dL/5m) may force the meal TBR. */
        private const val FORCED_TBR_NIGHT_MIN_DELTA = 8.0
    }

    /**
     * Decides the temp basal of one tick.
     *
     * @param nowMs the time of the tick. It is the time stamp of the context given to the basal
     * planner. This function reads no clock.
     */
    fun decide(
        input: Input,
        rT: RT,
        helpers: Helpers,
        nowMs: Long,
    ): Decision {
        // ===== 0) BasalPlanner d'abord (avec tes modèles LoopContext / BgSnapshot / PumpCaps etc.) =====
        run {
            val gs = input.glucoseStatus
            val bgSnap = BgSnapshot(
                mgdl = gs?.glucose ?: input.bg,
                delta5 = gs?.delta ?: input.delta,
                shortAvgDelta = gs?.shortAvgDelta ?: input.shortAvgDelta,
                longAvgDelta = gs?.longAvgDelta ?: input.longAvgDelta,
                accel = gs?.bgAcceleration ?: input.bgAcceleration,
                r2 = gs?.corrSqu,
                parabolaMinutes = gs?.parabolaMinutes,
                combinedDelta = input.featuresCombinedDelta ?: input.combinedDelta,
                epochMillis = nowMs
            )

            // Capacités pompe passées via Input (dynamique)
            // val pumpCaps = PumpCaps(...) -> now using input.pumpCaps

            val modes = ModeState(
                autodrive = input.autodrive,
                meal = input.mealTime || input.isMealActive,
                breakfast = input.bfastTime,
                lunch = input.lunchTime,
                dinner = input.dinnerTime,
                highCarb = input.highCarbTime,
                snack = input.snackTime,
                sleep = input.nightMode
            )

            val profile = LoopProfile(
                targetMgdl = input.predictedBg,              // non critique ici
                isfMgdlPerU = input.variableSensitivity,    // dispo si tu veux exploiter plus tard
                basalProfileUph = input.profileCurrentBasal,
                lgsThreshold = input.lgsThreshold,
                minBg = input.minBg
            )

            val ctx = LoopContext(
                bg = bgSnap,
                iobU = input.iob,
                cobG = 0.0, // (non utilisé ici)
                profile = profile,
                pump = input.pumpCaps,
                modes = modes,
                settings = AimiSettings(
                    smbIntervalMin = 5,
                    wCycleEnabled = true
                ),
                tdd24hU = input.tdd7Days,   // ou tdd 24h réel si dispo
                eventualBg = input.eventualBg,
                nowEpochMillis = nowMs
            )

            basalPlanner.plan(ctx)?.let { plan ->
                rT.duration = plan.durationMin
                rT.reason.append(" | BasalPlanner: ").append(plan.reason)
                return Decision(
                    rate = plan.rateUph,
                    duration = plan.durationMin,
                    overrideSafety = false
                )
            }
        }

        // ===== 1) Calculs auxiliaires gardés (inchangés) =====
        val basalAdjustmentFactor = interpolateBasal(input.bg, input.combinedDelta)
        val finalBasalRate = computeFinalBasal(
            input.bg,
            input.combinedDelta,
            input.tdd7P.toFloat(),
            input.tdd7Days.toFloat(),
            input.basalEstimate.toFloat()
        )

        var overrideSafety = false
        var chosenRate: Double? = null
        var hyperBound: EngineHyperRateBound.Verdict? = null

        val lastTempIsZero = input.currentTemp.rate == 0.0
        val zeroSinceMin = input.zeroSinceMin
        val minutesSinceLastChange = input.minutesSinceLastChange

        // ===== 2) Délégation AIMIAdaptiveBasal (si GS dispo) =====
        input.glucoseStatus?.let { status ->
            val inAimi = AIMIAdaptiveBasal.Input(
                bg = status.glucose,
                delta = status.delta,
                shortAvgDelta = status.shortAvgDelta,
                longAvgDelta = status.longAvgDelta,
                accel = status.bgAcceleration,
                r2 = status.corrSqu,
                parabolaMin = status.parabolaMinutes,
                combinedDelta = input.featuresCombinedDelta ?: 0.0,
                profileBasal = input.profileCurrentBasal,
                lastTempIsZero = lastTempIsZero,
                zeroSinceMin = zeroSinceMin,
                minutesSinceLastChange = minutesSinceLastChange,
                predictedBg = input.predictedBg,
                auditorConfidence = input.auditorConfidence
            )
            val aimiDecision = aimiAdaptiveBasal.suggest(inAimi)
            aimiDecision.rateUph?.let { candidate ->
                val dur = aimiDecision.durationMin
                if (chosenRate == null) {
                    chosenRate = candidate
                    rT.duration = dur
                    rT.reason.append(" | ").append(aimiDecision.reason)
                } else if (candidate > chosenRate!!) {
                    chosenRate = candidate
                    val currentDuration = rT.duration ?: dur
                    rT.duration = minOf(currentDuration, dur)
                    rT.reason.append(" | override by AIMI+: ").append(aimiDecision.reason)
                }
                val hardCap = 1.8 * input.profileCurrentBasal
                chosenRate = min(chosenRate!!, hardCap)
            }
        }

        // ===== 3) … le reste de ta logique (inchangée) =====
        val inMealFirst30 = input.isMealActive && input.runtimeMinValue in 0..30
        if (input.safetyDecision.basalLS &&
            input.combinedDelta in -1.0..3.0 &&
            input.predictedBg > 130 &&
            input.iob > 0.1 &&
            !inMealFirst30 &&
            !input.forcedMealActive
        ) {
            return Decision(input.profileCurrentBasal, 30, false)
        }

        val mealOnsetDetected = helpers.detectMealOnset(
            input.delta.toFloat(),
            (input.predictedDelta ?: input.delta).toFloat(),
            input.bgAcceleration.toFloat(),
            input.predictedBg.toFloat(),
            input.targetBg.toFloat()
        )
        // Early-meal forced TBR (overrideSafety, 4–5 U/h) fires on a no-carb-announcement user where a
        // dawn rise, sensor noise or post-hypo rebound trips detectMealOnset just like a real meal.
        // These guards are strictly conservative — they can only SUPPRESS the forced boost, never raise it.
        val forcedTbrContextOk = input.modesCondition && input.bg > 100 && input.predictedBg > 110 && input.autodrive
        val forcedTbrIobHeadroomOk = input.iob < FORCED_TBR_MAX_IOB_U                                  // anti-stacking (absolute cap)
        val forcedTbrNotDroppingHypo = input.eventualBg > input.lgsThreshold + FORCED_TBR_HYPO_MARGIN_MGDL
        val forcedTbrNightOk = !input.nightMode || input.delta >= FORCED_TBR_NIGHT_MIN_DELTA           // at night, only a steep rise

        if (mealOnsetDetected &&
            forcedTbrContextOk &&
            forcedTbrIobHeadroomOk &&
            forcedTbrNotDroppingHypo &&
            forcedTbrNightOk
        ) {

            chosenRate = input.forcedBasal
            overrideSafety = true
            rT.reason.append(rh.gs(ApsStrings.reason_early_meal, input.forcedBasal))
            if (input.forcedBasal > 0) {
                 rT.reason.append(" [AD_EARLY_TBR_TRIGGER rate=${input.forcedBasal}]")
            }
        } else {
            if (mealOnsetDetected && forcedTbrContextOk) {
                // Detector fired but a safety guard suppressed the forced TBR — surface which one for field triage.
                rT.reason.append(
                    " [AD_EARLY_TBR_BLOCKED" +
                        (if (!forcedTbrIobHeadroomOk) " iob=${aimiFmt1(input.iob)}>=${aimiFmt1(FORCED_TBR_MAX_IOB_U)}" else "") +
                        (if (!forcedTbrNotDroppingHypo) " evBG=${input.eventualBg.toInt()}<=lgs+${FORCED_TBR_HYPO_MARGIN_MGDL.toInt()}" else "") +
                        (if (!forcedTbrNightOk) " nightDelta=${aimiFmt1(input.delta)}<${aimiFmt1(FORCED_TBR_NIGHT_MIN_DELTA)}" else "") +
                        "]"
                )
            }
            chosenRate = when {
                input.snackTime && input.snackRuntimeMin in 0..30 && input.delta < 10 -> {
                    helpers.calculateRate(input.basalEstimate, input.profileCurrentBasal, 4.0, "SnackTime")
                }
                input.fastingTime -> helpers.calculateRate(input.profileCurrentBasal, input.profileCurrentBasal, input.delta, "FastingTime")
                input.sportTime && input.bg > 169 && input.delta > 4 -> helpers.calculateRate(input.profileCurrentBasal, input.profileCurrentBasal, 1.3, "SportTime")
                input.honeymoon && input.delta in 0.0..6.0 && input.bg in 99.0..141.0 -> helpers.calculateRate(input.profileCurrentBasal, input.profileCurrentBasal, input.delta, "Honeymoon")
                input.bg in 81.0..99.0 && input.delta in 3.0..7.0 && input.honeymoon -> helpers.calculateRate(input.basalEstimate, input.profileCurrentBasal, 1.0, "Honeymoon small-rise")
                input.bg > 120 && input.delta > 0 && input.smbToGive == 0.0 && input.honeymoon -> helpers.calculateRate(input.basalEstimate, input.profileCurrentBasal, 5.0, "Honeymoon corr.")
                else -> chosenRate
            }
        }

        if (chosenRate == null) {
            val predictedLow = input.predictedBg < 80 && input.mealData.slopeFromMaxDeviation <= 0
            val highIobStop = input.iob > input.maxIob && !input.allowMealHighIob
            
            if (predictedLow) {
                if (input.predictedBg < 65) {
                    chosenRate = 0.0
                    overrideSafety = false
                    rT.reason.append(rh.gs(ApsStrings.safety_cut_tbr, input.maxIob))
                } else {
                    chosenRate = input.profileCurrentBasal * 0.25
                    overrideSafety = false
                    rT.reason.append("PredLow 65-80: 25% basal")
                }
            } else if (highIobStop) {
                // High IOB but safe -> Floor instead of 50% fixed? (50% is actually good floor).
                // Ensure it doesn't go to 0 if falling.
                val safeFloor = if (input.delta < -2) 0.0 else input.profileCurrentBasal * 0.5
                chosenRate = safeFloor
                overrideSafety = false
                rT.reason.append("HighIOB: ${if(safeFloor>0) "50%" else "0% (dropping)"} basal")
            } else if (input.iob > input.maxIob && input.allowMealHighIob) {
                chosenRate = max(input.profileCurrentBasal, input.currentTemp.rate)
                rT.reason.append(rh.gs(ApsStrings.reason_meal_hold_profile_basal,
                                                   helpers.round(input.iob, 2), helpers.round(input.maxIob, 2)))
            }
        }

        if (chosenRate == null) {
            when {
                input.bg < input.lgsThreshold -> {
                    chosenRate = 0.0
                    rT.reason.append("BG < LGS threshold (${input.lgsThreshold.toInt()})")
                }
                input.bg in input.lgsThreshold..(input.lgsThreshold + 10.0) -> {
                    if (input.delta > 1.0) {
                        chosenRate = input.profileCurrentBasal * 0.5
                        rT.reason.append("BG ${input.lgsThreshold.toInt()}-${(input.lgsThreshold + 10).toInt()} rising: 50% basal")
                    } else if (input.delta > -2.0) {
                        // Soft LGS Floor: Avoid 0% if not dropping fast
                        chosenRate = input.profileCurrentBasal * 0.3
                        rT.reason.append("BG ${input.lgsThreshold.toInt()}-${(input.lgsThreshold + 10).toInt()} stable: 30% basal")
                    } else {
                        chosenRate = 0.0
                        rT.reason.append("BG ${input.lgsThreshold.toInt()}-${(input.lgsThreshold + 10).toInt()} dropping: 0% basal")
                    }
                }
                input.bg in 80.0..90.0 &&
                    input.slopeFromMaxDeviation <= 0 && input.iob > 0.1 && !input.sportTime -> {
                    if (input.delta < -2.0) {
                        // Was 0.0, now check if we can hold a floor
                        if (input.bg > 85 && input.predictedBg > 80 && input.safetyDecision.isHypoRisk == false) {
                             chosenRate = input.profileCurrentBasal * 0.2
                             rT.reason.append("BG 80-90 fall safe: 20%")
                        } else {
                             chosenRate = 0.0
                             rT.reason.append(rh.gs(ApsStrings.bg_80_90_fall))
                        }
                    } else {
                        chosenRate = input.profileCurrentBasal * 0.25
                        rT.reason.append("BG 80-90 falling slow: 25%")
                    }
                }
                input.bg in 80.0..90.0 &&
                    input.slopeFromMinDeviation >= 0.3 && input.slopeFromMaxDeviation >= 0 &&
                    input.combinedDelta in -1.0..2.0 && !input.sportTime &&
                    input.bgAcceleration > 0.0 -> {
                    chosenRate = input.profileCurrentBasal * 0.2
                    rT.reason.append(rh.gs(ApsStrings.bg_80_90_stable))
                }
                input.bg in 90.0..100.0 &&
                    input.slopeFromMinDeviation <= 0.3 && input.iob > 0.1 && !input.sportTime &&
                    input.bgAcceleration > 0.0 -> {
                    chosenRate = input.profileCurrentBasal * 0.5
                    rT.reason.append("BG 90-100 moderate: 50%")
                }
                input.bg in 90.0..100.0 &&
                    input.slopeFromMinDeviation >= 0.3 && input.combinedDelta in -1.0..2.0 && !input.sportTime &&
                    input.bgAcceleration > 0.0 -> {
                    chosenRate = input.profileCurrentBasal * 0.5
                    rT.reason.append(rh.gs(ApsStrings.bg_90_100_slight_gain))
                }
            }
        }

        if (chosenRate == null) {
            if (input.bg > 120 &&
                input.slopeFromMinDeviation in 0.4..20.0 &&
                input.combinedDelta > 1 && !input.sportTime &&
                input.bgAcceleration > 1.0
            ) {
                val raw = helpers.calculateBasalRate(finalBasalRate, input.profileCurrentBasal, input.combinedDelta)
                rT.reason.append(rh.gs(ApsStrings.slow_rise_proportional_adjustment))
                hyperBound = boundHyperBranch(EngineHyperRateBound.Branch.SLOW_RISE, raw, input, basalAdjustmentFactor, rT)
                chosenRate = hyperBound.rateOutUph
            } else if (input.eventualBg > 110 && !input.sportTime && input.bg > 150 &&
                input.combinedDelta in -2.0..15.0 &&
                input.bgAcceleration > 0.0
            ) {
                val raw = helpers.calculateBasalRate(finalBasalRate, input.profileCurrentBasal, basalAdjustmentFactor)
                rT.reason.append(rh.gs(ApsStrings.eventual_bg_over_110_hyper_factor))
                hyperBound = boundHyperBranch(EngineHyperRateBound.Branch.EVENTUAL_BG_110, raw, input, basalAdjustmentFactor, rT)
                chosenRate = hyperBound.rateOutUph
            }
        }

        if (chosenRate == null) {
            if ((input.timenow in 11..13 || input.timenow in 18..21) &&
                input.iob < 0.8 && input.recentSteps5Minutes != null && input.recentSteps5Minutes < 100 &&
                input.combinedDelta > -1 && input.slopeFromMinDeviation > 0.3 &&
                input.bgAcceleration > 0.0
            ) {
                chosenRate = input.profileCurrentBasal * 1.5
                rT.reason.append(rh.gs(ApsStrings.calm_meal_and_timing))
            } else if (input.timenow > input.sixAmHour && input.recentSteps5Minutes != null && input.recentSteps5Minutes > 100) {
                chosenRate = input.profileCurrentBasal * 0.5
                rT.reason.append("Morning activity: 50%")
            } else if (input.timenow <= input.sixAmHour && input.delta > 0 && input.bgAcceleration > 0.0) {
                chosenRate = input.profileCurrentBasal
                rT.reason.append(rh.gs(ApsStrings.morning_rise_profile_basal))
            }
        }

        if (chosenRate == null) {
            val trendSignals = listOfNotNull(
                input.delta,
                input.shortAvgDelta,
                input.longAvgDelta,
                input.combinedDelta,
                input.featuresCombinedDelta
            )
            val strongestRise = trendSignals.maxOrNull() ?: Double.NEGATIVE_INFINITY
            if (strongestRise >= 4.0 && input.bg > 120 && !input.sportTime) {
                val multiplier = when {
                    strongestRise >= 8.0 -> 1.8
                    strongestRise >= 6.0 -> 1.6
                    else -> 1.3
                }
                val candidate = helpers.calculateBasalRate(
                    finalBasalRate,
                    input.profileCurrentBasal,
                    multiplier
                )
                // NOT routed through EngineHyperRateBound: this branch already has a tighter cap of
                // its own. The bound is `profile basal × glucose factor`, and the factor is over
                // 2.0 at any glucose this branch can see (it needs bg > 120), so the bound sits
                // above this cap and would never fire. Routing it would add a report, not a limit.
                val capped = min(candidate, input.profileCurrentBasal * 2.0)
                chosenRate = capped
                rT.reason.append(
                    rh.gs(
                        ApsStrings.reason_strong_rise_basal,
                        helpers.round(strongestRise, 1),
                        helpers.round(multiplier, 2)
                    )
                )
            }
        }

        if (chosenRate == null) {
            val windows = listOf(
                input.snackTime to input.snackRuntimeMin,
                input.mealTime to input.mealRuntimeMin,
                input.bfastTime to input.bfastRuntimeMin,
                input.lunchTime to input.lunchRuntimeMin,
                input.dinnerTime to input.dinnerRuntimeMin,
                input.highCarbTime to input.highCarbRuntimeMin
            )
            for ((active, runtimeMin) in windows) {
                if (!active) continue
                if (runtimeMin in 0..30) {
                    // NOT bound by EngineHyperRateBound on purpose. This is the start of a meal,
                    // and the rule for this app is that a meal dose is never delayed at the start.
                    // The bound would cut this rate from about 7 U/h to about 2.2 U/h. `max_basal`
                    // still applies. Decided by the user on 2026-12-26.
                    chosenRate = helpers.calculateBasalRate(finalBasalRate, input.profileCurrentBasal, 10.0)
                    rT.reason.append(rh.gs(ApsStrings.meal_snack_under_30m_basal_10))
                    rT.reason.append(" [MODE_TBR_TRIGGER rate=${chosenRate} reason=ModeActiveFirst30min]")
                    break
                } else if (runtimeMin > 30 && input.delta > 0) {
                    // The numerator is the commanded sensitivity BEFORE any floor. The commanded
                    // value itself carries the stress ISF floor, and a floor that exists to make
                    // doses smaller was making this basal 65 % larger. A missing or non-positive
                    // pre-floor value gives no boost at all, which is the only safe answer: it can
                    // never add insulin on a number nobody could read. This correction is a bug fix
                    // and is NOT behind `BooleanKey.OApsAIMIStressIsfFloor` — the direction was wrong
                    // with the key off too, through the unconditional 0.5 x profile bound.
                    val preFloorSens = input.preFloorCommandedSens
                    val sensitivityRatio = if (
                        input.variableSensitivity > 0.1 &&
                        preFloorSens != null &&
                        preFloorSens.isFinite() &&
                        preFloorSens > 0.0
                    ) {
                        preFloorSens / input.variableSensitivity
                    } else 1.0
                    val boost = max(1.0, sensitivityRatio)
                    val multiplier = input.delta * boost
                    val raw = helpers.calculateBasalRate(finalBasalRate, input.profileCurrentBasal, multiplier)
                    // The branch text goes in first, so the bound marker reads as a change TO it,
                    // the same order as the two older bound branches.
                    rT.reason.append(rh.gs(ApsStrings.meal_snack_30_60m_rising_basal_delta))
                    if (boost > 1.05) {
                        rT.reason.append(" (boost x${helpers.round(boost, 2)} due to PKPD)")
                    }
                    hyperBound = boundHyperBranch(EngineHyperRateBound.Branch.MEAL_RISING_DELTA, raw, input, basalAdjustmentFactor, rT)
                    chosenRate = hyperBound.rateOutUph
                    break
                } else if (active && runtimeMin > 30 && runtimeMin <= 90 && active == input.dinnerTime) {
                    // DINNER FIX: 30-90 min window
                    // Maintain basal floor even if delta <= 0 (unless Safety override handled later or implicitly by 0 choice)
                    // We only apply this if we didn't match the "Rising" condition above.
                    if (input.bg > input.targetBg && input.predictedBg > 80) {
                        // NOT bound by EngineHyperRateBound, for now, and NOT because the factor is
                        // under 1.0. That reads like a brake and is not one: the factor applies to
                        // `finalBasalRate`, which is built with the much steeper `interpolate`
                        // curve (up to 10, against 5 for the bound's own curve). With a profile
                        // basal of 0.6 U/h at 160 mg/dL this branch can ask about 4.8 U/h, eight
                        // times the profile basal, and the bound would halve it. It is left alone
                        // only because no occurrence of it has been measured yet: a search of six
                        // weeks of decisions found none, because no meal mode was ever used there.
                        // Measure it before bounding it, the way the "eventual BG > 120" branch
                        // above was measured and then left alone.
                        val floorFactor = if (input.delta < -2) 0.5 else 0.8
                        chosenRate = helpers.calculateBasalRate(finalBasalRate, input.profileCurrentBasal, floorFactor)
                        rT.reason.append(rh.gs(ApsStrings.meal_dinner_maintain, floorFactor))
                        break
                    }
                }
            }
        }

        if (chosenRate == null) {
            val isPlateauHigh =
                input.bg > 120 &&
                    abs(input.delta) <= 2.0 &&
                    abs(input.shortAvgDelta) <= 2.0 &&
                    abs(input.longAvgDelta) <= 2.0 &&
                    (input.glucoseStatus?.duraISFminutes ?: 0.0) >= 15.0 &&
                    abs(input.glucoseStatus?.bgAcceleration ?: 0.0) <= 0.2

            if (isPlateauHigh) {
                val err = (input.bg - 120.0).coerceAtLeast(0.0)
                val boostFrac = (err / input.variableSensitivity).coerceIn(0.15, 0.60)
                val candidate = input.profileCurrentBasal * (1.0 + boostFrac)
                val boosted = max(candidate, input.basalEstimate)
                chosenRate = boosted
                rT.reason.append(rh.gs(ApsStrings.aimi_plateau_high_boost))
            }
        }

        if (chosenRate == null) {
            when {
                input.eventualBg > 120 && input.delta > 3 -> {
                    // NOT bound by EngineHyperRateBound, after measuring it. This branch multiplies
                    // `basalEstimate`, a TDD estimate that stays far from `max_basal`, not the
                    // `finalBasalRate` that sits near its own 8 U/h cap. Over 230 occurrences in
                    // six weeks its output stayed between 0.52 and 2.62 U/h and never came near the
                    // ceiling, so it produces no aberrant rate. The bound would have been smaller on
                    // 230 of 230 of them, only because `basalEstimate` runs about 1.4x the profile
                    // basal: it would swap the personalised estimate for the profile value and cut
                    // about a quarter of a correction that is already small. A bound that fires
                    // every single time is not a bound, it is a different rule.
                    chosenRate = helpers.calculateBasalRate(input.basalEstimate, input.profileCurrentBasal, basalAdjustmentFactor)
                    rT.reason.append(rh.gs(ApsStrings.eventual_bg_over_180_hyper_basalaimi))
                }
                input.bg > 150 && input.delta in -5.0..1.0 -> {
                    chosenRate = input.profileCurrentBasal * basalAdjustmentFactor
                    rT.reason.append(rh.gs(ApsStrings.bg_over_180_stable_basal_factor))
                }
            }
        }

        if (chosenRate == null && input.honeymoon) {
            when {
                input.bg in 140.0..169.0 && input.delta > 0 -> {
                    chosenRate = input.profileCurrentBasal
                    rT.reason.append(rh.gs(ApsStrings.honeymoon_bg_140_169_profile))
                }
                input.bg > 170 && input.delta > 0 -> {
                    val raw = helpers.calculateBasalRate(finalBasalRate, input.profileCurrentBasal, basalAdjustmentFactor)
                    rT.reason.append(rh.gs(ApsStrings.honeymoon_bg_over_170_adjustment))
                    hyperBound = boundHyperBranch(EngineHyperRateBound.Branch.HONEYMOON_BG_170, raw, input, basalAdjustmentFactor, rT)
                    chosenRate = hyperBound.rateOutUph
                }
                input.combinedDelta > 2 && input.bg in 90.0..119.0 -> {
                    chosenRate = input.profileCurrentBasal
                    rT.reason.append(rh.gs(ApsStrings.honeymoon_delta_over_2_bg_90_119_profile))
                }
                input.combinedDelta > 0 && input.bg > 110 && input.eventualBg > 120 && input.bg < 160 -> {
                    chosenRate = input.profileCurrentBasal * basalAdjustmentFactor
                    rT.reason.append(rh.gs(ApsStrings.honeymoon_mixed_correction))
                }
                input.mealData.slopeFromMaxDeviation > 0 && input.mealData.slopeFromMinDeviation > 0 && input.bg > 110 && input.combinedDelta > 0 -> {
                    chosenRate = input.profileCurrentBasal * basalAdjustmentFactor
                    rT.reason.append(rh.gs(ApsStrings.honeymoon_plus_meal_detection))
                }
                input.mealData.slopeFromMaxDeviation in 0.0..0.2 && input.mealData.slopeFromMinDeviation in 0.0..0.5 &&
                    input.bg in 120.0..150.0 && input.delta > 0 -> {
                    chosenRate = input.profileCurrentBasal * basalAdjustmentFactor
                    rT.reason.append(rh.gs(ApsStrings.honeymoon_small_slope))
                }
                input.mealData.slopeFromMaxDeviation > 0 && input.mealData.slopeFromMinDeviation > 0 &&
                    input.bg in 100.0..120.0 && input.delta > 0 -> {
                    chosenRate = input.profileCurrentBasal * basalAdjustmentFactor
                    rT.reason.append(rh.gs(ApsStrings.honeymoon_meal_slope))
                }
            }
        }

        // (Obsolete pregnancy logic removed - handled by GestationalAutopilot profile scaling)

        // ===== DYNAMIC BASAL FALLBACK (PI Controller) =====
        // All rule blocks above returned null. Instead of silently falling back to
        // profile basal, use the DynamicBasalController to compute a continuously
        // modulated rate based on BG error, trajectory, and IOB.
        var piStackCap: DynamicBasalStackCap.Verdict? = null
        if (chosenRate == null) {
            val piInput = DynamicBasalController.Input(
                bg = input.bg,
                targetBg = input.targetBg,
                delta = input.delta,
                shortAvgDelta = input.shortAvgDelta,
                longAvgDelta = input.longAvgDelta,
                iob = input.iob,
                maxIob = input.maxIob,
                profileBasal = input.profileCurrentBasal,
                variableSensitivity = input.variableSensitivity,
                duraISFminutes = input.glucoseStatus?.duraISFminutes ?: 0.0,
                predictedBgOverride = if (input.eventualBg > 0) input.eventualBg else null,
                mode = DynamicBasalController.Mode.STANDARD,
                projectionHorizonMin = input.projectionHorizonMin,
            )
            val piDecision = DynamicBasalController.compute(piInput)
            chosenRate = piDecision.rate
            rT.duration = piDecision.durationMin
            rT.reason.append(" | ").append(piDecision.reason)
            if (input.profileCurrentBasal > 0.0) {
                val verdict = DynamicBasalStackCap.evaluate(
                    multiplier = piDecision.rate / input.profileCurrentBasal,
                    bgMgdl = input.bg,
                    iobU = input.iob,
                    isfMgdlPerU = input.stackCapIsf,
                    declaredMealActive = input.declaredMealActive,
                    armed = input.dynamicStackCapArmed,
                )
                piStackCap = verdict
                if (verdict.applied) {
                    chosenRate = input.profileCurrentBasal
                    rT.reason.append(
                        " | STACK_CAP: Mult=${aimiFmt2(verdict.multiplierIn)}x→1.00x " +
                            "(IOB×ISF=${aimiFmt0(verdict.stackDropMgdl ?: 0.0)} ≥ BG−70)",
                    )
                }
            }
        }

        val finalRate = chosenRate ?: input.profileCurrentBasal
        return Decision(finalRate, rT.duration ?: 30, overrideSafety, piStackCap, hyperBound)
    }

    private fun boundHyperBranch(
        branch: EngineHyperRateBound.Branch,
        raw: Double,
        input: Input,
        glucoseFactor: Double,
        rT: RT,
    ): EngineHyperRateBound.Verdict {
        val v = EngineHyperRateBound.evaluate(branch, raw, input.profileCurrentBasal, glucoseFactor, input.bg, input.engineHyperBoundArmed)
        if (v.applied) {
            rT.reason.append(" | ENGINE_BOUND ${aimiFmt2(v.rawUph)}→${aimiFmt2(v.rateOutUph)} U/h")
        }
        return v
    }

    // ===== utilitaires existants inchangés =====
    fun interpolateBasalFactor(bg: Double, combinedDelta: Double): Double = interpolateBasal(bg, combinedDelta)

    fun computeFinalBasalRate(bg: Double, combinedDelta: Double, tddRecent: Float, tddPrevious: Float, currentBasalRate: Float): Double =
        computeFinalBasal(bg, combinedDelta, tddRecent, tddPrevious, currentBasalRate)

    fun smoothBasalRate(tddRecent: Float, tddPrevious: Float, currentBasalRate: Float): Float =
        calculateSmoothBasalRate(tddRecent, tddPrevious, currentBasalRate)

    private fun interpolateBasal(bg: Double, combinedDelta: Double): Double {
        val clampedBG = bg.coerceIn(80.0, 300.0)
        return when {
            clampedBG < 80 -> 0.5
            clampedBG < 120 -> 0.5 + (2.0 - 0.5) / (120.0 - 80.0) * (clampedBG - 80.0)
            clampedBG < 180 -> 2.0 + (5.0 - 2.0) / (180.0 - 120.0) * (clampedBG - 120.0)
            else -> 5.0
        }
    }

    private fun computeFinalBasal(bg: Double, combinedDelta: Double, tddRecent: Float, tddPrevious: Float, currentBasalRate: Float): Double {
        val smoothBasal = calculateSmoothBasalRate(tddRecent, tddPrevious, currentBasalRate)
        val basalAdjustmentFactor = interpolate(bg, combinedDelta)
        val finalBasal = smoothBasal * basalAdjustmentFactor
        return finalBasal.coerceIn(0.0, 8.0)
    }

    private fun calculateSmoothBasalRate(tddRecent: Float, tddPrevious: Float, currentBasalRate: Float): Float {
        val weightRecent = 0.6f
        val weightPrevious = 1.0f - weightRecent
        val weightedTdd = (tddRecent * weightRecent) + (tddPrevious * weightPrevious)
        val adjustedBasalRate = currentBasalRate * (weightedTdd / tddRecent)
        return adjustedBasalRate.coerceIn(currentBasalRate * 0.5f, currentBasalRate * 2.0f)
    }

    private fun interpolate(xdata: Double, combinedDelta: Double): Double {
        val polyX = arrayOf(80.0, 90.0, 100.0, 110.0, 130.0, 160.0, 200.0, 220.0, 240.0, 260.0, 280.0, 300.0)
        val polyY = arrayOf(0.5, 1.0, 2.0, 3.0, 5.0, 7.0, 9.0, 10.0, 10.0, 10.0, 10.0, 10.0)
        val higherBasalRangeWeight = 1.5
        val lowerBasalRangeWeight = 0.8
        val polymax = polyX.size - 1
        var step = polyX[0]
        var sVal = polyY[0]
        val stepT = polyX[polymax]
        val sValold = polyY[polymax]
        var newVal = 1.0

        if (xdata < 80) {
            newVal = 0.5
        } else if (stepT < xdata) {
            val lowX = polyX[polymax - 1]
            val lowVal = polyY[polymax - 1]
            val topX = stepT
            val topVal = sValold
            newVal = lowVal + (xdata - lowX) * (topVal - lowVal) / (topX - lowX)
        } else {
            for (i in 1..polymax) {
                val stepC = polyX[i]
                val sValC = polyY[i]
                if (xdata < stepC) {
                    newVal = sVal + (xdata - step) * (sValC - sVal) / (stepC - step)
                    break
                }
                sVal = sValC
                step = stepC
            }
        }
        // 🚀 ANTI-LAG: Si montée détectée (>1.5 mg/dL/5min), on ne veut pas "freiner" le basal (poids 0.8)
        // On force le poids à 1.0 au lieu de 0.8 pour démarrer plus vite.
        val effectiveLowerWeight = if (combinedDelta > 1.5) 1.0 else lowerBasalRangeWeight
        newVal = if (xdata > 100) newVal * higherBasalRangeWeight else newVal * effectiveLowerWeight
        return newVal.coerceIn(0.0, 10.0)
    }
}
