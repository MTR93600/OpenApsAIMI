// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.corpus.value

import app.aaps.plugins.aimilearning.corpus.CorpusMarker
import app.aaps.plugins.aimilearning.corpus.CorpusPresence
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.inference.AimiUamFeatureVector
import app.aaps.plugins.aimilearning.inference.AimiUamInput
import app.aaps.plugins.aimilearning.inference.ValueFallBackReason
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The VALUE corpus (spec 7 sections 4.1 and 7) on SYNTHETIC samples only. */
class ValueCorpusBuilderTest {

    private val f = ValueCorpusFixtures

    /** Positions (0-based) of the six step windows and of `stepsAvailable`. */
    private val windows = 20..25
    private val available = 26

    private fun only(sample: ValueCorpusSample) = ValueCorpusBuilder.build(listOf(sample)).rows.single()

    @Test
    fun labelAboveMaxSmbIsBoundedToMaxSmb() {
        // 0.5 + (300 - 150) / 44 = 3.9 U, maxSMB 0.8 U.
        assertEquals(0.8, only(f.sample(outcomeBg30Mgdl = 300.0, maxSmbU = 0.8)).label)
    }

    @Test
    fun negativeLabelIsBoundedToZero() {
        // 0.5 + (100 - 150) / 44 is below 0.
        assertEquals(0.0, only(f.sample(outcomeBg30Mgdl = 100.0)).label)
    }

    @Test
    fun labelInsideTheBoundsIsKept() {
        assertEquals(1.0, only(f.sample()).label)
    }

    @Test
    fun maxSmbOfZeroGivesLabelZero() {
        assertEquals(0.0, only(f.sample(maxSmbU = 0.0)).label)
    }

    @Test
    fun exclusionReasonsAreCountedOncePerSample() {
        val samples = listOf(
            f.sample(rowId = 1),
            f.sample(rowId = 2, valueHead = false),
            f.sample(rowId = 3, deliveredSmbU = null),
            f.sample(rowId = 4, outcomeBg30Mgdl = null),
            f.sample(rowId = 5, predBg30Mgdl = null),
            f.sample(rowId = 6, predBg30Mgdl = Double.NaN),
            f.sample(rowId = 7, tick = f.dayTick.copy(sensUsedMgdlPerU = 0.0)),
            f.sample(rowId = 8, tick = f.dayTick.copy(sensUsedMgdlPerU = null)),
            f.sample(rowId = 9, maxSmbU = null),
            f.sample(rowId = 10, maxSmbU = -1.0),
            f.sample(rowId = 11, deliveredSmbU = -0.1),
            f.sample(rowId = 12, exclusionFlags = ExclusionFlags.F1_CGM_GAP),
            f.sample(rowId = 13, exclusionFlags = ExclusionFlags.F4_OPEN_LOOP_OR_SUSPENDED),
            f.sample(rowId = 14, exclusionFlags = ExclusionFlags.F5_TDD),
            f.sample(rowId = 15, exclusionFlags = ExclusionFlags.F8_BG_RANGE),
            f.sample(rowId = 16, exclusionFlags = ExclusionFlags.F10_SENSOR_WARMUP),
            f.sample(rowId = 17, exclusionFlags = ExclusionFlags.F11_LABEL_WINDOW_DISTURBED),
            // Two reasons: only the first one in the order of the enum is counted.
            f.sample(rowId = 18, predBg30Mgdl = null, exclusionFlags = ExclusionFlags.F1_CGM_GAP),
            // F2 comes with a missing outcome: counted as no outcome.
            f.sample(rowId = 19, outcomeBg30Mgdl = null, exclusionFlags = ExclusionFlags.F2_NO_OUTCOME),
        )
        val corpus = ValueCorpusBuilder.build(samples)
        assertEquals(listOf(1L), corpus.rows.map { it.rowId })
        assertEquals(samples.size, corpus.rowsInTable)
        assertEquals(
            mapOf(
                ValueCorpusExclusion.NOT_VALUE_HEAD to 1,
                ValueCorpusExclusion.NO_DELIVERED_DOSE to 1,
                ValueCorpusExclusion.NO_OUTCOME_BG30 to 2,
                ValueCorpusExclusion.NO_PREDICTION_BG30 to 3,
                ValueCorpusExclusion.NO_ISF to 2,
                ValueCorpusExclusion.NO_MAX_SMB to 2,
                ValueCorpusExclusion.LABEL_NOT_COMPUTABLE to 1,
                ValueCorpusExclusion.CGM_GAP to 1,
                ValueCorpusExclusion.OPEN_LOOP_OR_SUSPENDED to 1,
                ValueCorpusExclusion.TDD_NOT_RELIABLE to 1,
                ValueCorpusExclusion.BG_OUT_OF_RANGE to 1,
                ValueCorpusExclusion.SENSOR_WARMUP to 1,
                ValueCorpusExclusion.LABEL_WINDOW_DISTURBED to 1,
            ),
            corpus.excluded,
        )
        assertEquals(samples.size - 1, corpus.excludedTotal)
    }

