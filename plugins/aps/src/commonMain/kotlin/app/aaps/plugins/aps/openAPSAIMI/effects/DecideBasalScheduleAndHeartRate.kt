package app.aaps.plugins.aps.openAPSAIMI.effects

import app.aaps.core.data.model.HR
import app.aaps.core.data.model.SC
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt0
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.circadianSensitivityHourly
import app.aaps.plugins.aps.openAPSAIMI.ISF.HeartRateTrendIsf
import app.aaps.plugins.aps.openAPSAIMI.math.AimiTickPolicyMath
import app.aaps.plugins.aps.openAPSAIMI.model.PumpCaps
import app.aaps.plugins.aps.openAPSAIMI.orchestration.AimiTickContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

internal data class AimiBasalSchedule(
    val pumpCaps: PumpCaps,
    val profileCurrentBasal: Double,
    val basal: Double,
    val targetBg: Double,
    val minBg: Double,
    val maxBg: Double,
    val sensitivityRatio: Double,
    val deliverAt: Long,
    val maxIobLimit: Double,
)

internal data class AimiActivityVitals(
    val tick: String,
    val minDelta: Double,
    val minAvgDelta: Double,
)

internal interface AimiBasalScheduleCalls {
    fun maxSmb(): Double
    fun hourOfDay(): Int
    fun pumpSteps(): Pair<Double, Double>
    fun validateBasal(rate: Double, caps: PumpCaps): Double
    fun maxIob(): Double
    /**
     * Steps over the last 5, 10, 30 and 180 minutes, or null when the platform has no step data.
     *
     * Null is not zero. The only rule that reads these raises the target to protect activity, so
     * it needs to know the person walked; an unknown is not evidence of stillness and not evidence
     * of walking. On an iPhone the step getters answer null whenever a refresh has failed, and a
     * real 28 % of ticks carry 0 steps, most of them genuine night-time rest. Before this was
     * nullable the two were the same number, so the protective raise could not tell them apart.
     * Same rule as [AimiHeartRateIsfCalls.recentSteps10], which was made nullable on 2026-10-17
     * after a 0 for "unknown" read as perfect stillness and strengthened a dose.
     */
    fun recentSteps5(): Int?
    fun recentSteps10(): Int?
    fun recentSteps30(): Int?
    fun recentSteps180(): Int?
    fun setTargetBg(value: Float)
    fun targetBg(): Float
}

/**
 * `buildGlobalAimiBasalScheduleBootstrap`.
 *
 * Autosens 0.5 doubles a 1.00 U/h profile basal to 2.00 U/h on the else path.
 * This function has no swallowed [Exception].
 */
