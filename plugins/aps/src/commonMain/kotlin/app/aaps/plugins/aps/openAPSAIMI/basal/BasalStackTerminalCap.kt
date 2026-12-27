package app.aaps.plugins.aps.openAPSAIMI.basal

import kotlin.math.max

/**
 * The [DynamicBasalStackCap] rule, read against the rate itself at the end of `setTempBasal`.
 *
 * ## What it is now: a measurement, and nothing else
 *
 * It changes no rate. It did once, behind an opt-in key that was never turned on, and the key was
 * removed on 2026-12-27 because two independent corpora say it can never be turned on.
 *
 * [DynamicBasalStackCap] only holds the controller multiplier at ×1.0, while the rate reaching
 * `setTempBasal` can already be high: the meal-absorption overlay (8–10 × profile), the engine, the
 * forced early-meal TBR. This says what the same rule would do to the rate: bring it back to the
 * profile basal when `IOB × ISF ≥ BG − 70`, outside a declared meal.
 *
 * ## Why it can never be armed
 *
 * It marks risk and cannot act on it. On 2026-09-02 → 10-20 the ticks it would cap were followed by
 * a low within 3 h twice as often as others. On an independent 46 days to 2026-12-26, 997 such
 * ticks: a low followed 7.7 % of them against 3.4 % of comparable ticks, so the signal is real —
 * but the mean cut was **3.15 U/h in front of a low and 3.16 U/h in front of none**, a ratio of
 * 0.99, and **92 % of the 5.5 U a day it would remove sits in front of no low at all**. It knows
 * when to worry and not what to cut. Arming it would trade a marker for a daily insulin loss.
 *
 * ## The question that is still open
 *
 * Not this rule, but its exemption. See [Verdict.wouldCapButForMeal]: a declared meal blocks the
 * rule on about one tick in seven, those ticks carry a median of some 5 U/h above the profile
 * basal, and a low follows twice as often as after a tick the cap would have taken. That is where
 * the insulin is, and it is measurable now that [Verdict.capUph] is written on every candidate tick
 * rather than only when the cap would be taken.
 *
 * Pure: the caller owns the rate.
 */
object BasalStackTerminalCap {

    data class Verdict(
        /** The rate would be brought back to the profile basal (armed or not). */
        val wouldCap: Boolean,
        val rateInUph: Double,
        /** The cap, when [wouldCap]. */
        val capUph: Double?,
        /** `IOB × ISF`, `null` without inputs. */
        val stackDropMgdl: Double?,
        /** `BG − 70`, `null` when glucose is not finite. */
        val bgMinusFloorMgdl: Double?,
        val declaredMealExempt: Boolean,
        /**
         * The stack rule holds and the rate is above the profile basal, and the ONLY thing stopping
         * the cap is the declared meal.
         *
         * This is the open question of this object, and it is a different one from [wouldCap].
         * Measured over 46 days: the rule is blocked here on about one tick in seven, those ticks
         * carry a median of some 5 U/h above the profile basal, and a low follows within 3 h about
         * twice as often as after a tick the cap would have taken. So the exemption, not the arming
         * flag, is where the insulin is. Whether removing or narrowing it would help is NOT settled:
         * a high rate before a low is not proof that cutting it prevents one, and the same corpus
         * showed the cap itself cannot pick which insulin to remove ([wouldCap] discriminates at a
         * ratio of 0.99).
         *
         * To decide, count these ticks and compare what follows them against ticks matched on
         * glucose, on IOB and on a declared meal where the rule does NOT hold. A narrowing worth
         * testing first: exempt only while glucose is still rising.
         */
        val wouldCapButForMeal: Boolean,
    )

    fun evaluate(
        rateUph: Double,
        profileBasalUph: Double,
        bgMgdl: Double,
        iobU: Double,
        isfMgdlPerU: Double?,
        declaredMealActive: Boolean,
    ): Verdict {
        val stackDrop = isfMgdlPerU
            ?.takeIf { it.isFinite() && it > 0.0 && iobU.isFinite() }
            ?.let { max(iobU, 0.0) * it }
        val bgMinusFloor = bgMgdl.takeIf { it.isFinite() }?.let { it - DynamicBasalStackCap.HYPO_FLOOR_MGDL }
        // Only a rate above the profile basal can be lowered: this never raises a rate.
        val aboveProfile = rateUph.isFinite() && profileBasalUph.isFinite() && profileBasalUph > 0.0 &&
            rateUph > profileBasalUph
        val ruleHolds = aboveProfile &&
            stackDrop != null &&
            bgMinusFloor != null &&
            stackDrop >= bgMinusFloor
        val wouldCap = ruleHolds && !declaredMealActive
        return Verdict(
            wouldCap = wouldCap,
            rateInUph = rateUph,
            // Written whenever the rate could be capped at all, not only when it would be. Without
            // that, a tick the declared meal exempted carried no cap to compare against, and the
            // counterfactual of the exemption could not be rebuilt from the journal afterwards.
            capUph = if (aboveProfile) profileBasalUph else null,
            stackDropMgdl = stackDrop,
            bgMinusFloorMgdl = bgMinusFloor,
            declaredMealExempt = declaredMealActive,
            wouldCapButForMeal = ruleHolds && declaredMealActive,
        )
    }
}