    @Test
    fun rowsInTableCanBeGivenByTheCaller() {
        assertEquals(40, ValueCorpusBuilder.build(listOf(f.sample()), rowsInTable = 40).rowsInTable)
    }

    @Test
    fun nightSixZerosStayAvailable() {
        val row = only(f.sample(tick = f.nightTick))
        assertEquals(List(6) { 0.0 }, row.features.slice(windows))
        assertEquals(1.0, row.features[available])
    }

    @Test
    fun partialStepsAreUnavailableWithNeutralWindows() {
        val row = only(f.sample(tick = f.dayTick.copy(steps60m = null)))
        assertEquals(List(6) { 0.0 }, row.features.slice(windows))
        assertEquals(0.0, row.features[available])
        // Still a training row with every required feature: a missing step source is not a fault.
        assertTrue(row.presence and CorpusPresence.REQUIRED_FEATURES != 0)
    }

    @Test
    fun negativeStepWindowIsUnavailable() {
        val row = only(f.sample(tick = f.dayTick.copy(steps5m = -1)))
        assertEquals(List(6) { 0.0 }, row.features.slice(windows))
        assertEquals(0.0, row.features[available])
    }

    @Test
    fun noStepSourceGivesNeutralWindowsEvenWithValues() {
        val row = only(f.sample(tick = f.dayTick.copy(stepsAvailable = false)))
        assertEquals(List(6) { 0.0 }, row.features.slice(windows))
        assertEquals(0.0, row.features[available])
    }

    @Test
    fun stepsAreNeverMaskedByTheBuilder() {
        val row = only(f.sample())
        assertEquals(listOf(120.0, 260.0, 410.0, 800.0, 1500.0, 3900.0), row.features.slice(windows))
        assertEquals(1.0, row.features[available])
    }

    @Test
    fun outOfDomainValueIsKeptRawForTheRustCleaning() {
        val row = only(f.sample(tick = f.dayTick.copy(cobG = 520.0)))
        assertEquals(520.0, row.features[5])
        assertTrue(row.presence and CorpusPresence.REQUIRED_FEATURES != 0)
    }

    @Test
    fun missingRequiredFeatureClearsTheRequiredBitAndWritesNeutral() {
        val row = only(f.sample(tick = f.dayTick.copy(iobU = null)))
        assertEquals(0.0, row.features[4])
        assertEquals(CorpusPresence.LABEL or CorpusPresence.BASELINE, row.presence)
    }

    @Test
    fun missingOptionalFeatureKeepsTheRequiredBit() {
        val row = only(f.sample(tick = f.dayTick.copy(sensitivityRatio = null, lastCarbAgeMin = null, mealSignalAgeMin = null)))
        assertEquals(1.0, row.features[8])
        assertEquals(360.0, row.features[15])
        assertEquals(120.0, row.features[27])
        assertTrue(row.presence and CorpusPresence.REQUIRED_FEATURES != 0)
    }

    @Test
    fun missingBaselineClearsTheBaselineBit() {
        val row = only(f.sample(baselineSmbU = null))
        assertEquals(0.0, row.baseline)
        assertEquals(0, row.presence and CorpusPresence.BASELINE)
    }

    @Test
    fun smbShadowBecomesTheShadowMarker() {
        assertEquals(CorpusMarker.SHADOW, only(f.sample(exclusionFlags = ExclusionFlags.F6_SMB_SHADOW)).markers)
    }

    @Test
    fun labelAberrantFlagIsNotReadForTheValueHead() {
        assertEquals(0, only(f.sample(exclusionFlags = ExclusionFlags.F9_LABEL_ABERRANT)).markers)
    }

    @Test
    fun hostBaselineRowIsNotMlInfluenced() {
        val sample = f.sample()
        assertFalse(ValueCorpusBuilder.isMlInfluenced(sample))
        assertEquals(0, only(sample).markers)
    }

    @Test
    fun originsOtherThanMlAndUnknownAreNotMlInfluenced() {
        val notInfluenced = listOf(
            SampleDecisionOrigin.HISTORICAL_LOOP, SampleDecisionOrigin.BASELINE,
            SampleDecisionOrigin.SHADOW_BASELINE, SampleDecisionOrigin.MANUAL,
        )
        for (origin in notInfluenced) {
            assertFalse(ValueCorpusBuilder.isMlInfluenced(f.sample(decisionOrigin = origin)), origin.name)
        }
    }

    @Test
    fun mlOriginIsInfluencedEvenWhenTheValueEqualsTheBaseline() {
        assertTrue(ValueCorpusBuilder.isMlInfluenced(f.sample(decisionOrigin = SampleDecisionOrigin.ML)))
        assertEquals(CorpusMarker.ML_INFLUENCED, only(f.sample(decisionOrigin = SampleDecisionOrigin.ML)).markers)
    }