internal fun decideBasalSchedule(
    ctx: AimiTickContext,
    profile: OapsProfileAimi,
    rT: RT,
    glucoseStatus: GlucoseStatusAIMI,
    contextTargetOverride: Double?,
    bg: Double,
    predictedBg: Float,
    combinedDelta: Float,
    minAgo: Double,
    systemTime: Long,
    bgTime: Long,
    flatBGsDetected: Boolean,
    honeymoon: Boolean,
    circadianMinute: Int,
    circadianSecond: Int,
    texts: TextResolver,
    consoleLog: MutableList<String>,
    calls: AimiBasalScheduleCalls,
    manualBoostActive: Boolean,
    pregnancyTargetCeilingMgdl: Double? = null,
): AimiBasalSchedule {
    rT.reason.append(texts.gs(ApsStrings.reason_maxsmb, calls.maxSmb()))
    var nowMinutes = calls.hourOfDay() + circadianMinute / 60.0 + circadianSecond / 3600.0
    nowMinutes = (round(nowMinutes * 100) / 100)
    val circadianSensitivity = circadianSensitivityHourly(nowMinutes)
    val deliverAt = ctx.currentTime

    val (basalStep, bolusStep) = calls.pumpSteps()
    val pumpCaps = PumpCaps(
        basalStep = if (basalStep > 0) basalStep else 0.05,
        bolusStep = if (bolusStep > 0) bolusStep else 0.05,
        minDurationMin = 30,
        maxBasal = profile.max_basal,
        maxSmb = 3.0,
    )
    val profileCurrentBasal = calls.validateBasal(profile.current_basal, pumpCaps)
    var basal: Double

    val noise = glucoseStatus.noise
    if (bg <= 10 || bg == 38.0 || noise >= 3) {
        rT.reason.append(texts.gs(ApsStrings.reason_cgm_calibrating))
    }
    if (minAgo > 12 || minAgo < -5) {
        rT.reason.append(texts.gs(ApsStrings.reason_bg_data_old, systemTime, minAgo, bgTime))
    } else if (bg > 60 && flatBGsDetected) {
        rT.reason.append(texts.gs(ApsStrings.reason_cgm_flat))
    }

    val maxIobLimit = calls.maxIob()
    var targetBgLocal = (profile.min_bg + profile.max_bg) / 2
    var minBgLocal = profile.min_bg
    var maxBgLocal = profile.max_bg

    if (contextTargetOverride != null) {
        val override = contextTargetOverride
        if (minBgLocal < override) minBgLocal = override
        if (maxBgLocal < override) maxBgLocal = override
    }

    var sensitivityRatioLocal = 0.0
    val highTemptargetRaisesSensitivity = profile.exercise_mode || profile.high_temptarget_raises_sensitivity
    val normalTarget = if (honeymoon) 130 else 100
    val halfBasalTarget = profile.half_basal_exercise_target
    // True when the target was raised to protect: activity by steps, or BG falling under 120.
    var protectiveTargetRaised = false

    when {
        !profile.temptargetSet && stepsShowActivity(
            steps5 = calls.recentSteps5(),
            steps10 = calls.recentSteps10(),
            steps30 = calls.recentSteps30(),
            steps180 = calls.recentSteps180(),
        ) && predictedBg < 140 -> {
            calls.setTargetBg(130.0f)
            protectiveTargetRaised = true
        }

        !profile.temptargetSet && predictedBg >= 120 && combinedDelta > 3 -> {
            var baseTarget = if (honeymoon) 110.0 else 70.0
            if (calls.hourOfDay() in 0..11 || calls.hourOfDay() in 15..19 || calls.hourOfDay() >= 22) {
                baseTarget = if (honeymoon) 110.0 else 90.0
            }
            var hyperTarget = max(baseTarget, profile.target_bg - (bg - profile.target_bg) / 3).toInt()
            hyperTarget = (hyperTarget * min(circadianSensitivity, 1.0)).toInt()
            hyperTarget = max(hyperTarget, baseTarget.toInt())

            calls.setTargetBg(hyperTarget.toFloat())
            targetBgLocal = hyperTarget.toDouble()
            val c = (halfBasalTarget - normalTarget).toDouble()
            sensitivityRatioLocal = c / (c + targetBgLocal - normalTarget)
            sensitivityRatioLocal = min(sensitivityRatioLocal, profile.autosens_max)
            sensitivityRatioLocal = AimiTickPolicyMath.round(sensitivityRatioLocal, 2)
            consoleLog.add(texts.gs(ApsStrings.sensitivity_ratio_temp_target, sensitivityRatioLocal, targetBgLocal))
        }

        !profile.temptargetSet && combinedDelta <= 0 && predictedBg < 120 -> {
            val baseHypoTarget = if (honeymoon) 130.0 else 110.0
            val hypoTarget = baseHypoTarget * max(1.0, circadianSensitivity)
            calls.setTargetBg(min(hypoTarget.toFloat(), 166.0f))
            protectiveTargetRaised = true
            targetBgLocal = calls.targetBg().toDouble()
            val c = (halfBasalTarget - normalTarget).toDouble()
            sensitivityRatioLocal = c / (c + targetBgLocal - normalTarget)
            sensitivityRatioLocal = min(sensitivityRatioLocal, profile.autosens_max)
            sensitivityRatioLocal = AimiTickPolicyMath.round(sensitivityRatioLocal, 2)
            consoleLog.add(texts.gs(ApsStrings.sensitivity_ratio_temp_target, sensitivityRatioLocal, targetBgLocal))
        }

        else -> {
            val defaultTarget = profile.target_bg
            calls.setTargetBg(defaultTarget.toFloat())
            targetBgLocal = calls.targetBg().toDouble()
        }
    }
    if (highTemptargetRaisesSensitivity && profile.temptargetSet && targetBgLocal > normalTarget
        || profile.low_temptarget_lowers_sensitivity && profile.temptargetSet && targetBgLocal < normalTarget
    ) {
        val c = (halfBasalTarget - normalTarget).toDouble()
        sensitivityRatioLocal = c / (c + targetBgLocal - normalTarget)
        sensitivityRatioLocal = min(sensitivityRatioLocal, profile.autosens_max)
        sensitivityRatioLocal = AimiTickPolicyMath.round(sensitivityRatioLocal, 2)
        consoleLog.add(texts.gs(ApsStrings.sensitivity_ratio_temp_target, sensitivityRatioLocal, targetBgLocal))
    } else {
        sensitivityRatioLocal = ctx.autosensData.ratio
        consoleLog.add(texts.gs(ApsStrings.autosens_ratio_log, sensitivityRatioLocal))
    }
    basal = profile.current_basal / sensitivityRatioLocal
    // Endocrine amp applied once in setTempBasal / Harmonia production — not here (avoids double scale).
    basal = AimiTickPolicyMath.roundBasal(basal)
    if (basal != profileCurrentBasal) {
        consoleLog.add(texts.gs(ApsStrings.console_adjust_basal, profileCurrentBasal, basal))
    } else {
        consoleLog.add(texts.gs(ApsStrings.console_basal_unchanged, basal))
    }

    if (profile.temptargetSet) {
        consoleLog.add(texts.gs(ApsStrings.console_temp_target_set))
    } else {
        if (profile.sensitivity_raises_target && ctx.autosensData.ratio > 1 || profile.resistance_lowers_target && ctx.autosensData.ratio < 1) {
            minBgLocal = AimiTickPolicyMath.round((minBgLocal - 60) * ctx.autosensData.ratio, 0) + 60
            maxBgLocal = AimiTickPolicyMath.round((maxBgLocal - 60) * ctx.autosensData.ratio, 0) + 60
            var newTargetBg = AimiTickPolicyMath.round((targetBgLocal - 60) * ctx.autosensData.ratio, 0) + 60
            newTargetBg = max(80.0, newTargetBg)
            if (targetBgLocal == newTargetBg) {
                consoleLog.add(texts.gs(ApsStrings.console_target_bg_unchanged, newTargetBg))
            } else {
                consoleLog.add(texts.gs(ApsStrings.console_target_bg_changed, targetBgLocal, newTargetBg))
            }
            targetBgLocal = newTargetBg
        }
    }

    // Pregnancy: the target stays at the pregnancy ceiling or lower (65–140 mg/dL range). It never
    // touches a temp target, nor a target AIMI raised to protect (activity, BG falling).
    val gestTarget = pregnancyTarget(targetBgLocal, pregnancyTargetCeilingMgdl, profile.temptargetSet, protectiveTargetRaised)
    if (gestTarget != targetBgLocal) {
        consoleLog.add("🤰 GESTATION target ${aimiFmt0(targetBgLocal)} -> ${aimiFmt0(gestTarget)} mg/dL")
        targetBgLocal = gestTarget
        calls.setTargetBg(gestTarget.toFloat())
    }

    // The user's manual Boost: they have eaten and asked for more action, so the target stays at 80 at
    // most for its 60 minutes. It is the same kind of change as AIMI's own target when rising above: no
    // temp target is declared, so that branch and the meal IOB headroom (NGR) stay on. min_bg is not
    // lowered, so the low-side checks keep the user's own line.
    val boostTarget = manualBoostTarget(targetBgLocal, manualBoostActive)
    if (boostTarget != targetBgLocal) {
        consoleLog.add(texts.gs(ApsStrings.console_target_bg_changed, targetBgLocal, boostTarget))
        targetBgLocal = boostTarget
        calls.setTargetBg(boostTarget.toFloat())
    }

    return AimiBasalSchedule(
        pumpCaps = pumpCaps,
        profileCurrentBasal = profileCurrentBasal,
        basal = basal,
        targetBg = targetBgLocal,
        minBg = minBgLocal,
        maxBg = maxBgLocal,
        sensitivityRatio = sensitivityRatioLocal,
        deliverAt = deliverAt,
        maxIobLimit = maxIobLimit,
    )
}

