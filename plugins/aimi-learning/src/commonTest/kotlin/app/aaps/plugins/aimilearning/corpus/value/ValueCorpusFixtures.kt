// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.corpus.value

import app.aaps.plugins.aimilearning.corpus.CorpusMarker
import app.aaps.plugins.aimilearning.corpus.CorpusPresence
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.corpus.CorpusRow
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.inference.AimiUamTickValues

/**
 * SYNTHETIC samples and rows of the VALUE corpus. No value comes from a person. The three golden
 * rows are the same as `golden_corpus()` in `rust/aimi-ml/aimi-ml-train/tests/corpus_golden.rs`:
 * change both or neither.
 */
object ValueCorpusFixtures {

    private const val T0 = 1_700_000_000_000L

    /** A day tick: every value inside its domain, steps available. */
    val dayTick = AimiUamTickValues(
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
        steps5m = 120,
        steps10m = 260,
        steps15m = 410,
        steps30m = 800,
        steps60m = 1500,
        steps180m = 3900,
        stepsAvailable = true,
        mealSignalAgeMin = 45,
    )

    /** A night tick: six measured zeros with a step source, no meal signal, no recent carbs. */
    val nightTick = AimiUamTickValues(
        bgMgdl = 95.0,
        deltaMgdl5m = -1.0,
        shortAvgDeltaMgdl5m = -0.5,
        longAvgDeltaMgdl5m = -0.25,
        iobU = 0.5,
        cobG = 0.0,
        targetBgMgdl = 100.0,
        sensUsedMgdlPerU = 50.0,
        sensitivityRatio = null,
        tdd7dPerHour = 1.5,
        tdd2dPerHour = 1.5,
        tddDailyPerHour = 1.5,
        tdd24hPerHour = 1.5,
        hourOfDay = 3,
        isWeekend = true,
        lastCarbAgeMin = null,
        profileIsfMgdlPerU = 50.0,
        profileIcGPerU = 10.0,
        profileBasalUPerH = 0.75,
        insulinEndHours = 5.0,
        steps5m = 0,
        steps10m = 0,
        steps15m = 0,
        steps30m = 0,
        steps60m = 0,
        steps180m = 0,
        stepsAvailable = true,
        mealSignalAgeMin = 200,
    )

    /** Partial steps (15 min window unknown), IOB unknown, COB outside its domain, meal signal unknown. */
    val partialTick = AimiUamTickValues(
        bgMgdl = 210.0,
        deltaMgdl5m = 6.0,
        shortAvgDeltaMgdl5m = 5.0,
        longAvgDeltaMgdl5m = 4.0,
        iobU = null,
        cobG = 520.0,
        targetBgMgdl = 110.0,
        sensUsedMgdlPerU = 40.0,
        sensitivityRatio = 0.875,
        tdd7dPerHour = 2.0,
        tdd2dPerHour = 2.0,
        tddDailyPerHour = 2.0,
        tdd24hPerHour = 2.0,
        hourOfDay = 18,
        isWeekend = false,
        lastCarbAgeMin = 30,
        profileIsfMgdlPerU = 40.0,
        profileIcGPerU = 8.0,
        profileBasalUPerH = 1.25,
        insulinEndHours = 4.5,
        steps5m = 100,
        steps10m = 200,
        steps15m = null,
        steps30m = 400,
        steps60m = 800,
        steps180m = 2000,
        stepsAvailable = true,
        mealSignalAgeMin = null,
    )

    /** A VALUE sample that enters the corpus with label 0.5 + (172 - 150) / 44 = 1.0 U. */
    fun sample(
        rowId: Long = 1L,
        timestampMs: Long = T0,
        hostId: String? = "AIMI",
        featureSchemaVersion: Int = 1,
        valueHead: Boolean = true,
        provenance: CorpusProvenance = CorpusProvenance.NATIVE,
        tick: AimiUamTickValues = dayTick,
        deliveredSmbU: Double? = 0.5,
        outcomeBg30Mgdl: Double? = 172.0,
        predBg30Mgdl: Double? = 150.0,
        maxSmbU: Double? = 2.0,
        baselineSmbU: Double? = 0.75,
        baselineFormulaVersion: Int = 1,
        exclusionFlags: Int = 0,
        decisionOrigin: SampleDecisionOrigin = SampleDecisionOrigin.BASELINE,
        phase: SamplePhase = SamplePhase.BASELINE,
        activeModelId: String? = null,
        regimeId: Int = 7,
    ) = ValueCorpusSample(
        rowId = rowId,
        timestampMs = timestampMs,
        hostId = hostId,
        featureSchemaVersion = featureSchemaVersion,
        valueHead = valueHead,
        provenance = provenance,
        tick = tick,
        deliveredSmbU = deliveredSmbU,
        outcomeBg30Mgdl = outcomeBg30Mgdl,
        predBg30Mgdl = predBg30Mgdl,
        maxSmbU = maxSmbU,
        baselineSmbU = baselineSmbU,
        baselineFormulaVersion = baselineFormulaVersion,
        exclusionFlags = exclusionFlags,
        decisionOrigin = decisionOrigin,
        phase = phase,
        activeModelId = activeModelId,
        regimeId = regimeId,
    )