    @Test
    fun unknownOriginIsInfluenced() {
        assertTrue(ValueCorpusBuilder.isMlInfluenced(f.sample(decisionOrigin = SampleDecisionOrigin.UNKNOWN)))
        assertEquals(CorpusMarker.ML_INFLUENCED, only(f.sample(decisionOrigin = SampleDecisionOrigin.UNKNOWN)).markers)
    }

    @Test
    fun activePhaseIsInfluencedWhateverTheOrigin() {
        val sample = f.sample(decisionOrigin = SampleDecisionOrigin.BASELINE, phase = SamplePhase.ACTIVE)
        assertTrue(ValueCorpusBuilder.isMlInfluenced(sample))
        assertEquals(CorpusMarker.ML_INFLUENCED, only(sample).markers)
        assertFalse(ValueCorpusBuilder.isMlInfluenced(f.sample(phase = SamplePhase.SHADOW)))
    }

    @Test
    fun activeModelIdIsInfluencedWhateverTheOriginAndPhase() {
        val sample = f.sample(decisionOrigin = SampleDecisionOrigin.BASELINE, phase = SamplePhase.SHADOW, activeModelId = "model-1")
        assertTrue(ValueCorpusBuilder.isMlInfluenced(sample))
        assertEquals(CorpusMarker.ML_INFLUENCED, only(sample).markers)
    }

    @Test
    fun shadowAndMlInfluencedMarkersAddUp() {
        val sample = f.sample(exclusionFlags = ExclusionFlags.F6_SMB_SHADOW, phase = SamplePhase.ACTIVE)
        assertEquals(CorpusMarker.SHADOW or CorpusMarker.ML_INFLUENCED, only(sample).markers)
    }

    @Test
    fun rowOfAnotherHostIsExcludedAndCounted() {
        val corpus = ValueCorpusBuilder.build(
            listOf(f.sample(rowId = 1), f.sample(rowId = 2, hostId = "OPENAPS_SMB"), f.sample(rowId = 3, hostId = null), f.sample(rowId = 4, hostId = "aimi")),
        )
        assertEquals(listOf(1L), corpus.rows.map { it.rowId })
        assertEquals(mapOf(ValueCorpusExclusion.NOT_AIMI_HOST to 3), corpus.excluded)
    }

    @Test
    fun rowOfAnotherFeatureSchemaVersionIsExcludedAndCounted() {
        val corpus = ValueCorpusBuilder.build(
            listOf(f.sample(rowId = 1), f.sample(rowId = 2, featureSchemaVersion = 2), f.sample(rowId = 3, featureSchemaVersion = 0)),
        )
        assertEquals(listOf(1L), corpus.rows.map { it.rowId })
        assertEquals(mapOf(ValueCorpusExclusion.NOT_FEATURE_SCHEMA_V1 to 2), corpus.excluded)
    }

    @Test
    fun hostIsCheckedBeforeSchemaAndHead() {
        val corpus = ValueCorpusBuilder.build(
            listOf(
                f.sample(rowId = 1, hostId = "OPENAPS_SMB", featureSchemaVersion = 2, valueHead = false),
                f.sample(rowId = 2, featureSchemaVersion = 2, valueHead = false),
            ),
        )
        assertEquals(
            mapOf(ValueCorpusExclusion.NOT_AIMI_HOST to 1, ValueCorpusExclusion.NOT_FEATURE_SCHEMA_V1 to 1),
            corpus.excluded,
        )
    }

    @Test
    fun reconstructedFromTreatmentsIsLeftToTheRustPipeline() {
        val row = only(f.sample(provenance = CorpusProvenance.RECONSTRUCTED_TREATMENTS))
        assertEquals(CorpusProvenance.RECONSTRUCTED_TREATMENTS, row.provenance)
    }

    @Test
    fun rowsAreSortedByTimeThenRowId() {
        val corpus = ValueCorpusBuilder.build(
            listOf(
                f.sample(rowId = 3, timestampMs = 2_000),
                f.sample(rowId = 2, timestampMs = 1_000),
                f.sample(rowId = 1, timestampMs = 2_000),
            ),
        )
        assertEquals(listOf(2L, 1L, 3L), corpus.rows.map { it.rowId })
    }

    @Test
    fun trainingRowIsTheSameVectorAsTheCall() {
        // Same tick, block kept: the call gives exactly the features of the corpus row.
        val call = AimiUamFeatureVector.build(f.dayTick, stepsBlockMasked = false)
        assertIs<AimiUamInput.UseModel>(call)
        assertEquals(call.features, only(f.sample()).features)
        assertEquals(AimiUamFeatureSchemaV1.FEATURE_COUNT, call.features.size)
    }

    @Test
    fun callStillFallsBackWhereTheCorpusKeepsTheRow() {
        val tick = f.dayTick.copy(cobG = 520.0)
        val call = AimiUamFeatureVector.build(tick, stepsBlockMasked = false)
        assertEquals(AimiUamInput.FallBackToUamModel(ValueFallBackReason.OUT_OF_DOMAIN, 6), call)
        assertEquals(520.0, only(f.sample(tick = tick)).features[5])
    }
}