/**
 * The target while the pregnancy mode is applied: [target] capped at [ceilingMgdl].
 * Unchanged when [ceilingMgdl] is null (mode not applied), when a temp target is set, or when AIMI
 * raised the target to protect this tick.
 */
/**
 * Do the step readings show real activity, so that the target may be raised to protect it?
 *
 * Every reading is nullable, and **null is not zero**. The gesture this guards gives LESS insulin,
 * by lifting the target to 130, so an unknown must not be able to fire it on nothing: a number we
 * do not have is not evidence that the person walked. [steps5] being present is the test that step
 * data exists at all. It replaced `recentSteps5() >= 0`, which is true of every step count a
 * counter can hold and therefore tested nothing.
 *
 * The thresholds are unchanged, and so is the behaviour: before the readings were nullable an
 * unknown arrived as 0 on all four at once, and 0 fails [steps10] anyway. What is new is that the
 * two cases are now distinct in the type, so a later reader cannot take one for the other, and a
 * future rule can choose what to do with an unknown instead of inheriting a silent zero.
 *
 * Pure: no clock, no state.
 */
internal fun stepsShowActivity(steps5: Int?, steps10: Int?, steps30: Int?, steps180: Int?): Boolean =
    steps5 != null &&
        ((steps30 ?: 0) >= 500 || (steps180 ?: 0) > 1500) &&
        (steps10 ?: 0) > 0

