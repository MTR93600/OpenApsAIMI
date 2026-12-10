// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.corpus.value.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.corpus.value.SamplePhase
import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusSample
import app.aaps.plugins.aimilearning.inference.AimiUamTickValues
import app.aaps.plugins.aimilearning.regime.RegimeAssignment
import app.aaps.plugins.aimilearning.regime.RegimeEvent
import app.aaps.plugins.aimilearning.regime.RegimeSample
import app.aaps.plugins.aimilearning.regime.RegimeTimeline

/**
 * The regime id of each stored row of one host (spec 2 step 2), found by row id. Two primitive
 * arrays, sorted by row id: about 12 bytes per row, so the ids of a whole window stay in memory
 * while the samples themselves are read page by page.
 */
internal class HostRegimeIds(
    private val rowIds: LongArray,
    private val regimeIds: IntArray,
    private val incoherentRegimeIds: Set<Int> = emptySet(),
) {

    val size: Int get() = rowIds.size

    /** True when the training must leave out the rows of [regimeId] (spec 7 D7-17, [RegimeAssignment.incoherentRegimeIds]). */
    fun isIncoherent(regimeId: Int): Boolean = regimeId in incoherentRegimeIds

    /** The regime of [rowId], or null when the row was not in the timeline (written after it was read). */
    fun regimeOf(rowId: Long): Int? {
        // Written by hand: LongArray.binarySearch of the standard library is JVM only.
        var low = 0
        var high = rowIds.size - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val value = rowIds[middle]
            when {
                value < rowId -> low = middle + 1
                value > rowId -> high = middle - 1
                else -> return regimeIds[middle]
            }
        }
        return null
    }
}

/**
 * The regime id of each row of [hostId] (spec 2 step 2).
 *
 * No stored column holds the regime, so [RegimeTimeline] derives it from [regimeEvents] (permanent
 * profiles, read by [MlRegimeEventSource] over the same window) and from the host and baseline
 * version of the rows (D7-16 in spec 7). There is no default and no constant on purpose: one id for
 * every row gives no regime change at all, and that silently turns off the regime filter and the
 * washout of `rust/aimi-ml/aimi-ml-train/src/pipeline.rs` step 2. Rows from before a profile change
 * would then be trained on as if nothing had changed.
 *
 * Give the rows of every host in [rows], not only those of [hostId]: a change of host is a regime
 * event only if the timeline sees the rows of the other host. Only the ids of the rows of [hostId]
 * are kept.
 */
internal fun hostRegimeIds(rows: List<MlSampleRegimeRow>, regimeEvents: List<RegimeEvent>, hostId: String): HostRegimeIds {
    val assignment = RegimeTimeline.assign(
        samples = rows.map {
            RegimeSample(
                timestampMs = it.timestamp,
                hostId = it.hostId,
                baselineVersion = it.baselineFormulaVersion,
                provenance = it.provenance.toCorpusProvenance(),
            )
        },
        events = regimeEvents,
    )
    val hostIndexes = rows.indices.filter { rows[it].hostId == hostId }.sortedBy { rows[it].rowId }
    return HostRegimeIds(
        rowIds = LongArray(hostIndexes.size) { rows[hostIndexes[it]].rowId },
        regimeIds = IntArray(hostIndexes.size) { assignment.regimeIds[hostIndexes[it]] },
        incoherentRegimeIds = assignment.incoherentRegimeIds,
    )
}

/** The stored row as the VALUE corpus reads it (spec 7, lot L8), with its regime id ([hostRegimeIds]). */
internal fun MlSampleRow.toValueCorpusSample(regimeId: Int, regimeIncoherent: Boolean = false) = ValueCorpusSample(
    rowId = rowId,
    timestampMs = sample.timestamp,
    hostId = sample.hostId,
    featureSchemaVersion = sample.schemaVersion,
    valueHead = sample.headMode == MlHeadMode.VALUE,
    provenance = sample.provenance.toCorpusProvenance(),
    tick = sample.toAimiUamTickValues(),
    deliveredSmbU = sample.deliveredSmbU,
    outcomeBg30Mgdl = sample.outcomeBg30Mgdl,
    predBg30Mgdl = sample.predBg30Mgdl,
    maxSmbU = sample.maxSmbU,
    baselineSmbU = sample.baselineSmbU,
    baselineFormulaVersion = sample.baselineFormulaVersion,
    exclusionFlags = sample.exclusionFlags,
    decisionOrigin = sample.decisionOrigin.toSampleDecisionOrigin(),
    phase = sample.phase.toSamplePhase(),
    activeModelId = sample.activeModelId,
    regimeId = regimeId,
    regimeIncoherent = regimeIncoherent,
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
