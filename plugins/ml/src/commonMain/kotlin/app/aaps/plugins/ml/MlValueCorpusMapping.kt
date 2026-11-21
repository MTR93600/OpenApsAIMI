// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.corpus.value.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.corpus.value.SamplePhase
import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusSample
import app.aaps.plugins.aimilearning.inference.AimiUamTickValues

/**
 * The values of a stored sample that the VALUE corpus reads (spec 7, lot L8).
 *
 * [rowId] is the `id` column of the table: [MlSample] does not carry it, so the reader of the
 * table must give it.
 *
 * [regimeId] is the regime of the row (spec 2 step 2). No stored column holds it, so it has no
 * default value on purpose: the caller must derive it from the profile, insulin, pump and sensor
 * events of the treatment history, so that the id changes at each regime event. A constant (the
 * same id for every row) gives no regime change at all, and that silently turns off the regime
 * filter and the washout of `rust/aimi-ml/aimi-ml-train/src/pipeline.rs` step 2: rows from before
 * a profile, insulin, pump or sensor change would then be trained on as if nothing had changed.
 */
internal fun MlSample.toValueCorpusSample(rowId: Long, regimeId: Int) = ValueCorpusSample(
    rowId = rowId,
    timestampMs = timestamp,
    hostId = hostId,
    featureSchemaVersion = schemaVersion,
    valueHead = headMode == MlHeadMode.VALUE,
    provenance = provenance.toCorpusProvenance(),
    tick = toAimiUamTickValues(),
    deliveredSmbU = deliveredSmbU,
    outcomeBg30Mgdl = outcomeBg30Mgdl,
    predBg30Mgdl = predBg30Mgdl,
    maxSmbU = maxSmbU,
    baselineSmbU = baselineSmbU,
    baselineFormulaVersion = baselineFormulaVersion,
    exclusionFlags = exclusionFlags,
    decisionOrigin = decisionOrigin.toSampleDecisionOrigin(),
    phase = phase.toSamplePhase(),
    activeModelId = activeModelId,
    regimeId = regimeId,
)

/** The 28 feature values of a stored sample, with the same meaning as at the call. */
internal fun MlSample.toAimiUamTickValues() = AimiUamTickValues(
    bgMgdl = bgMgdl,
    deltaMgdl5m = deltaMgdl5m,
    shortAvgDeltaMgdl5m = shortAvgDeltaMgdl5m,
    longAvgDeltaMgdl5m = longAvgDeltaMgdl5m,
    iobU = iobU,
    cobG = cobG,
    targetBgMgdl = targetBgMgdl,
    sensUsedMgdlPerU = sensUsedMgdlPerU,
    sensitivityRatio = sensitivityRatio,
    tdd7dPerHour = tdd7dPerHour,
    tdd2dPerHour = tdd2dPerHour,
    tddDailyPerHour = tddDailyPerHour,
    tdd24hPerHour = tdd24hPerHour,
    hourOfDay = hourOfDay,
    isWeekend = isWeekend == 1,
    lastCarbAgeMin = lastCarbAgeMin,
    profileIsfMgdlPerU = profileIsfMgdlPerU,
    profileIcGPerU = profileIcGPerU,
    profileBasalUPerH = profileBasalUPerH,
    insulinEndHours = insulinEndHours,
    steps5m = steps5m,
    steps10m = steps10m,
    steps15m = steps15m,
    steps30m = steps30m,
    steps60m = steps60m,
    steps180m = steps180m,
    stepsAvailable = stepsAvailable == 1,
    mealSignalAgeMin = mealSignalAgeMin,
)

internal fun MlSample.Provenance.toCorpusProvenance(): CorpusProvenance = when (this) {
    MlSample.Provenance.NATIVE                   -> CorpusProvenance.NATIVE
    MlSample.Provenance.RECONSTRUCTED_BDD        -> CorpusProvenance.RECONSTRUCTED_BDD
    MlSample.Provenance.RECONSTRUCTED_TREATMENTS -> CorpusProvenance.RECONSTRUCTED_TREATMENTS
}

internal fun MlSample.DecisionOrigin.toSampleDecisionOrigin(): SampleDecisionOrigin = when (this) {
    MlSample.DecisionOrigin.HISTORICAL_LOOP -> SampleDecisionOrigin.HISTORICAL_LOOP
    MlSample.DecisionOrigin.BASELINE        -> SampleDecisionOrigin.BASELINE
    MlSample.DecisionOrigin.ML              -> SampleDecisionOrigin.ML
    MlSample.DecisionOrigin.SHADOW_BASELINE -> SampleDecisionOrigin.SHADOW_BASELINE
    MlSample.DecisionOrigin.MANUAL          -> SampleDecisionOrigin.MANUAL
    MlSample.DecisionOrigin.UNKNOWN         -> SampleDecisionOrigin.UNKNOWN
}

internal fun MlSample.Phase.toSamplePhase(): SamplePhase = when (this) {
    MlSample.Phase.BASELINE -> SamplePhase.BASELINE
    MlSample.Phase.SHADOW   -> SamplePhase.SHADOW
    MlSample.Phase.ACTIVE   -> SamplePhase.ACTIVE
}
