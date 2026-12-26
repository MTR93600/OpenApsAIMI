package app.aaps.plugins.aps.openAPSAIMI.safety

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt0
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt1
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.aimiFmtSigned1

/**
 * Classifies how aggressively AIMI may correct (TBR hyper kicker, rocket basal scale, hypo-block override).
 *
 * Whitelist meal/hyper signals (incl. unannounced meals) before blocking rebound-only rises.
 * Production analysis: search log tag [LOG_PREFIX].
 */
object CorrectionAggressionGate {

    const val LOG_PREFIX = "CORRECTION_AGGRESSION"

    /** Margin above [CorrectionAggressionInput.targetBg] for rebound guard (mg/dL). */
    const val REBOUND_BG_MARGIN_MGDL = 30.0

    /**
     * Does declaring a meal keep the guards an earlier low has earned? Measuring, not applied.
     *
     * **This is not a preference on purpose.** A switch in the settings would outlive the question
     * it was made to answer: four shadow keys already sit in the settings with nobody able to say
     * what would have to be observed to retire them, and two of them held a brake that computed the
     * right answer and was never armed. A measurement belongs next to its question, in code, and it
     * has to end in one of two ways.
     *
     * **The question.** Two of this gate's early returns can be tripped by the declaration alone:
     * the meal's low temp target pulls the rebound ceiling down with it, and
     * [isLowInsideDeclaredMeal] has no time test, so a low that was over before the declaration
     * still counts as a low of that meal. Does repairing both withhold a meal dose that was needed,
     * or does it only hold back a dose that followed a low?
     *
     * **How to decide.** [postHypoMealGuardShadow] writes, on every tick and whatever this value
     * is, what the repair would change. Collect the ticks where it is not empty over a run of real
     * declared meals. Keep it if the ticks it would newly guard are ones that ended low or flat,
     * and if the meals it delays are few and recover without a correction. Drop it if it holds a
     * prebolus on meals that then run high.
     *
     * **Then delete this constant**, either by making the repair unconditional and taking the
     * shadow line with it, or by removing the repair. Do not leave it here reading `false`.
     */
    internal const val POST_HYPO_MEAL_GUARD_APPLIED = false

    /** Min BG in lookback window (mg/dL) that indicates recent hypo for rebound guard. */
    const val REBOUND_MIN_BG_LOOKBACK_MGDL = 75.0

    enum class Tier {
        /** Full correction: unannounced meal, hyper plateau, confirmed high rise. */
        FULL,
        /** Moderate correction: ambiguous rise without recent hypo rebound pattern. */
        MODERATE,
        /** Post-hypo rebound: no global hyper kicker / rocket / hypo override. */
        REBOUND_GUARD,
    }

    enum class PostHypoHint {
        NONE,
        REBOUND_SUSPECTED,
        MEAL_CONFIRMED,
    }

    data class Input(
        val bg: Double,
        val targetBg: Double,
        val deltaMgdl5m: Double,
        val shortAvgDelta: Double,
        val combinedDelta: Double,
        val cob: Double,
        val minBgLookback75m: Double,
        val estimatedCarbs: Double,
        val estimatedCarbsAgeMin: Double,
        val uamConfidence: Double,
        val estimatedRa: Double,
        val explicitMealMode: Boolean,
        val hasRecentMealEstimate: Boolean,
        val isConfirmedHighRise: Boolean,
        val postHypoHint: PostHypoHint = PostHypoHint.NONE,
        /**
         * A meal was declared recently: a meal mode or an "fcl"/"anticip" note is active, or the last
         * meal note is younger than 3 h (4 h for high-carb). See `DynamicBasalStackCap.declaredMealActive`.
         *
         * This is not meal evidence for [isMealTierFull]: it must never open the FULL tier. It only
         * stops a low inside the meal (for example from the prebolus) from being read as a rebound,
         * see [isLowInsideDeclaredMeal].
         */
        val declaredMealEpisode: Boolean = false,
        /**
         * A minimum under this in the 75 min lookback is a recent low: [REBOUND_MIN_BG_LOOKBACK_MGDL], or
         * the lower pregnancy value ([PostHypoThreshold]).
         */
        val reboundLowMgdl: Double = REBOUND_MIN_BG_LOOKBACK_MGDL,
        /**
         * The target of the profile, before any temp target, mg/dL.
         *
         * [targetBg] is the target the tick will actually use, and a meal mode sets a low temp
         * target of its own. That moved the rebound ceiling of [isReboundGuardPattern] down with
         * it, so declaring a meal could clear the rebound guard by lowering the bar under a glucose
         * that was already above it. The default keeps the old reading for every caller that does
         * not pass it.
         */
        val profileTargetBg: Double = targetBg,
        /**
         * The lowest glucose seen since the meal was declared, mg/dL, or null when no meal is
         * declared or the history cannot answer.
         *
         * [isLowInsideDeclaredMeal] exists to stop a low **caused by the meal** from reading as a
         * rebound. It had no time test, so a low that was already over when the meal was declared
         * counted as well, and the meal inherited a guard that an earlier event had earned.
         */
        val minBgSinceDeclaredMealMgdl: Double? = null,
        /**
         * Apply the two post-hypo corrections above. Defaults to [POST_HYPO_MEAL_GUARD_APPLIED],
         * which is the one place that decides; a test sets it to read both branches.
         */
        val postHypoMealGuardArmed: Boolean = POST_HYPO_MEAL_GUARD_APPLIED,
    )

