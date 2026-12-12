// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.aimi

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.plugins.aimilearning.corpus.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.ml.residual.ResidualFixtures
import app.aaps.plugins.ml.residual.toAimiResidualShadowTick
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The stored AIMI row as a tick of the silent evaluation (spec 7 D7-18). Synthetic values only. */
class MlAimiShadowTickTest {

    private val t0 = ResidualFixtures.T0

    /** A resolved native AIMI row, written with the VALUE head like every row before D7-18. */
    private fun aimiRow(
        headMode: MlHeadMode = MlHeadMode.VALUE,
        origin: MlSample.DecisionOrigin = MlSample.DecisionOrigin.BASELINE,
        pluginValueU: Double? = null,
    ): MlSample = ResidualFixtures.smbSample(t0, host = "AIMI").copy(
        headMode = headMode,
        decisionOrigin = origin,
        pluginValueU = pluginValueU,
        baselineSmbU = 0.6,
        maxSmbU = 1.0,
        tdd7dPerHour = 1.6,
    )

    @Test
    fun the_28_features_are_sent_and_the_tick_carries_the_raw_fields() {
        var count = -1
        val tick = assertNotNull(aimiRow().toAimiResidualShadowTick { features -> count = features.size; 0.25 })
        assertEquals(AimiUamFeatureSchemaV1.FEATURE_COUNT, count)
        assertEquals(0.25, tick.residualU)
        assertEquals(0.6, tick.baselineSmbU)
        assertEquals(150.0, tick.predBg30Mgdl)
        assertEquals(155.0, tick.outcomeBg30Mgdl)
        assertEquals(50.0, tick.sensUsedMgdlPerU)
        assertNull(tick.appliedAdjustmentU)
    }

    @Test
    fun rows_of_both_head_modes_are_judged() {
        assertNotNull(aimiRow(headMode = MlHeadMode.VALUE).toAimiResidualShadowTick { 0.0 })
        assertNotNull(aimiRow(headMode = MlHeadMode.RESIDUAL).toAimiResidualShadowTick { 0.0 })
    }

    @Test
    fun the_applied_adjustment_of_an_ml_tick_is_the_value_minus_the_uam_model_value() {
        val tick = assertNotNull(aimiRow(origin = MlSample.DecisionOrigin.ML, pluginValueU = 0.65).toAimiResidualShadowTick { 0.0 })
        assertEquals(SampleDecisionOrigin.ML, tick.decisionOrigin)
        assertEquals(0.05, tick.appliedAdjustmentU!!, 1e-9)
    }

    @Test
    fun another_host_a_pending_row_an_imported_row_or_no_answer_give_no_tick() {
        assertNull(ResidualFixtures.smbSample(t0).toAimiResidualShadowTick { 0.0 })
        assertNull(aimiRow().copy(resolvedAtMs = null).toAimiResidualShadowTick { 0.0 })
        assertNull(aimiRow().copy(provenance = MlSample.Provenance.RECONSTRUCTED_BDD).toAimiResidualShadowTick { 0.0 })
        assertNull(aimiRow().copy(schemaVersion = 2).toAimiResidualShadowTick { 0.0 })
        assertNull(aimiRow().toAimiResidualShadowTick { null })
        assertNull(aimiRow().toAimiResidualShadowTick { Double.NaN })
    }
}
