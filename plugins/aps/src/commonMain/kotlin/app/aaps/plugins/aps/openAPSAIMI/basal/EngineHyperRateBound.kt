package app.aaps.plugins.aps.openAPSAIMI.basal

/**
 * Bound for the engine branches that have none of their own.
 *
 * All of them share one shape: they multiply a basal that **already holds a glucose curve** by a
 * second factor. `computeFinalBasal` is `smoothBasal × interpolate(bg, combinedDelta)` capped at
 * 8 U/h, so it is near its own cap most of the time; a second multiplier on top of it is what
 * produces the aberrant rates. The bound keeps **one** glucose factor only:
 * `profile basal × interpolateBasal(bg, combinedDelta)`. That factor is a pure function of glucose,
 * 0.5 at 80 mg/dL up to 5.0 at 180 mg/dL and above - it takes `combinedDelta` as a parameter but
 * never reads it.
 *
 * Measured over 569 verdicts between 2026-11-11 and 2026-12-26, on the first two branches only:
 * the raw rate was above the bound on 569 of 569, median 37.5 U/h against a bound of 2.14 U/h, worst
 * case 244.75 against 3.00. `max_basal` does bound them later, but it is a ceiling, not a decision:
 * the raw rate reached it on 74 % of those ticks, so the branch was in effect asking for "the most
 * the settings allow" rather than for a rate.
 *
 * The branches:
 *  - [Branch.SLOW_RISE] multiplies by `combinedDelta`, which has no limit at all.
 *  - [Branch.MEAL_RISING_DELTA] multiplies by `delta × boost`, which has no limit either.
 *  - [Branch.EVENTUAL_BG_110] and [Branch.HONEYMOON_BG_170] multiply by the glucose factor a
 *    second time.
 *
 * These four are the ones bound today. Other branches of the same engine are NOT bound, and each
 * carries a comment that says why. The list here is not an inventory of the engine: read the code.
 *  - the "strong rise" branch is already capped at `profile basal × 2.0`. That cap is below the
 *    bound at any glucose over about 93 mg/dL, so the bound would never fire there anyway;
 *  - the meal branch for the first 30 minutes of a mode keeps its `× 10.0`, so that a meal dose is
 *    never delayed at its start;
 *  - the "eventual BG > 120" branch multiplies `basalEstimate`, a TDD estimate that stays far from
 *    `max_basal`, so it produces no aberrant rate. Measured over 230 occurrences, its output stayed
 *    between 0.52 and 2.62 U/h. The bound would have been smaller on all 230, only because the
 *    estimate runs about 1.4x the profile basal, so it would quietly replace the estimate rather
 *    than catch an amplifier;
 *  - the dinner branch multiplies by 0.5 or 0.8. That reads like a brake and is not one: the
 *    factor applies to `finalBasalRate`, built with the much steeper `interpolate` curve, so at
 *    160 mg/dL the branch can ask about 8x the profile basal and the bound would halve it. It is
 *    left alone for now only because no occurrence of it has been measured yet.
 *
 * **The bound can never raise a rate.** [evaluate] gives back `min(raw, bound)` when it is armed,
 * and the raw rate untouched otherwise. So a branch whose result already sits under the bound is
 * not changed by being routed through here; it is only the reporting that it gains.
 *
 * **It only acts in hyperglycaemia**, over [MIN_BG_MGDL]. Without that guard the name would be a
 * lie: the glucose factor falls under 1.0 below about 93 mg/dL, so the "hyper" bound would have cut
 * a rising rate to less than the profile basal at normal glucose. Two of the branches carry their
 * own glucose guard and two do not. On the 569 verdicts measured to 2026-12-26 the guard changes
 * nothing: the lowest glucose seen on either armed branch was 120.2 mg/dL.
 *
 * Shadow first: exported on every tick these branches run, applied only when
 * `BooleanKey.OApsAIMIEngineHyperRateBound` is on (off by default).
 */
object EngineHyperRateBound {

    enum class Branch {
        SLOW_RISE,
        EVENTUAL_BG_110,

        /** Meal window past 30 min and glucose rising: `final basal × (delta × boost)`. */
        MEAL_RISING_DELTA,

        /** Honeymoon, BG > 170 and rising: `final basal × glucose factor`. */
        HONEYMOON_BG_170,
    }

    /**
     * Glucose under which the bound only reports and never acts, mg/dL.
     *
     * The glucose factor crosses 2.0 here, and falls under 1.0 at about 93 mg/dL. Below this value
     * the bound would ask for less than twice the profile basal while glucose is rising, which is
     * not what a ceiling on an amplifier is for.
     */
    const val MIN_BG_MGDL = 120.0

    data class Verdict(
        val branch: Branch,
        val rawUph: Double,
        val boundUph: Double,
        /** The raw rate is above the bound. True whether or not the bound is armed or allowed to act. */
        val wouldBind: Boolean,
        /** Glucose is at or over [MIN_BG_MGDL], so the bound is allowed to act on this tick. */
        val inHyper: Boolean,
        val applied: Boolean,
        /** Rate to use. Never larger than [rawUph]. */
        val rateOutUph: Double,
    )

    /**
     * @param glucoseFactor the engine's `interpolateBasal(bg)`, passed in so the curve exists only once.
     * @param bgMgdl the glucose of this tick. A value that is not finite blocks the bound, the same
     *   way an unreadable input blocks it everywhere else here: this code may only ever take insulin
     *   away from a branch it understands.
     */
    fun evaluate(
        branch: Branch,
        rawUph: Double,
        profileBasalUph: Double,
        glucoseFactor: Double,
        bgMgdl: Double,
        armed: Boolean,
    ): Verdict {
        val bound = profileBasalUph * glucoseFactor
        val wouldBind = rawUph.isFinite() && profileBasalUph > 0.0 && bound.isFinite() && rawUph > bound
        val inHyper = bgMgdl.isFinite() && bgMgdl >= MIN_BG_MGDL
        val applied = wouldBind && inHyper && armed
        return Verdict(branch, rawUph, bound, wouldBind, inHyper, applied, if (applied) bound else rawUph)
    }
}
