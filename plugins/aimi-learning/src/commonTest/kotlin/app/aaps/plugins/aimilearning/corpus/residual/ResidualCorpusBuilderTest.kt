// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.corpus.residual

import app.aaps.plugins.aimilearning.corpus.CorpusFormat
import app.aaps.plugins.aimilearning.corpus.CorpusHeadMode
import app.aaps.plugins.aimilearning.corpus.CorpusMarker
import app.aaps.plugins.aimilearning.corpus.CorpusPresence
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.corpus.CorpusSchema
import app.aaps.plugins.aimilearning.corpus.value.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.inference.SmbFeatureVector
import app.aaps.plugins.aimilearning.inference.SmbInput
import app.aaps.plugins.aimilearning.inference.SmbTickValues
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The RESIDUAL corpus (spec 6 sections 4.3, 4.4 and 5.1) on SYNTHETIC samples only. No value comes from a person. */
class ResidualCorpusBuilderTest {

    private companion object {

        const val T0 = 1_700_000_000_000L
        const val SMB = "OPENAPS_SMB"
    }

    /** A day tick: every value inside its domain. */
    private val dayTick = SmbTickValues(
        bgMgdl = 150.0,
        deltaMgdl5m = 3.0,
        shortAvgDeltaMgdl5m = 2.5,
        longAvgDeltaMgdl5m = 1.5,
        iobU = 2.2,
        cobG = 15.0,
        targetBgMgdl = 105.0,
        sensUsedMgdlPerU = 44.0,
        sensitivityRatio = 1.1,
        tdd7dPerHour = 1.8,
        tdd2dPerHour = 1.9,
        tddDailyPerHour = 2.0,
        tdd24hPerHour = 2.1,
        hourOfDay = 14,
        isWeekend = false,
        lastCarbAgeMin = 90,
        profileIsfMgdlPerU = 48.0,
        profileIcGPerU = 9.0,
        profileBasalUPerH = 0.9,
        insulinEndHours = 6.0,
    )

    private val dayVector = listOf(
        150.0, 3.0, 2.5, 1.5, 2.2, 15.0, 105.0, 44.0, 1.1, 1.8,
        1.9, 2.0, 2.1, 14.0, 0.0, 90.0, 48.0, 9.0, 0.9, 6.0,
    )

    /** A sample that enters the corpus with label (172 - 150) / 44 = 0.5 U. */
    private fun sample(
        rowId: Long = 1L,
        timestampMs: Long = T0,
        hostId: String? = SMB,
        featureSchemaVersion: Int = 1,
        valueHead: Boolean = false,
        provenance: CorpusProvenance = CorpusProvenance.NATIVE,
        tick: SmbTickValues = dayTick,
        outcomeBg30Mgdl: Double? = 172.0,
        predBg30Mgdl: Double? = 150.0,
        baselineSmbU: Double? = 0.75,
        baselineFormulaVersion: Int = 1,
        exclusionFlags: Int = 0,
        decisionOrigin: SampleDecisionOrigin = SampleDecisionOrigin.BASELINE,
        appliedAdjustmentU: Double? = null,
        regimeId: Int = 7,
    ) = ResidualCorpusSample(
        rowId = rowId,
        timestampMs = timestampMs,
        hostId = hostId,
        featureSchemaVersion = featureSchemaVersion,
        valueHead = valueHead,
        provenance = provenance,
        tick = tick,
        outcomeBg30Mgdl = outcomeBg30Mgdl,
        predBg30Mgdl = predBg30Mgdl,
        baselineSmbU = baselineSmbU,
        baselineFormulaVersion = baselineFormulaVersion,
        exclusionFlags = exclusionFlags,
        decisionOrigin = decisionOrigin,
        appliedAdjustmentU = appliedAdjustmentU,
        regimeId = regimeId,
    )