    data class Decision(
        val tier: Tier,
        val mealTierFull: Boolean,
        val allowGlobalHyperKicker: Boolean,
        val allowRocketBasalScale: Boolean,
        val allowRocketHypoOverride: Boolean,
        val maxBasalScaleCap: Double,
        val reasonTag: String,
    ) {
        fun toLogLine(input: Input): String {
            return buildString {
                append(LOG_PREFIX)
                append(": tier=").append(tier.name)
                append(" mealFull=").append(mealTierFull)
                append(" postHypo=").append(input.postHypoHint.name)
                append(" bg=").append(aimiFmt1(input.bg))
                append(" tgt=").append(aimiFmt1(input.targetBg))
                append(" minBg75=").append(
                    if (input.minBgLookback75m >= 500.0) "n/a" else aimiFmt0(input.minBgLookback75m)
                )
                append(" d5=").append(aimiFmtSigned1(input.deltaMgdl5m))
                append(" combD=").append(aimiFmt2(input.combinedDelta))
                append(" cob=").append(aimiFmt1(input.cob))
                append(" uam=").append(aimiFmt2(input.uamConfidence))
                append(" ra=").append(aimiFmt2(input.estimatedRa))
                append(" allowHyper=").append(allowGlobalHyperKicker)
                append(" allowRocketBasal=").append(allowRocketBasalScale)
                append(" allowRocketHypo=").append(allowRocketHypoOverride)
                append(" scaleCap=").append(aimiFmt1(maxBasalScaleCap))
                append(" tag=").append(reasonTag)
                append(postHypoMealGuardShadow(input))
            }
        }
    }

    /**
     * What the post-hypo meal guard would change on this tick, as text for the reason line.
     *
     * Empty when the two readings agree, which is every tick where no meal is declared and no temp
     * target is set. It is written whether or not the guard is armed, so the key can be judged on
     * real ticks before it is turned on.
     */
    internal fun postHypoMealGuardShadow(input: Input): String {
        val asIs = input.copy(postHypoMealGuardArmed = false)
        val asArmed = input.copy(postHypoMealGuardArmed = true)
        val guardAsIs = isReboundGuardPattern(asIs, isMealTierFull(asIs))
        val guardAsArmed = isReboundGuardPattern(asArmed, isMealTierFull(asArmed))
        // Only a tick where the VERDICT changes is worth a line. The rebound ceiling moves on every
        // tick that carries a temp target, which is most of them, and saying so there would bury
        // the handful of ticks that matter under the ones that do not.
        if (guardAsIs == guardAsArmed) return ""
        val why = buildList {
            if (isLowInsideDeclaredMeal(asIs) != isLowInsideDeclaredMeal(asArmed)) add("lowOutsideMeal")
            if (reboundCeilingMgdl(asIs) != reboundCeilingMgdl(asArmed)) {
                add("ceiling${aimiFmt0(reboundCeilingMgdl(asIs))}to${aimiFmt0(reboundCeilingMgdl(asArmed))}")
            }
        }
        val mode = if (input.postHypoMealGuardArmed) "applied" else "would"
        return " POST_HYPO_MEAL_GUARD[$mode]=reboundGuard:$guardAsIs->$guardAsArmed(${why.joinToString("+")})"
    }

