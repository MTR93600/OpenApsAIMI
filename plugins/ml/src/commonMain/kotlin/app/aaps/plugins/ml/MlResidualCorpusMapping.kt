// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.plugins.aimilearning.corpus.residual.ResidualCorpusSample
import app.aaps.plugins.aimilearning.inference.SmbTickValues

/**
 * The stored row as the RESIDUAL corpus reads it (spec 6 sections 4.2 to 4.4), with its regime id
 * ([hostRegimeIds]).
 *
 * The adjustment `a(t)` that the host really used is `predictedActiveU`: the capture sets it, with
 * `activeModelId`, only on a tick where an ACTIVE model decided the dose (origin ML). `pluginValueU`
 * is the answer of any model, also a SHADOW one, so it is not the applied adjustment.
 */
internal fun MlSampleRow.toResidualCorpusSample(regimeId: Int, regimeIncoherent: Boolean = false) = ResidualCorpusSample(
    rowId = rowId,
    timestampMs = sample.timestamp,
    hostId = sample.hostId,
    featureSchemaVersion = sample.schemaVersion,
    valueHead = sample.headMode == MlHeadMode.VALUE,
    provenance = sample.provenance.toCorpusProvenance(),
    tick = sample.toSmbTickValues(),
    outcomeBg30Mgdl = sample.outcomeBg30Mgdl,
    predBg30Mgdl = sample.predBg30Mgdl,
    baselineSmbU = sample.baselineSmbU,
    baselineFormulaVersion = sample.baselineFormulaVersion,
    exclusionFlags = sample.exclusionFlags,
    decisionOrigin = sample.decisionOrigin.toSampleDecisionOrigin(),
    appliedAdjustmentU = sample.predictedActiveU,
    regimeId = regimeId,
    regimeIncoherent = regimeIncoherent,
)

/**
 * The 20 feature values of a stored sample (`aimi-smb-core-v1`), with the same meaning as at the
 * call. Every value has its own column in the table: the host sends features 1 to 9 and 17 to 20,
 * the capture computes 14 and 15 from the tick time, and the writer adds the TDD (10 to 13) and the
 * last carb age (16) from the treatments (`MlSample.enrichedWith`). A null stays null: the feature
 * vector turns it into a missing feature, never into 0.
 */
internal fun MlSample.toSmbTickValues() = SmbTickValues(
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
)
