// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.corpus.value.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.corpus.value.SamplePhase
import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusSample
import app.aaps.plugins.aimilearning.inference.AimiUamTickValues
import app.aaps.plugins.aimilearning.regime.RegimeEvent
import app.aaps.plugins.aimilearning.regime.RegimeSample
import app.aaps.plugins.aimilearning.regime.RegimeTimeline

/** A stored sample with the `id` column of its row: [MlSample] does not carry it. */
internal data class MlStoredSample(val rowId: Long, val sample: MlSample)

/**
 * The stored samples, as the VALUE corpus reads them (spec 7, lot L8), each with its regime id
 * (spec 2 step 2).
 *
 * No stored column holds the regime, so [RegimeTimeline] derives it from [regimeEvents] (profile,
 * pump and sensor events, read by [MlRegimeEventSource] over the same window) and from the host and
 * baseline version of the rows. There is no default and no constant on purpose: one id for every row
 * gives no regime change at all, and that silently turns off the regime filter and the washout of
 * `rust/aimi-ml/aimi-ml-train/src/pipeline.rs` step 2. Rows from before a profile, pump or sensor
 * change would then be trained on as if nothing had changed.
 *
 * Give every row of the window, of every host, not only the AIMI rows: a change of host is a regime
 * event only if the timeline sees the rows of the other host. [ValueCorpusSample] keeps the host, and
 * the VALUE corpus leaves the other hosts out after this.
 */
internal fun valueCorpusSamples(stored: List<MlStoredSample>, regimeEvents: List<RegimeEvent>): List<ValueCorpusSample> {
    val regimes = RegimeTimeline.assign(
        samples = stored.map {
            RegimeSample(
                timestampMs = it.sample.timestamp,
                hostId = it.sample.hostId,
                baselineVersion = it.sample.baselineFormulaVersion,
                provenance = it.sample.provenance.toCorpusProvenance(),
            )
        },
        events = regimeEvents,
    )
    return stored.mapIndexed { index, row -> row.sample.toValueCorpusSample(row.rowId, regimes.regimeIds[index]) }
}

private fun MlSample.toValueCorpusSample(rowId: Long, regimeId: Int) = ValueCorpusSample(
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