    private fun only(sample: ResidualCorpusSample) = ResidualCorpusBuilder.build(listOf(sample)).rows.single()

    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, o: Int) = u16(b, o) or (u16(b, o + 2) shl 16)
    private fun i64(b: ByteArray, o: Int) = (u32(b, o).toLong() and 0xFFFF_FFFFL) or (u32(b, o + 4).toLong() shl 32)
    private fun f32(b: ByteArray, o: Int) = Float.fromBits(u32(b, o))

    @Test
    fun cleanSampleGivesTheFullRow() {
        val row = only(sample())
        assertEquals(T0, row.timestampMs)
        assertEquals(1L, row.rowId)
        assertEquals(dayVector, row.features)
        assertEquals(0.5, row.label)
        assertEquals(0.75, row.baseline)
        assertEquals(CorpusPresence.LABEL or CorpusPresence.BASELINE or CorpusPresence.REQUIRED_FEATURES, row.presence)
        assertEquals(7, row.regimeId)
        assertEquals(0, row.markers)
        assertEquals(1, row.baselineFormulaVersion)
        assertEquals(CorpusProvenance.NATIVE, row.provenance)
    }

    @Test
    fun negativeLabelIsKept() {
        // (128 - 150) / 44 = -0.5 U: the host predicted too high. Never bounded to 0.
        assertEquals(-0.5, only(sample(outcomeBg30Mgdl = 128.0)).label)
    }

    @Test
    fun outlierLabelIsLeftToTheRustTraining() {
        // (282 - 150) / 44 = 3.0 U, above the 1 U outlier limit: Rust leaves it out and counts it.
        assertEquals(3.0, only(sample(outcomeBg30Mgdl = 282.0)).label)
    }

    @Test
    fun labelDoesNotDependOnTheBaseline() {
        assertEquals(only(sample(baselineSmbU = 0.0)).label, only(sample(baselineSmbU = 1.5)).label)
    }

    @Test
    fun baselineOfZeroIsARealBaseline() {
        // Spec 6 A5: no SMB wanted is still a complete row (cap 0).
        val row = only(sample(baselineSmbU = 0.0))
        assertEquals(0.0, row.baseline)
        assertTrue(row.presence and CorpusPresence.BASELINE != 0)
    }

    @Test
    fun everyExclusionReasonIsCountedOncePerSample() {
        val samples = listOf(
            sample(rowId = 1),
            sample(rowId = 2, hostId = "AIMI"),
            sample(rowId = 3, hostId = null),
            sample(rowId = 4, featureSchemaVersion = 2),
            sample(rowId = 5, valueHead = true),
            sample(rowId = 6, baselineSmbU = null),
            sample(rowId = 7, baselineSmbU = Double.NaN),
            sample(rowId = 8, outcomeBg30Mgdl = null),
            sample(rowId = 9, predBg30Mgdl = null),
            sample(rowId = 10, predBg30Mgdl = Double.POSITIVE_INFINITY),
            sample(rowId = 11, tick = dayTick.copy(sensUsedMgdlPerU = null)),
            sample(rowId = 12, tick = dayTick.copy(sensUsedMgdlPerU = 0.0)),
            sample(rowId = 13, tick = dayTick.copy(sensUsedMgdlPerU = -44.0)),
            // A tiny ISF makes the label overflow.
            sample(rowId = 14, tick = dayTick.copy(sensUsedMgdlPerU = Double.MIN_VALUE)),
            sample(rowId = 15, exclusionFlags = ExclusionFlags.F1_CGM_GAP),
            sample(rowId = 16, exclusionFlags = ExclusionFlags.F4_OPEN_LOOP_OR_SUSPENDED),
            sample(rowId = 17, exclusionFlags = ExclusionFlags.F5_TDD),
            sample(rowId = 18, exclusionFlags = ExclusionFlags.F8_BG_RANGE),
            sample(rowId = 19, exclusionFlags = ExclusionFlags.F9_LABEL_ABERRANT),
            sample(rowId = 20, exclusionFlags = ExclusionFlags.F10_SENSOR_WARMUP),
            sample(rowId = 21, exclusionFlags = ExclusionFlags.F11_LABEL_WINDOW_DISTURBED),
            // Two reasons: only the first one in the order of the enum is counted.
            sample(rowId = 22, predBg30Mgdl = null, exclusionFlags = ExclusionFlags.F1_CGM_GAP),
            sample(rowId = 23, exclusionFlags = ExclusionFlags.F1_CGM_GAP or ExclusionFlags.F11_LABEL_WINDOW_DISTURBED),
            // F2 comes with a missing outcome: counted as no outcome.
            sample(rowId = 24, outcomeBg30Mgdl = null, exclusionFlags = ExclusionFlags.F2_NO_OUTCOME),
        )
        val corpus = ResidualCorpusBuilder.build(samples)
        assertEquals(listOf(1L), corpus.rows.map { it.rowId })
        assertEquals(samples.size, corpus.rowsInTable)
        assertEquals(
            mapOf(
                ResidualCorpusExclusion.NOT_OPENAPS_SMB_HOST to 2,
                ResidualCorpusExclusion.NOT_FEATURE_SCHEMA_V1 to 1,
                ResidualCorpusExclusion.NOT_RESIDUAL_HEAD to 1,
                ResidualCorpusExclusion.NO_BASELINE to 2,
                ResidualCorpusExclusion.NO_OUTCOME_BG30 to 2,
                ResidualCorpusExclusion.NO_PREDICTION_BG30 to 3,
                ResidualCorpusExclusion.NO_ISF to 3,
                ResidualCorpusExclusion.LABEL_NOT_COMPUTABLE to 1,
                ResidualCorpusExclusion.CGM_GAP to 2,
                ResidualCorpusExclusion.OPEN_LOOP_OR_SUSPENDED to 1,
                ResidualCorpusExclusion.TDD_NOT_RELIABLE to 1,
                ResidualCorpusExclusion.BG_OUT_OF_RANGE to 1,
                ResidualCorpusExclusion.LABEL_ABERRANT to 1,
                ResidualCorpusExclusion.SENSOR_WARMUP to 1,
                ResidualCorpusExclusion.LABEL_WINDOW_DISTURBED to 1,
            ),
            corpus.excluded,
        )
        // Every reason of the enum is reached by this test.
        assertEquals(ResidualCorpusExclusion.entries.toSet(), corpus.excluded.keys)
        assertEquals(samples.size - 1, corpus.excludedTotal)
    }

    @Test
    fun hostIsCheckedBeforeSchemaAndHead() {
        val corpus = ResidualCorpusBuilder.build(
            listOf(
                sample(rowId = 1, hostId = "AIMI", featureSchemaVersion = 2, valueHead = true),
                sample(rowId = 2, featureSchemaVersion = 2, valueHead = true),
                sample(rowId = 3, valueHead = true, baselineSmbU = null),
            ),
        )
        assertEquals(
            mapOf(
                ResidualCorpusExclusion.NOT_OPENAPS_SMB_HOST to 1,
                ResidualCorpusExclusion.NOT_FEATURE_SCHEMA_V1 to 1,
                ResidualCorpusExclusion.NOT_RESIDUAL_HEAD to 1,
            ),
            corpus.excluded,
        )
    }

    @Test
    fun hostIdIsCaseSensitive() {
        val corpus = ResidualCorpusBuilder.build(listOf(sample(hostId = "openaps_smb")))
        assertEquals(mapOf(ResidualCorpusExclusion.NOT_OPENAPS_SMB_HOST to 1), corpus.excluded)
    }

    @Test
    fun rowsInTableCanBeGivenByTheCaller() {
        assertEquals(40, ResidualCorpusBuilder.build(listOf(sample()), rowsInTable = 40).rowsInTable)
    }

    @Test
    fun rowsAreSortedByTimeThenRowId() {
        val corpus = ResidualCorpusBuilder.build(
            listOf(
                sample(rowId = 3, timestampMs = 2_000),
                sample(rowId = 2, timestampMs = 1_000),
                sample(rowId = 1, timestampMs = 2_000),
            ),
        )
        assertEquals(listOf(2L, 1L, 3L), corpus.rows.map { it.rowId })
    }

    @Test
    fun rebuiltFromDatabaseIsKeptForTheRustProvenanceCap() {
        assertEquals(CorpusProvenance.RECONSTRUCTED_BDD, only(sample(provenance = CorpusProvenance.RECONSTRUCTED_BDD)).provenance)
    }

    @Test
    fun rebuiltFromTreatmentsIsLeftToTheRustPipeline() {
        // Rust leaves it out and counts it (rows_reconstructed_treatments_excluded). Such a row has no
        // baseline in practice, so it is normally already out here as NO_BASELINE.
        assertEquals(
            CorpusProvenance.RECONSTRUCTED_TREATMENTS,
            only(sample(provenance = CorpusProvenance.RECONSTRUCTED_TREATMENTS)).provenance,
        )
        val noBaseline = ResidualCorpusBuilder.build(listOf(sample(provenance = CorpusProvenance.RECONSTRUCTED_TREATMENTS, baselineSmbU = null)))
        assertEquals(mapOf(ResidualCorpusExclusion.NO_BASELINE to 1), noBaseline.excluded)
    }

    @Test
    fun outOfDomainValueIsKeptRawForTheRustCleaning() {
        val row = only(sample(tick = dayTick.copy(cobG = 520.0)))
        assertEquals(520.0, row.features[5])
        assertTrue(row.presence and CorpusPresence.REQUIRED_FEATURES != 0)
    }

    @Test
    fun missingRequiredFeatureClearsTheRequiredBitAndWritesNeutral() {
        val row = only(sample(tick = dayTick.copy(iobU = null)))
        assertEquals(0.0, row.features[4])
        assertEquals(CorpusPresence.LABEL or CorpusPresence.BASELINE, row.presence)
    }

    @Test
    fun missingOptionalFeatureKeepsTheRequiredBit() {
        val row = only(sample(tick = dayTick.copy(sensitivityRatio = null, lastCarbAgeMin = null)))
        assertEquals(1.0, row.features[8])
        assertEquals(360.0, row.features[15])
        assertTrue(row.presence and CorpusPresence.REQUIRED_FEATURES != 0)
    }

    @Test
    fun smbShadowBecomesTheShadowMarker() {
        assertEquals(CorpusMarker.SHADOW, only(sample(exclusionFlags = ExclusionFlags.F6_SMB_SHADOW)).markers)
    }

    @Test
    fun originsWithoutModelAreNotMlInfluenced() {
        val notInfluenced = listOf(
            SampleDecisionOrigin.HISTORICAL_LOOP, SampleDecisionOrigin.BASELINE,
            SampleDecisionOrigin.SHADOW_BASELINE, SampleDecisionOrigin.MANUAL,
        )
        for (origin in notInfluenced) {
            // Even with a stored adjustment: only an ML row used it.
            val s = sample(decisionOrigin = origin, appliedAdjustmentU = 0.05)
            assertFalse(ResidualCorpusBuilder.isMlInfluenced(s), origin.name)
            assertEquals(0, only(s).markers, origin.name)
        }
    }

    @Test
    fun mlRowWithASmallAdjustmentIsNotInfluenced() {
        for (a in listOf(0.0, 0.005, -0.005, 0.003)) {
            val s = sample(decisionOrigin = SampleDecisionOrigin.ML, appliedAdjustmentU = a)
            assertFalse(ResidualCorpusBuilder.isMlInfluenced(s), "a = $a")
            assertEquals(0, only(s).markers, "a = $a")
        }
    }

    @Test
    fun mlRowWithAnAdjustmentAboveTheLimitIsInfluenced() {
        for (a in listOf(0.0051, -0.0051, 0.05, -0.05)) {
            val s = sample(decisionOrigin = SampleDecisionOrigin.ML, appliedAdjustmentU = a)
            assertTrue(ResidualCorpusBuilder.isMlInfluenced(s), "a = $a")
            assertEquals(CorpusMarker.ML_INFLUENCED, only(s).markers, "a = $a")
        }
    }

    @Test
    fun mlRowWithUnknownAdjustmentIsInfluenced() {
        for (a in listOf(null, Double.NaN, Double.POSITIVE_INFINITY)) {
            val s = sample(decisionOrigin = SampleDecisionOrigin.ML, appliedAdjustmentU = a)
            assertTrue(ResidualCorpusBuilder.isMlInfluenced(s), "a = $a")
            assertEquals(CorpusMarker.ML_INFLUENCED, only(s).markers, "a = $a")
        }
    }

    @Test
    fun unknownOriginIsInfluenced() {
        val s = sample(decisionOrigin = SampleDecisionOrigin.UNKNOWN, appliedAdjustmentU = 0.0)
        assertTrue(ResidualCorpusBuilder.isMlInfluenced(s))
        assertEquals(CorpusMarker.ML_INFLUENCED, only(s).markers)
    }

    @Test
    fun shadowAndMlInfluencedMarkersAddUp() {
        val s = sample(exclusionFlags = ExclusionFlags.F6_SMB_SHADOW, decisionOrigin = SampleDecisionOrigin.ML, appliedAdjustmentU = 0.04)
        assertEquals(CorpusMarker.SHADOW or CorpusMarker.ML_INFLUENCED, only(s).markers)
    }

    @Test
    fun trainingRowIsTheSameVectorAsTheCall() {
        val call = SmbFeatureVector.prepare(dayTick)
        assertIs<SmbInput.UseModel>(call)
        assertEquals(call.features, only(sample()).features)
        assertEquals(SmbFeatureSchemaV1.FEATURE_COUNT, call.features.size)
    }

    @Test
    fun encodedHeaderSaysSmbSchemaAndResidualHead() {
        val corpus = ResidualCorpusBuilder.build(
            listOf(
                sample(rowId = 11, timestampMs = T0 + 300_000, outcomeBg30Mgdl = 128.0, regimeId = 9),
                sample(
                    rowId = 10, provenance = CorpusProvenance.RECONSTRUCTED_BDD, baselineSmbU = 0.0, baselineFormulaVersion = 1,
                    exclusionFlags = ExclusionFlags.F6_SMB_SHADOW,
                ),
                sample(rowId = 12, valueHead = true),
            ),
            rowsInTable = 30,
        )
        val b = corpus.encode(SMB)
        val rowLength = CorpusFormat.rowLength(SmbFeatureSchemaV1.FEATURE_COUNT)
        assertEquals(120, rowLength)
        // Header.
        assertEquals("AIMICRP1", b.copyOfRange(0, 8).decodeToString())
        assertEquals(CorpusFormat.FORMAT_VERSION, u16(b, 8))
        assertEquals(CorpusFormat.HEADER_LENGTH, u16(b, 10))
        assertEquals(CorpusFormat.FEATURE_SCHEMA_VERSION, u16(b, 12))
        assertEquals(CorpusSchema.SMB_CORE_V1.code, b[14].toInt())
        assertEquals(1, b[14].toInt())
        assertEquals(CorpusHeadMode.RESIDUAL.code, b[15].toInt())
        assertEquals(0, b[15].toInt())
        assertEquals(20, u16(b, 16))
        assertEquals(rowLength, u16(b, 18))
        assertEquals(2, u32(b, 20))
        assertEquals(SMB, b.copyOfRange(24, 24 + SMB.length).decodeToString())
        assertEquals(List(CorpusFormat.HOST_ID_LENGTH - SMB.length) { 0.toByte() }, b.copyOfRange(24 + SMB.length, 40).toList())
        assertEquals(30, u32(b, 40))
        assertEquals(CorpusFormat.HEADER_LENGTH + 2 * rowLength, b.size)
        // First row: the shadow row of T0, rebuilt from the database.
        val r0 = CorpusFormat.HEADER_LENGTH
        assertEquals(T0, i64(b, r0))
        assertEquals(10L, i64(b, r0 + 8))
        assertEquals(dayVector.map { it.toFloat() }, List(20) { f32(b, r0 + 16 + 4 * it) })
        assertEquals(0.5f, f32(b, r0 + 96))
        assertEquals(0.0f, f32(b, r0 + 100))
        assertEquals(CorpusPresence.LABEL or CorpusPresence.BASELINE or CorpusPresence.REQUIRED_FEATURES, u32(b, r0 + 104))
        assertEquals(7, u32(b, r0 + 108))
        assertEquals(CorpusMarker.SHADOW, u32(b, r0 + 112))
        assertEquals(1, u16(b, r0 + 116))
        assertEquals(CorpusProvenance.RECONSTRUCTED_BDD.code, b[r0 + 118].toInt())
        // Second row: a negative label.
        val r1 = r0 + rowLength
        assertEquals(T0 + 300_000, i64(b, r1))
        assertEquals(11L, i64(b, r1 + 8))
        assertEquals(-0.5f, f32(b, r1 + 96))
        assertEquals(0.75f, f32(b, r1 + 100))
        assertEquals(9, u32(b, r1 + 108))
        assertEquals(0, u32(b, r1 + 112))
        assertEquals(CorpusProvenance.NATIVE.code, b[r1 + 118].toInt())
    }
}
