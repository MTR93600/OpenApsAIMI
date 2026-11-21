// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlSample

/**
 * What decided the dose of one tick, and what a model answered, as it goes into the sample.
 *
 * - [MlSample.Phase.BASELINE] / [MlSample.DecisionOrigin.BASELINE]: no model answered.
 * - [MlSample.Phase.SHADOW] / [MlSample.DecisionOrigin.SHADOW_BASELINE]: a model answered in silent
 *   evaluation; the host kept its own value.
 * - [MlSample.Phase.ACTIVE] / [MlSample.DecisionOrigin.ML]: the ACTIVE model gave the value the host
 *   used. [activeModelId] and [predictedActiveU] are set together (spec 1, column 39).
 * - [MlSample.Phase.ACTIVE] / [MlSample.DecisionOrigin.BASELINE]: a model is active but did not answer
 *   on this tick (the host kept its own value). The phase still marks the row, on the safe side.
 *
 * [pluginValueU] is the value of the model that answered the tick (spec 7 section 6), after the cap.
 */
data class MlTickDecision(
    val phase: MlSample.Phase,
    val decisionOrigin: MlSample.DecisionOrigin,
    val pluginValueU: Double? = null,
    val predictedActiveU: Double? = null,
    val activeModelId: String? = null,
    val predictedShadowU: Double? = null,
    val shadowModelId: String? = null,
) {

    companion object {

        /** The host baseline alone decided. */
        val BASELINE = MlTickDecision(MlSample.Phase.BASELINE, MlSample.DecisionOrigin.BASELINE)
    }
}
