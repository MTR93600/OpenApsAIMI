// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.bootstrap

import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.enrich.RegimeFlags
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.progress.ContextCoverage
import app.aaps.plugins.aimilearning.progress.CoverageLevel

/** The filters that exclude a row, with their bit (spec 1 section 4, spec 6 section 4.4). */
enum class ExclusionFilter(val bit: Int) {
    F1_CGM_GAP(ExclusionFlags.F1_CGM_GAP),
    F2_NO_OUTCOME(ExclusionFlags.F2_NO_OUTCOME),
    F4_OPEN_LOOP_OR_SUSPENDED(ExclusionFlags.F4_OPEN_LOOP_OR_SUSPENDED),
    F5_TDD(ExclusionFlags.F5_TDD),
    F6_SMB_SHADOW(ExclusionFlags.F6_SMB_SHADOW),
    F8_BG_RANGE(ExclusionFlags.F8_BG_RANGE),
    F9_LABEL_ABERRANT(ExclusionFlags.F9_LABEL_ABERRANT),
    F10_SENSOR_WARMUP(ExclusionFlags.F10_SENSOR_WARMUP),
    F11_LABEL_WINDOW_DISTURBED(ExclusionFlags.F11_LABEL_WINDOW_DISTURBED),
}

/** Coverage of one context by the rows of the import (spec 1 section 6.3). */
data class ContextCoverageRow(
    val context: SampleContext,
    val rows: Int,
    val corpusRows: Int,
    val corpusLabelNonZero: Int,
    val level: CoverageLevel,
)

/** The import report of one host (spec 1 section 6.1). All counts are rows, never percentages. */
data class HostImportReport(
    val hostId: String,
    val history: HostHistory,
    val runsRead: Int,
    val duplicateRunsDropped: Int,
    val rowsRejectedNoResultJson: Int,
    val rowsRejectedNoBg: Int,
    /** Runs whose exact host baseline cannot be rebuilt ([RejectReason.NO_EXACT_HOST_BASELINE]). Always 0 for AIMI. */
    val rowsRejectedNoHostBaseline: Int,
    val rowsBuilt: Int,
    val rowsInserted: Int,
    val rowsAlreadyPresent: Int,
    val rowsLabelAbsent: Int,
    val rowsBaselineUndefined: Int,
    val rowsIobMissing: Int,
    val rowsCobMissing: Int,
    val rowsDeltasRecalculated: Int,
    /** Rows without a +30 min prediction (spec 6 H6-1: to measure at the first import, mostly AIMI). */
    val rowsWithoutPredBg30: Int,
    val excludedByFilter: Map<ExclusionFilter, Int>,
    val excludedAnyFilter: Int,
    val markedF7IobSaturation: Int,
    val markedF7SmbSaturation: Int,
    val residualCorpusRows: Int,
    val labelZeroCount: Int,
    val labelNonZeroCount: Int,
    val labelAbsentCount: Int,
    val coverage: List<ContextCoverageRow>,
) {

    /** Spec 1 section 6.1: the import still happens, SPEC 4 decides. */
    val insufficientDepth: Boolean get() = history.depthDays < BootstrapPlan.ENOUGH_DEPTH_DAYS
}

/** Counts of one host, added row by row during the import. Pure and not thread safe. */
class HostTally(private val hostId: String) {

    var runsRead = 0
    var duplicateRunsDropped = 0
    var rowsRejectedNoResultJson = 0
    var rowsRejectedNoBg = 0
    var rowsRejectedNoHostBaseline = 0
    var rowsInserted = 0
    var rowsAlreadyPresent = 0
    private var rowsBuilt = 0
    private var rowsLabelAbsent = 0
    private var rowsBaselineUndefined = 0
    private var rowsIobMissing = 0
    private var rowsCobMissing = 0
    private var rowsDeltasRecalculated = 0
    private var rowsWithoutPredBg30 = 0
    private val excluded = mutableMapOf<ExclusionFilter, Int>()
    private var excludedAny = 0
    private var markedIob = 0
    private var markedSmb = 0
    private var corpus = 0
    private var labelZero = 0
    private var labelNonZero = 0
    private var labelAbsent = 0
    private val contexts = mutableMapOf<SampleContext, IntArray>()

