// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.enrich.SampleEnrichment
import app.aaps.plugins.aimilearning.enrich.SampleFacts

/** The values of a stored sample that the pure rules of aimi-learning read. */
internal fun MlSample.toFacts() = SampleFacts(
    timestampMs = timestamp,
    localHour = hourOfDay,
    bgMgdl = bgMgdl,
    deltaMgdl5m = deltaMgdl5m,
    shortAvgDeltaMgdl5m = shortAvgDeltaMgdl5m,
    longAvgDeltaMgdl5m = longAvgDeltaMgdl5m,
    iobU = iobU,
    cobG = cobG,
    maxIobU = maxIobU,
    smbIntervalMin = smbIntervalMin,
    baselineSmbU = baselineSmbU,
    adjustmentCapU = adjustmentCapU,
    labelSmbU = labelSmbU,
    outcomeBg30Mgdl = outcomeBg30Mgdl,
    predBg30Mgdl = predBg30Mgdl,
    sensUsedMgdlPerU = sensUsedMgdlPerU,
    fromTreatmentsOnly = provenance == MlSample.Provenance.RECONSTRUCTED_TREATMENTS,
    valueHead = headMode == MlHeadMode.VALUE,
)

/** The sample with the fields computed by the plugin (TDD, last carb age, context, flags, corpus). */
internal fun MlSample.enrichedWith(e: SampleEnrichment) = copy(
    tdd7dPerHour = e.tdd?.tdd7dPerHour,
    tdd2dPerHour = e.tdd?.tdd2dPerHour,
    tddDailyPerHour = e.tdd?.tddDailyPerHour,
    tdd24hPerHour = e.tdd?.tdd24hPerHour,
    lastCarbAgeMin = e.lastCarbAgeMin,
    contextCode = e.context?.toContextCode(),
    labelSmbU = e.labelSmbU,
    regimeFlags = e.regimeFlags,
    exclusionFlags = e.exclusionFlags,
    inResidualCorpus = if (e.inResidualCorpus) 1 else 0,
)

internal fun SampleContext.toContextCode(): MlSample.ContextCode = when (this) {
    SampleContext.POST_HYPO        -> MlSample.ContextCode.POST_HYPO
    SampleContext.MEAL_ANNOUNCED   -> MlSample.ContextCode.MEAL_ANNOUNCED
    SampleContext.HYPER_CORRECTION -> MlSample.ContextCode.HYPER_CORRECTION
    SampleContext.UNANNOUNCED_RISE -> MlSample.ContextCode.UNANNOUNCED_RISE
    SampleContext.NIGHT            -> MlSample.ContextCode.NIGHT
    SampleContext.OTHER            -> MlSample.ContextCode.OTHER
}