internal fun pregnancyTarget(target: Double, ceilingMgdl: Double?, tempTargetSet: Boolean, protectiveTargetRaised: Boolean): Double =
    if (ceilingMgdl == null || tempTargetSet || protectiveTargetRaised) target else minOf(target, ceilingMgdl)

/** The highest target during a manual Boost, mg/dL. */
internal const val MANUAL_BOOST_TARGET_MGDL = 80.0

/** The target during a manual Boost: [target] when it is already at 80 mg/dL or lower, else 80. Unchanged without a Boost. */
internal fun manualBoostTarget(target: Double, manualBoostActive: Boolean): Double =
    if (manualBoostActive) minOf(target, MANUAL_BOOST_TARGET_MGDL) else target

/**
 * The step counts of one tick, for the last 5, 10, 15, 30, 60 and 180 minutes.
 *
 * `null` means UNKNOWN (no step record in the window, no live sensor). It is not the same as 0 steps:
 * no step-driven decision that can add insulin may fire on it.
 */
internal data class AimiRecentSteps(
    val steps5: Int?,
    val steps10: Int?,
    val steps15: Int?,
    val steps30: Int?,
    val steps60: Int?,
    val steps180: Int?,
) {

    /**
     * True when all six windows are known: a value of 0 or more. A measured 0 (night) is known.
     * This is the one rule of the AIMI ML plugin (spec 7 section 4.1): steps are "available" only
     * when this is true. A partial answer counts as missing.
     */
    val allKnown: Boolean
        get() = listOf(steps5, steps10, steps15, steps30, steps60, steps180).all { it != null && it >= 0 }

    /**
     * Rule: a declared meal never gets less insulin than before ("sur un repas déclaré on ne dégrade
     * pas", maintainer, 2026-10-28).
     *
     * Before 74b9f17836e unknown steps read as 0 everywhere, and the calm-meal basal x1.5 and the
     * HR-trend ISF x0.9 could fire on that. When [declaredMeal] is true, every unknown window reads
     * as 0 again, so the meal is dosed exactly as before. Otherwise the steps are returned unchanged
     * and unknown stays unknown.
     */
    fun unknownAsZeroDuringDeclaredMeal(declaredMeal: Boolean): AimiRecentSteps =
        if (!declaredMeal) {
            this
        } else {
            AimiRecentSteps(
                steps5 = steps5 ?: 0,
                steps10 = steps10 ?: 0,
                steps15 = steps15 ?: 0,
                steps30 = steps30 ?: 0,
                steps60 = steps60 ?: 0,
                steps180 = steps180 ?: 0,
            )
        }
}

/** What [loadActivityVitals] needs: read steps and heart rate, and publish them for this tick. */
internal interface AimiActivityVitalsLoadCalls {
    fun stepsCached(now: Long): List<SC>
    fun logSteps(samples: List<SC>)
    fun setRecentSteps(steps5: Int?, steps10: Int?, steps15: Int?, steps30: Int?, steps60: Int?, steps180: Int?)

