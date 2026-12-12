// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.corpus.residual

import app.aaps.plugins.aimilearning.corpus.CorpusGoldenFixtures
import app.aaps.plugins.aimilearning.corpus.CorpusMarker
import app.aaps.plugins.aimilearning.corpus.CorpusPresence
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.corpus.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.inference.AimiUamFeatureVector
import app.aaps.plugins.aimilearning.inference.AimiUamInput
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The AIMI RESIDUAL corpus of spec 7 D7-18: the label of spec 6 (error of the AIMI prediction at
 * 30 minutes, in U, signed) on the 28 `aimi-uam-v1` features. Synthetic values only.
 */
class AimiResidualCorpusBuilderTest {

    private val t0 = 1_700_000_000_000L

    private fun sample(
        rowId: Long = 1L,
        timestampMs: Long = t0,
        hostId: String? = "AIMI",
        featureSchemaVersion: Int = 1,
        outcomeBg30Mgdl: Double? = 172.0,
        predBg30Mgdl: Double? = 150.0,
        baselineSmbU: Double? = 0.6,
        maxSmbU: Double? = 1.0,
        exclusionFlags: Int = 0,
        decisionOrigin: SampleDecisionOrigin = SampleDecisionOrigin.BASELINE,
        pluginValueU: Double? = null,
        regimeIncoherent: Boolean = false,
    ) = AimiResidualCorpusSample(
        rowId = rowId,
        timestampMs = timestampMs,
        hostId = hostId,
        featureSchemaVersion = featureSchemaVersion,
        provenance = CorpusProvenance.NATIVE,
        tick = CorpusGoldenFixtures.dayTick,
        outcomeBg30Mgdl = outcomeBg30Mgdl,
        predBg30Mgdl = predBg30Mgdl,
        baselineSmbU = baselineSmbU,
        maxSmbU = maxSmbU,
        baselineFormulaVersion = 3,
        exclusionFlags = exclusionFlags,
        decisionOrigin = decisionOrigin,
        pluginValueU = pluginValueU,
        regimeId = 7,
        regimeIncoherent = regimeIncoherent,
    )

    @Test
    fun the_label_is_the_signed_prediction_error_over_the_isf() {
        // ISF of the day tick: 44. (172 - 150) / 44 = 0.5 U and (128 - 150) / 44 = -0.5 U.
        val corpus = AimiResidualCorpusBuilder.build(listOf(sample(rowId = 1), sample(rowId = 2, timestampMs = t0 + 1, outcomeBg30Mgdl = 128.0)))
        assertEquals(listOf(0.5, -0.5), corpus.rows.map { it.label })
        assertTrue(corpus.excluded.isEmpty())
    }

    @Test
    fun a_label_below_zero_is_kept_and_never_bounded() {
        // The VALUE label of before cut every value below 0; this one keeps the sign and the size.
        val row = AimiResidualCorpusBuilder.build(listOf(sample(outcomeBg30Mgdl = 62.0))).rows.single()
        assertEquals(-2.0, row.label)
    }

    @Test
    fun the_row_has_the_28_features_of_the_call_and_the_baseline() {
        val row = AimiResidualCorpusBuilder.build(listOf(sample())).rows.single()
        assertEquals(AimiUamFeatureSchemaV1.FEATURE_COUNT, row.features.size)
        assertEquals(assertIs<AimiUamInput.UseModel>(AimiUamFeatureVector.prepareResidual(CorpusGoldenFixtures.dayTick)).features, row.features)
        assertEquals(0.6, row.baseline)
        assertEquals(CorpusPresence.LABEL or CorpusPresence.BASELINE or CorpusPresence.REQUIRED_FEATURES, row.presence)
        assertEquals(3, row.baselineFormulaVersion)
        assertEquals(7, row.regimeId)
        assertEquals(0, row.markers)
    }

    @Test
    fun rows_of_both_head_modes_are_read_because_the_label_only_reads_raw_fields() {
        // A sample has no head mode here on purpose: the rows written before D7-18 say VALUE.
        val corpus = AimiResidualCorpusBuilder.build(listOf(sample()))
        assertEquals(1, corpus.rows.size)
    }

    @Test
    fun each_left_out_sample_is_counted_once_for_its_first_reason() {
        val samples = listOf(
            sample(rowId = 1, hostId = "OPENAPS_SMB"),
            sample(rowId = 2, featureSchemaVersion = 2),
            sample(rowId = 3, baselineSmbU = null),
            sample(rowId = 4, baselineSmbU = Double.NaN),
            sample(rowId = 5, outcomeBg30Mgdl = null),
            sample(rowId = 6, predBg30Mgdl = null),
            sample(rowId = 7, exclusionFlags = ExclusionFlags.F1_CGM_GAP),
            sample(rowId = 8, exclusionFlags = ExclusionFlags.F4_OPEN_LOOP_OR_SUSPENDED),
            sample(rowId = 9, exclusionFlags = ExclusionFlags.F5_TDD),
            sample(rowId = 10, exclusionFlags = ExclusionFlags.F8_BG_RANGE),
            sample(rowId = 11, exclusionFlags = ExclusionFlags.F10_SENSOR_WARMUP),
            sample(rowId = 12, exclusionFlags = ExclusionFlags.F11_LABEL_WINDOW_DISTURBED),
        )
        val corpus = AimiResidualCorpusBuilder.build(samples)
        assertTrue(corpus.rows.isEmpty())
        assertEquals(
            mapOf(
                AimiResidualCorpusExclusion.NOT_AIMI_HOST to 1,
                AimiResidualCorpusExclusion.NOT_FEATURE_SCHEMA_V1 to 1,
                AimiResidualCorpusExclusion.NO_BASELINE to 2,
                AimiResidualCorpusExclusion.NO_OUTCOME_BG30 to 1,
                AimiResidualCorpusExclusion.NO_PREDICTION_BG30 to 1,
                AimiResidualCorpusExclusion.CGM_GAP to 1,
                AimiResidualCorpusExclusion.OPEN_LOOP_OR_SUSPENDED to 1,
                AimiResidualCorpusExclusion.TDD_NOT_RELIABLE to 1,
                AimiResidualCorpusExclusion.BG_OUT_OF_RANGE to 1,
                AimiResidualCorpusExclusion.SENSOR_WARMUP to 1,
                AimiResidualCorpusExclusion.LABEL_WINDOW_DISTURBED to 1,
            ),
            corpus.excluded,
        )
        assertEquals(samples.size, corpus.excludedTotal)
    }