    fun evaluate(input: Input): Decision {
        val mealFull = isMealTierFull(input)
        val reboundPattern = isReboundGuardPattern(input, mealFull)
        val tier = when {
            mealFull -> Tier.FULL
            reboundPattern -> Tier.REBOUND_GUARD
            else -> Tier.MODERATE
        }
        return buildDecision(input, tier, mealFull, reboundPattern)
    }

    /**
     * After [classifyPostHypoState]: tighten tier when rebound is confirmed but meal tier is not full.
     */
    fun refineForPostHypo(decision: Decision, input: Input, postHypoHint: PostHypoHint): Decision {
        if (postHypoHint != PostHypoHint.REBOUND_SUSPECTED) return decision
        if (hasIndependentMealEvidence(input)) return decision
        if (isLowInsideDeclaredMeal(input)) return decision
        val reboundInput = input.copy(postHypoHint = postHypoHint)
        return buildDecision(
            reboundInput,
            Tier.REBOUND_GUARD,
            mealTierFull = false,
            reboundPattern = true,
            reasonSuffix = "post_hypo_rebound_refine",
        )
    }

    fun appendLogs(
        decision: Decision,
        input: Input,
        consoleLog: MutableList<String>,
        aapsLogger: AAPSLogger? = null,
    ) {
        val line = decision.toLogLine(input)
        consoleLog.add(line)
        aapsLogger?.debug(LTag.APS, line)
    }

    internal fun hasIndependentMealEvidence(input: Input): Boolean {
        if (input.explicitMealMode || input.hasRecentMealEstimate) return true
        if (input.cob >= 3.0) return true
        if (input.estimatedCarbs > 10.0 && input.estimatedCarbsAgeMin in 0.0..120.0) return true
        if (input.isConfirmedHighRise) return true
        return false
    }

    internal fun hasRiseDerivedMealSignals(input: Input): Boolean {
        if (input.bg > 145.0 && input.combinedDelta > 0.5) return true
        if (input.uamConfidence >= 0.55 && input.combinedDelta > 1.0) return true
        if (input.estimatedRa >= 0.8 && input.bg > 115.0) return true
        if (
            input.bg > 120.0 &&
            input.shortAvgDelta >= 2.5 &&
            input.deltaMgdl5m >= 2.0 &&
            input.minBgLookback75m >= 80.0
        ) {
            return true
        }
        return false
    }

    internal fun isMealTierFull(input: Input): Boolean {
        if (hasIndependentMealEvidence(input)) return true
        if (input.minBgLookback75m < input.reboundLowMgdl) {
            return false
        }
        return hasRiseDerivedMealSignals(input)
    }

    /**
     * How long ago the last Meal Advisor estimate was made, for [isMealLikelyPostHypoStrict].
     *
     * The preference holds the TIME of the estimate, not its age. Two callers passed the time itself, so
     * a real estimate never counted as recent while "no estimate" (0) always did.
     * No estimate gives [Long.MAX_VALUE], which is never recent.
     */
    fun estimatedCarbsAgeMs(estimatedCarbsTimeMs: Long, nowMs: Long): Long =
        if (estimatedCarbsTimeMs > 0L) nowMs - estimatedCarbsTimeMs else Long.MAX_VALUE

    /**
     * Stricter unannounced-meal detection inside post-hypo recovery window (replaces score≥2 heuristic).
     *
     * [recentBGs] is newest first, like `getRecentBGs`: a rise means each value is above the one after it.
     */
    fun isMealLikelyPostHypoStrict(
        cob: Double,
        estimatedCarbs: Double,
        estimatedCarbsAgeMs: Long,
        uamConfidence: Double,
        bg: Double,
        shortAvgDelta: Float,
        delta: Float,
        recentBGs: List<Float>,
    ): Boolean {
        if (cob > 1.0) return true
        if (estimatedCarbs > 15.0 && estimatedCarbsAgeMs in 0..(90 * 60_000L)) return true
        if (uamConfidence >= 0.65) return true
        val sustainedRise = shortAvgDelta >= 3.0f && delta >= 2.0f &&
            recentBGs.take(3).zipWithNext().all { (newer, older) -> newer > older }
        return bg > 125.0 && sustainedRise
    }