    /**
     * The steps for the AIMI ML plugin only (spec 7 section 4): unknown stays null, even during a
     * declared meal, and in watch mode the phone counter is used when the watch gave nothing. It
     * never feeds a dose. Callers that do not feed the ML plugin keep the default, which does nothing.
     */
    fun setMlSteps(steps: AimiRecentSteps) = Unit

    /**
     * True while a meal is declared: the same rule as `DynamicBasalStackCap.declaredMealActive`,
     * read from the therapy flags of this tick. See [AimiRecentSteps.unknownAsZeroDuringDeclaredMeal].
     */
    fun declaredMealWindowActive(): Boolean
    fun phoneSteps5(): Int?
    fun phoneSteps10(): Int?
    fun phoneSteps15(): Int?
    fun phoneSteps30(): Int?
    fun phoneSteps60(): Int?
    fun phoneSteps180(): Int?
    fun heartRatesCached(now: Long): List<HR>
    fun logHeartRates(samples: List<HR>)
    fun setAverageBpm(value: Double)
    fun averageBpm(): Double
    fun setAverageBpm10(value: Double)
    fun setAverageBpm60(value: Double)
    fun setAverageBpm180(value: Double)
    fun setBaselineReal(value: Boolean)
    fun logHeartRateFailure(error: Exception)
}

internal interface AimiHeartRateIsfCalls : AimiActivityVitalsLoadCalls {
    fun iob(): Float
    fun roundDisplay(value: Double): Int

    /**
     * Steps in the last ten minutes, or null when the platform has no step data.
     *
     * The heart-rate gesture reads "the person is still" from this number and then strengthens a
     * dose, so an unknown must not look like stillness. [AimiBasalScheduleCalls] carries the same
     * reading as a nullable too, since 2026-12-26; this KDoc used to say that the schedule's copy
     * stayed an `Int` because it treated 0 and unknown alike, which was true and was the problem.
     */
    fun recentSteps10(): Int?
    fun averageBpm10(): Double
    fun averageBpm60(): Double
    fun baselineReal(): Boolean
    fun delta(): Float
    fun scaleVariableSensitivity(factor: Float)
}

/** The live step counter of the phone (Android step sensor, iOS HealthKit cache). null = unknown. */
private fun phoneSteps(calls: AimiActivityVitalsLoadCalls): AimiRecentSteps =
    AimiRecentSteps(
        steps5 = calls.phoneSteps5(),
        steps10 = calls.phoneSteps10(),
        steps15 = calls.phoneSteps15(),
        steps30 = calls.phoneSteps30(),
        steps60 = calls.phoneSteps60(),
        steps180 = calls.phoneSteps180(),
    )

/**
 * The steps for the AIMI ML plugin (spec 7, decision D7-4). Never used for a dose.
 *
 * - Phone mode ([watchMode] false): [loaded] already comes from the phone.
 * - Watch mode: when the watch answer is not complete ([AimiRecentSteps.allKnown] false) and the
 *   phone answer from [phone] is complete, the phone answer is used entirely. Otherwise [loaded]
 *   (the watch) is kept, even when it is partial. Sources are never mixed window by window.
 *
 * Unknown stays null: the "unknown reads as 0 during a declared meal" rule of the dose path is not
 * applied here.
 */
internal fun mlSteps(watchMode: Boolean, loaded: AimiRecentSteps, phone: () -> AimiRecentSteps): AimiRecentSteps =
    if (!watchMode || loaded.allKnown) {
        loaded
    } else {
        val fromPhone = phone()
        if (fromPhone.allKnown) fromPhone else loaded
    }

/**
 * `runPostBasalBootstrapIobTickStepsAndHeartRate`.
 *
 * A real 10-minute heart rate of 110 bpm against a 60-minute average near 88 multiplies ISF by 0.90
 * (50 becomes 45). The heart-rate window used to swallow [Exception], substitute 80 bpm and mark the
 * baseline as not real. That fallback is unchanged, and the failure is now also a decision-log line.
 *
 * @param nowMs the time of the tick, given on to [loadActivityVitals].
 */
