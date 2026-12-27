// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlSample

/**
 * What decided the dose of one tick, and what a model answered, as it goes into the sample.
 *
 * - [MlSample.Phase.BASELINE] / [MlSample.DecisionOrigin.BASELINE]: no model answered.
 * - [MlSample.Phase.SHADOW] / [MlSample.DecisionOrigin.SHADOW_BASELINE]: a model answered in silent
 *   evaluation; the host kept its own value.
 * - [MlSample.Phase.ACTIVE] / [MlSample.DecisionOrigin.ML]: the ACTIVE model decided the dose the host
 *   used. [activeModelId] and [predictedActiveU] are set together (spec 1, column 39). For a VALUE
 *   model [predictedActiveU] is the value; for a RESIDUAL model it is the adjustment `a(t)`.
 * - [MlSample.Phase.ACTIVE] / [MlSample.DecisionOrigin.BASELINE]: a model is active but did not answer
 *   on this tick (the host kept its own value). The phase still marks the row, on the safe side.
 *
 * [pluginValueU] is the value of the VALUE model that answered the tick (spec 7 section 6), after the
 * cap. [adjustmentCapU] is the cap a RESIDUAL model really had on this tick (stage 0 times the context
 * factor); null lets the capture write the stage 0 cap of the baseline.
 *
 * [tickOutcome] is the outcome code of the path on this tick. The fields above say what the row
 * looks like; this one says which way the path went to get there, and it is the ONLY thing that
 * tells a direct trial from an ordinary ACTIVE run - they write identical values everywhere else.
 */
data class MlTickDecision(
    val phase: MlSample.Phase,
    val decisionOrigin: MlSample.DecisionOrigin,
    val pluginValueU: Double? = null,
    val predictedActiveU: Double? = null,
    val activeModelId: String? = null,
    val predictedShadowU: Double? = null,
    val shadowModelId: String? = null,
    val adjustmentCapU: Double? = null,
    val tickOutcome: String? = null,
) {

    companion object {

        /** The host baseline alone decided. */
        val BASELINE = MlTickDecision(MlSample.Phase.BASELINE, MlSample.DecisionOrigin.BASELINE)
    }
}