    /**
     * The low in the lookback window happened inside a declared meal, and glucose is back at or above
     * target. Then the rise is the meal, not a rebound, and the rebound guard must not hold it back.
     *
     * Case 2026-11-16: an FCL prebolus pushed glucose to 70 before the carbs arrived. One hour later,
     * at 158 mg/dL and falling after the meal peak, that low was still in the 75 min window, and one
     * tick of rebound guard started a 45 min post-hypo tuning session.
     *
     * While glucose is still under target the guard stays: the person was just low.
     */
    /**
     * Is the recent low one that belongs to the declared meal, so that it must not read as a rebound?
     *
     * Armed, this needs the low to have happened **since** the declaration. A low that was over
     * before the person said they were eating is not a low of that meal, and exempting it hands the
     * meal a guard that was earned by an earlier event.
     */
    internal fun isLowInsideDeclaredMeal(input: Input): Boolean {
        if (!input.declaredMealEpisode || input.bg < input.targetBg) return false
        if (!input.postHypoMealGuardArmed) return true
        val lowSinceMeal = input.minBgSinceDeclaredMealMgdl
        return lowSinceMeal != null && lowSinceMeal < input.reboundLowMgdl
    }

    /**
     * The glucose over which a rebound is no longer suspected.
     *
     * Armed, a temp target can raise this bar but never lower it. A meal mode sets a low target of
     * its own, and with the bar following it down the declaration alone could clear the guard.
     */
    internal fun reboundCeilingMgdl(input: Input): Double {
        val base = if (input.postHypoMealGuardArmed) maxOf(input.targetBg, input.profileTargetBg) else input.targetBg
        return base + REBOUND_BG_MARGIN_MGDL
    }

    internal fun isReboundGuardPattern(input: Input, mealFull: Boolean): Boolean {
        if (mealFull) return false
        if (isLowInsideDeclaredMeal(input)) return false
        if (input.minBgLookback75m >= input.reboundLowMgdl) return false
        if (input.bg >= reboundCeilingMgdl(input)) return false
        if (input.postHypoHint == PostHypoHint.REBOUND_SUSPECTED) return true
        return true
    }

    private fun buildDecision(
        input: Input,
        tier: Tier,
        mealTierFull: Boolean,
        reboundPattern: Boolean,
        reasonSuffix: String? = null,
    ): Decision {
        val tag = when (tier) {
            Tier.FULL -> if (mealTierFull) "meal_or_hyper_full" else "full"
            Tier.MODERATE -> "moderate_rise"
            Tier.REBOUND_GUARD -> reasonSuffix ?: "post_hypo_rebound_guard"
        }
        return when (tier) {
            Tier.FULL -> Decision(
                tier = tier,
                mealTierFull = mealTierFull,
                allowGlobalHyperKicker = input.bg > input.targetBg + 15.0 ||
                    input.deltaMgdl5m > 5.0 ||
                    input.bg > input.targetBg + 40.0,
                allowRocketBasalScale = true,
                allowRocketHypoOverride = input.bg > input.targetBg + 35.0 || input.isConfirmedHighRise,
                maxBasalScaleCap = 10.0,
                reasonTag = tag,
            )
            Tier.MODERATE -> Decision(
                tier = tier,
                mealTierFull = mealTierFull,
                allowGlobalHyperKicker = input.bg > input.targetBg + 10.0 && input.deltaMgdl5m > 4.0,
                allowRocketBasalScale = input.deltaMgdl5m > 10.0 && input.bg > input.targetBg + 20.0,
                allowRocketHypoOverride = input.bg > input.targetBg + 50.0 && input.deltaMgdl5m > 8.0,
                maxBasalScaleCap = 3.0,
                reasonTag = tag,
            )
            Tier.REBOUND_GUARD -> Decision(
                tier = tier,
                mealTierFull = mealTierFull,
                allowGlobalHyperKicker = false,
                allowRocketBasalScale = false,
                allowRocketHypoOverride = false,
                maxBasalScaleCap = 1.5,
                reasonTag = tag,
            )
        }
    }
}
