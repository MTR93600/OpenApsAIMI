// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.inference

/** What to do with a VALUE model on one tick. */
enum class ValueModelCallDecision {

    /** Call the model. */
    USE_MODEL,

    /** Do not call the model on this tick: the host keeps the output of the UAM model. */
    FALL_BACK_TO_UAM_MODEL,
}

/**
 * The call rule of spec 7 section 4.1 ("Règle à l'appel"), decision D7-11. Pure, no I/O.
 *
 * "Missing steps" means that the steps are not available: no source answered, or the answer is
 * partial (not all six windows known, 0 or more). Sleeping gives six measured zeros with
 * `stepsAvailable = 1`: that is a normal case, the model answers, also at 0 per mille.
 *
 * The training side computes [ValueModelInputPlan.trainingMissingPermille] with FLOOR
 * (`floor(1000 * missingRows / allRows)`), so a training with 4.99 % missing rows gives 49 and
 * falls back here. Both sides use the same all-six rule for "available".
 */
object ValueModelCallRule {

    /**
     * Spec 7 section 4.1: when the `STEPS` block is kept and the tick has no steps, the model is
     * used only if at least 5 % (50 per mille) of its training rows had no steps. Below that, the
     * model has almost never seen the case and the host falls back to the UAM model value.
     */
    const val FALL_BACK_BELOW_MISSING_PERMILLE = 50

    /**
     * - `STEPS` block masked: [ValueModelCallDecision.USE_MODEL] (the steps are set to neutral).
     * - Block kept and [stepsAvailable] true (also 0 steps at night): [ValueModelCallDecision.USE_MODEL].
     * - Block kept and [stepsAvailable] false: [ValueModelCallDecision.FALL_BACK_TO_UAM_MODEL] when the
     *   training had fewer than [FALL_BACK_BELOW_MISSING_PERMILLE] per mille of rows with no steps,
     *   else [ValueModelCallDecision.USE_MODEL].
     *
     * [stepsAvailable] must be the availability really used for the vector:
     * [AimiUamFeatureVector.prepare] passes the checked value, not the raw flag of the request.
     */
    fun decide(plan: ValueModelInputPlan, stepsAvailable: Boolean): ValueModelCallDecision = when {
        plan.stepsBlockMasked -> ValueModelCallDecision.USE_MODEL
        stepsAvailable -> ValueModelCallDecision.USE_MODEL
        plan.trainingMissingPermille < FALL_BACK_BELOW_MISSING_PERMILLE -> ValueModelCallDecision.FALL_BACK_TO_UAM_MODEL
        else -> ValueModelCallDecision.USE_MODEL
    }
}
