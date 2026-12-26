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
 * Four sibling branches are deliberately NOT bound, and each carries a comment that says why:
 *  - the "strong rise" branch is already capped at `profile basal × 2.0`, which is tighter;
 *  - the dinner branch multiplies by 0.5 or 0.8, so it is a brake and the bound would raise it;
 *  - the meal branch for the first 30 minutes of a mode keeps its `× 10.0`, so that a meal dose is
 *    never delayed at its start;
 *  - the "eventual BG > 120" branch multiplies `basalEstimate`, a TDD estimate already capped at
 *    `max_basal`, so it produces no aberrant rate. Measured over 230 occurrences, its output stayed
 *    between 0.52 and 2.62 U/h. The bound would have been smaller on all 230, only because the
 *    estimate runs about 1.4x the profile basal, so it would quietly replace the estimate rather
 *    than catch an amplifier.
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

    data class Verdict(
        val branch: Branch,
        val rawUph: Double,
        val boundUph: Double,
        /** The raw rate is above the bound (armed or not). */
        val wouldBind: Boolean,
        val applied: Boolean,
        /** Rate to use. */
        val rateOutUph: Double,
    )

    /** [glucoseFactor] is the engine's `interpolateBasal(bg)`, passed in so the curve exists only once. */
    fun evaluate(branch: Branch, rawUph: Double, profileBasalUph: Double, glucoseFactor: Double, armed: Boolean): Verdict {
        val bound = profileBasalUph * glucoseFactor
        val wouldBind = rawUph.isFinite() && profileBasalUph > 0.0 && bound.isFinite() && rawUph > bound
        val applied = wouldBind && armed
        return Verdict(branch, rawUph, bound, wouldBind, applied, if (applied) bound else rawUph)
    }
}