    @Test
    fun filter_f9_is_not_read() {
        // F9 judges labelSmbU, which holds the UAM model output on an AIMI row, not this label.
        assertEquals(1, AimiResidualCorpusBuilder.build(listOf(sample(exclusionFlags = ExclusionFlags.F9_LABEL_ABERRANT))).rows.size)
    }

    @Test
    fun markers_shadow_and_incoherent_regime() {
        val rows = AimiResidualCorpusBuilder.build(
            listOf(
                sample(rowId = 1, exclusionFlags = ExclusionFlags.F6_SMB_SHADOW),
                sample(rowId = 2, timestampMs = t0 + 1, regimeIncoherent = true),
            ),
        ).rows
        assertEquals(CorpusMarker.SHADOW, rows[0].markers)
        assertEquals(CorpusMarker.REGIME_INCOHERENT, rows[1].markers)
    }

    @Test
    fun the_applied_adjustment_is_the_value_minus_the_bounded_baseline() {
        assertEquals(0.05, AimiResidualCorpusBuilder.appliedAdjustmentU(SampleDecisionOrigin.ML, 0.65, 0.6, 1.0)!!, 1e-12)
        // The baseline is bounded to maxSMB first: UAM model 1.5, maxSMB 1.0, value 0.95 gives -0.05.
        assertEquals(-0.05, AimiResidualCorpusBuilder.appliedAdjustmentU(SampleDecisionOrigin.ML, 0.95, 1.5, 1.0)!!, 1e-12)
        assertNull(AimiResidualCorpusBuilder.appliedAdjustmentU(SampleDecisionOrigin.BASELINE, 0.65, 0.6, 1.0))
        assertNull(AimiResidualCorpusBuilder.appliedAdjustmentU(SampleDecisionOrigin.ML, null, 0.6, 1.0))
        assertNull(AimiResidualCorpusBuilder.appliedAdjustmentU(SampleDecisionOrigin.ML, 0.65, 0.6, null))
    }

    @Test
    fun ml_influence_follows_the_residual_rule_on_the_applied_adjustment() {
        // |a| above 0.005 U: influenced. At or below: not. Unknown a(t) on an ML tick, or UNKNOWN origin: influenced.
        fun marker(origin: SampleDecisionOrigin, value: Double?, maxSmb: Double? = 1.0) =
            AimiResidualCorpusBuilder.build(listOf(sample(decisionOrigin = origin, pluginValueU = value, maxSmbU = maxSmb))).rows.single().markers
        assertEquals(CorpusMarker.ML_INFLUENCED, marker(SampleDecisionOrigin.ML, 0.65))
        assertEquals(CorpusMarker.ML_INFLUENCED, marker(SampleDecisionOrigin.ML, 0.55))
        assertEquals(0, marker(SampleDecisionOrigin.ML, 0.604))
        assertEquals(CorpusMarker.ML_INFLUENCED, marker(SampleDecisionOrigin.ML, null))
        assertEquals(CorpusMarker.ML_INFLUENCED, marker(SampleDecisionOrigin.ML, 0.6, maxSmb = null))
        assertEquals(CorpusMarker.ML_INFLUENCED, marker(SampleDecisionOrigin.UNKNOWN, null))
        assertEquals(0, marker(SampleDecisionOrigin.SHADOW_BASELINE, 0.9))
        assertEquals(0, marker(SampleDecisionOrigin.BASELINE, null))
    }

    @Test
    fun rows_are_in_time_then_row_id_order() {
        val corpus = AimiResidualCorpusBuilder.build(listOf(sample(rowId = 3, timestampMs = t0 + 5), sample(rowId = 2, timestampMs = t0), sample(rowId = 1, timestampMs = t0)))
        assertEquals(listOf(1L, 2L, 3L), corpus.rows.map { it.rowId })
    }

    @Test
    fun the_aimi_host_takes_residual_models_of_its_own_schema() {
        assertEquals(HeadMode.RESIDUAL, HostModelKind.headModeOf(HostModelKind.HOST_AIMI))
        assertEquals(HeadMode.RESIDUAL, HostModelKind.headModeOf(HostModelKind.HOST_OPENAPS_SMB))
        assertEquals(AimiUamFeatureSchemaV1.SCHEMA_ID, HostModelKind.schemaIdOf(HostModelKind.HOST_AIMI))
        assertEquals(SmbFeatureSchemaV1.SCHEMA_ID, HostModelKind.schemaIdOf(HostModelKind.HOST_OPENAPS_SMB))
        assertNull(HostModelKind.schemaIdOf("AUTOISF"))
        assertFalse(HostModelKind.headModeOf(HostModelKind.HOST_AIMI) == HeadMode.VALUE)
    }
}