    /** Three samples that enter the corpus and two that do not (RESIDUAL row, no prediction). */
    val goldenSamples: List<ValueCorpusSample> = listOf(
        sample(rowId = 101, timestampMs = T0),
        // 0 + (250 - 100) / 50 = 3.0 U, bounded to maxSMB 1.25 U.
        sample(
            rowId = 102, timestampMs = T0 + 300_000, provenance = CorpusProvenance.RECONSTRUCTED_BDD, tick = nightTick,
            deliveredSmbU = 0.0, outcomeBg30Mgdl = 250.0, predBg30Mgdl = 100.0, maxSmbU = 1.25, baselineSmbU = null,
            exclusionFlags = ExclusionFlags.F6_SMB_SHADOW,
        ),
        sample(rowId = 104, timestampMs = T0 + 900_000, valueHead = false),
        // 0.25 + (150 - 200) / 40 = -1.0 U, bounded to 0. Decided by the model: ML influenced.
        sample(
            rowId = 103, timestampMs = T0 + 600_000, tick = partialTick,
            deliveredSmbU = 0.25, outcomeBg30Mgdl = 150.0, predBg30Mgdl = 200.0, maxSmbU = 1.0, baselineSmbU = 0.5,
            decisionOrigin = SampleDecisionOrigin.ML, regimeId = 8,
        ),
        sample(rowId = 105, timestampMs = T0 + 1_200_000, predBg30Mgdl = null),
    )

    /** The rows of [goldenSamples], in corpus order. */
    val goldenRows: List<CorpusRow> = listOf(
        CorpusRow(
            timestampMs = T0,
            rowId = 101,
            features = listOf(
                150.0, 3.0, 2.5, 1.5, 2.2, 15.0, 105.0, 44.0, 1.1, 1.8,
                1.9, 2.0, 2.1, 14.0, 0.0, 90.0, 48.0, 9.0, 0.9, 6.0,
                120.0, 260.0, 410.0, 800.0, 1500.0, 3900.0, 1.0, 45.0,
            ),
            label = 1.0,
            baseline = 0.75,
            presence = CorpusPresence.LABEL or CorpusPresence.BASELINE or CorpusPresence.REQUIRED_FEATURES,
            regimeId = 7,
            markers = 0,
            baselineFormulaVersion = 1,
            provenance = CorpusProvenance.NATIVE,
        ),
        CorpusRow(
            timestampMs = T0 + 300_000,
            rowId = 102,
            features = listOf(
                95.0, -1.0, -0.5, -0.25, 0.5, 0.0, 100.0, 50.0, 1.0, 1.5,
                1.5, 1.5, 1.5, 3.0, 1.0, 360.0, 50.0, 10.0, 0.75, 5.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 120.0,
            ),
            label = 1.25,
            baseline = 0.0,
            presence = CorpusPresence.LABEL or CorpusPresence.REQUIRED_FEATURES,
            regimeId = 7,
            markers = CorpusMarker.SHADOW,
            baselineFormulaVersion = 1,
            provenance = CorpusProvenance.RECONSTRUCTED_BDD,
        ),
        CorpusRow(
            timestampMs = T0 + 600_000,
            rowId = 103,
            features = listOf(
                210.0, 6.0, 5.0, 4.0, 0.0, 520.0, 110.0, 40.0, 0.875, 2.0,
                2.0, 2.0, 2.0, 18.0, 0.0, 30.0, 40.0, 8.0, 1.25, 4.5,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 120.0,
            ),
            label = 0.0,
            baseline = 0.5,
            presence = CorpusPresence.LABEL or CorpusPresence.BASELINE,
            regimeId = 8,
            markers = CorpusMarker.ML_INFLUENCED,
            baselineFormulaVersion = 1,
            provenance = CorpusProvenance.NATIVE,
        ),
    )
}