internal fun decideHeartRateIsf(
    glucoseStatus: GlucoseStatusAIMI,
    profile: OapsProfileAimi,
    iobData: IobTotal,
    bg: Double,
    preferences: Preferences,
    consoleLog: MutableList<String>,
    consoleError: MutableList<String>,
    calls: AimiHeartRateIsfCalls,
    nowMs: Long,
): AimiActivityVitals {
    if (abs(calls.iob() - iobData.iob.toFloat()) > 1.0) {
        consoleLog.add("⚠️ IOB Mismatch: Profiler=${calls.iob()} vs System=${iobData.iob}")
    }

    val tick: String = if (glucoseStatus.delta > -0.5) {
        "+" + calls.roundDisplay(glucoseStatus.delta)
    } else {
        calls.roundDisplay(glucoseStatus.delta).toString()
    }
    val minDelta = min(glucoseStatus.delta, glucoseStatus.shortAvgDelta)
    val minAvgDelta = min(glucoseStatus.shortAvgDelta, glucoseStatus.longAvgDelta)

    consoleError.add("CR:${profile.carb_ratio}")

    val hr10Measured = loadActivityVitals(preferences, calls, nowMs)
    val steps10 = calls.recentSteps10()
    val hr10 = calls.averageBpm10()
    val hr60 = calls.averageBpm60()
    val baselineReal = calls.baselineReal()
    val heartRateTrendMultiplier = HeartRateTrendIsf.multiplier(
        steps10m = steps10,
        // This gesture strengthens a dose, so it needs a real 10-minute heart rate. A reading up to
        // 30 minutes old standing in for it made ISF x0.9 fire on stale data (audit 2026-11-20).
        // NaN makes the gesture stand down; the other readers keep the value they had.
        avgBpm10 = if (hr10Measured) hr10 else Double.NaN,
        avgBpm60 = hr60,
        baselineIsReal = baselineReal,
        bgMgdl = bg.toDouble(),
        deltaMgdl5m = calls.delta().toDouble(),
    )
    if (heartRateTrendMultiplier < 1.0) {
        calls.scaleVariableSensitivity(heartRateTrendMultiplier.toFloat())
        consoleLog.add(
            "💓 HR_TREND_ISF x${aimiFmt2(heartRateTrendMultiplier)} (hr10 ${round(hr10).toInt()} / hr60 ${round(hr60).toInt()}, steps10 $steps10)",
        )
    }

    return AimiActivityVitals(
        tick = tick,
        minDelta = minDelta,
        minAvgDelta = minAvgDelta,
    )
}

/**
 * Reads the steps and the heart rate of this tick and publishes them through [calls]: the step
 * totals, the 5/10/60/180 minute heart rate averages and whether the 60 minute baseline is real.
 *
 * It only reads and publishes, so it can run more than once in a tick: early, into a copy kept for
 * the sport guard of the post-hypo paths (Autodrive V3, drift terminator), and again in the
 * schedule for everything else. The heart rate ISF gesture is not here; it stays in
 * [decideHeartRateIsf], once.
 *
 * @param nowMs the time of the tick. Every window of steps and heart rate ends at this time. This
 *   function reads no clock.
 * @return true when a heart rate row really falls in the last 10 minutes. Without one the
 *   "10-minute" average is a copy of the newest reading of the last 30 minutes.
 */