    fun reject(reason: RejectReason) {
        when (reason) {
            RejectReason.NO_RESULT_JSON         -> rowsRejectedNoResultJson++
            RejectReason.NO_BG                  -> rowsRejectedNoBg++
            RejectReason.NO_EXACT_HOST_BASELINE -> rowsRejectedNoHostBaseline++
        }
    }

    /**
     * One built row. [labelSmbU] is the label after F9, [context], [exclusionFlags], [regimeFlags] and
     * [inCorpus] come from `NativeSampleEnricher`.
     */
    fun add(tick: RebuiltTick, labelSmbU: Double?, context: SampleContext?, exclusionFlags: Int, regimeFlags: Int, inCorpus: Boolean) {
        rowsBuilt++
        if (!tick.labelPresent) rowsLabelAbsent++
        if (tick.baselineSmbU == null) rowsBaselineUndefined++
        if (tick.iobU == null) rowsIobMissing++
        if (tick.cobG == null) rowsCobMissing++
        if (tick.deltasRecalculated) rowsDeltasRecalculated++
        if (tick.predBg30Mgdl == null) rowsWithoutPredBg30++
        for (filter in ExclusionFilter.entries) if (exclusionFlags and filter.bit != 0) excluded[filter] = (excluded[filter] ?: 0) + 1
        if (exclusionFlags != 0) excludedAny++
        if (regimeFlags and RegimeFlags.IOB_SATURATION_SUSPECTED != 0) markedIob++
        if (regimeFlags and RegimeFlags.SMB_SATURATION_SUSPECTED != 0) markedSmb++
        if (inCorpus) corpus++
        when {
            labelSmbU == null -> labelAbsent++
            labelSmbU > 0.0   -> labelNonZero++
            else              -> labelZero++
        }
        if (context != null) {
            val c = contexts.getOrPut(context) { IntArray(3) }
            c[0]++
            if (inCorpus) c[1]++
            if (inCorpus && labelSmbU != null && labelSmbU > 0.0) c[2]++
        }
    }

    fun report(history: HostHistory) = HostImportReport(
        hostId = hostId,
        history = history,
        runsRead = runsRead,
        duplicateRunsDropped = duplicateRunsDropped,
        rowsRejectedNoResultJson = rowsRejectedNoResultJson,
        rowsRejectedNoBg = rowsRejectedNoBg,
        rowsRejectedNoHostBaseline = rowsRejectedNoHostBaseline,
        rowsBuilt = rowsBuilt,
        rowsInserted = rowsInserted,
        rowsAlreadyPresent = rowsAlreadyPresent,
        rowsLabelAbsent = rowsLabelAbsent,
        rowsBaselineUndefined = rowsBaselineUndefined,
        rowsIobMissing = rowsIobMissing,
        rowsCobMissing = rowsCobMissing,
        rowsDeltasRecalculated = rowsDeltasRecalculated,
        rowsWithoutPredBg30 = rowsWithoutPredBg30,
        excludedByFilter = ExclusionFilter.entries.associateWith { excluded[it] ?: 0 },
        excludedAnyFilter = excludedAny,
        markedF7IobSaturation = markedIob,
        markedF7SmbSaturation = markedSmb,
        residualCorpusRows = corpus,
        labelZeroCount = labelZero,
        labelNonZeroCount = labelNonZero,
        labelAbsentCount = labelAbsent,
        // Every context, also those with no row: an absent context must be shown as absent.
        coverage = SampleContext.entries.map { context ->
            val c = contexts[context] ?: IntArray(3)
            ContextCoverageRow(context, c[0], c[1], c[2], ContextCoverage.level(context, c[1], c[2]))
        },
    )
}