internal fun loadActivityVitals(preferences: Preferences, calls: AimiActivityVitalsLoadCalls, nowMs: Long): Boolean {
    val now = nowMs
    val timeMillis5 = now - 5 * 60 * 1000
    val timeMillis10 = now - 10 * 60 * 1000
    val timeMillis15 = now - 15 * 60 * 1000
    val timeMillis30 = now - 30 * 60 * 1000
    val timeMillis60 = now - 60 * 60 * 1000
    val timeMillis180 = now - 180 * 60 * 1000

    val watchMode = preferences.get(BooleanKey.OApsAIMIEnableStepsFromWatch)
    val loadedSteps = if (watchMode) {
        val allStepsCounts = calls.stepsCached(now)
        calls.logSteps(allStepsCounts)

        val valid5 = allStepsCounts.filter { it.timestamp >= timeMillis5 }.maxByOrNull { it.timestamp }
        val fallbackRecord = if (valid5 == null) {
            allStepsCounts.filter { it.timestamp >= (now - 30 * 60 * 1000) }.maxByOrNull { it.timestamp }
        } else null

        AimiRecentSteps(
            steps5 = valid5?.steps5min ?: fallbackRecord?.steps5min,
            steps10 = allStepsCounts.filter { it.timestamp >= timeMillis10 }.maxByOrNull { it.timestamp }?.steps10min,
            steps15 = allStepsCounts.filter { it.timestamp >= timeMillis15 }.maxByOrNull { it.timestamp }?.steps15min,
            steps30 = allStepsCounts.filter { it.timestamp >= timeMillis30 }.maxByOrNull { it.timestamp }?.steps30min,
            steps60 = allStepsCounts.filter { it.timestamp >= timeMillis60 }.maxByOrNull { it.timestamp }?.steps60min,
            steps180 = allStepsCounts.filter { it.timestamp >= timeMillis180 }.maxByOrNull { it.timestamp }?.steps180min,
        )
    } else {
        phoneSteps(calls)
    }
    // AIMI ML plugin only (spec 7 section 4), before the declared meal rule below turns unknown into 0.
    // The dose steps above are not changed.
    calls.setMlSteps(mlSteps(watchMode, loadedSteps) { phoneSteps(calls) })
    // The therapy flags of this tick are already known here: hydrateClocks runs earlier in the tick.
    val steps = loadedSteps.unknownAsZeroDuringDeclaredMeal(calls.declaredMealWindowActive())
    calls.setRecentSteps(
        steps5 = steps.steps5,
        steps10 = steps.steps10,
        steps15 = steps.steps15,
        steps30 = steps.steps30,
        steps60 = steps.steps60,
        steps180 = steps.steps180,
    )

    var hr10Measured = false
    try {
        val allHeartRates = calls.heartRatesCached(now)
        calls.logHeartRates(allHeartRates)

        fun getRateForWindow(windowMillis: Long): List<HR> {
            val windowStart = now - windowMillis
            return allHeartRates.filter {
                val end = it.timestamp + it.duration
                end >= windowStart
            }
        }

        val hr5List = getRateForWindow(5 * 60 * 1000)
        // NaN means "no heart rate in the last 30 min" (no watch, or Health Connect / HealthKit,
        // which write one row every 4 h). The 10-minute value copies it. Every reader must treat
        // NaN as "no evidence": comparisons with it are false, and anything that rounds or formats
        // it must check isFinite() first (AimiHypoSmbSafety.wholeOrNa). A roundToInt() on it in the
        // sport guard cancelled whole loop ticks until 2026-11-20.
        calls.setAverageBpm(
            if (hr5List.isNotEmpty()) {
                hr5List.map { it.beatsPerMinute.toInt() }.average()
            } else {
                val partialFallback = allHeartRates.filter { (it.timestamp + it.duration) >= (now - 30 * 60 * 1000) }
                val lastKnown = partialFallback.maxByOrNull { it.timestamp }
                if (lastKnown != null) lastKnown.beatsPerMinute else Double.NaN
            },
        )

        val hr10List = getRateForWindow(10 * 60 * 1000)
        hr10Measured = hr10List.isNotEmpty()
        calls.setAverageBpm10(
            if (hr10List.isNotEmpty()) hr10List.map { it.beatsPerMinute.toInt() }.average() else calls.averageBpm(),
        )

        val hr60List = getRateForWindow(60 * 60 * 1000)
        // The 80.0 below is a substitute, not a measurement. It stays because other readers
        // (ActivityManager's avgHrResting) depend on a non-zero number, but anything that
        // STRENGTHENS a dose must know the difference — see [HeartRateTrendIsf].
        calls.setBaselineReal(hr60List.isNotEmpty())
        calls.setAverageBpm60(
            if (hr60List.isNotEmpty()) hr60List.map { it.beatsPerMinute.toInt() }.average() else 80.0,
        )

        val hr180List = getRateForWindow(180 * 60 * 1000)
        calls.setAverageBpm180(
            if (hr180List.isNotEmpty()) hr180List.map { it.beatsPerMinute.toInt() }.average() else 80.0,
        )
    } catch (e: Exception) {
        calls.logHeartRateFailure(e)
        calls.setAverageBpm(80.0)
        calls.setAverageBpm10(80.0)
        calls.setAverageBpm60(80.0)
        calls.setAverageBpm180(80.0)
        calls.setBaselineReal(false)
    }
    return hr10Measured
}
