// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plugins.aimilearning.bootstrap.BootstrapHosts
import app.aaps.plugins.aimilearning.bootstrap.BootstrapPlan
import app.aaps.plugins.aimilearning.bootstrap.BootstrapVersions
import app.aaps.plugins.aimilearning.bootstrap.BootstrapWindow
import app.aaps.plugins.aimilearning.bootstrap.HostHistory
import app.aaps.plugins.aimilearning.bootstrap.HostImportReport
import app.aaps.plugins.aimilearning.bootstrap.HostTally
import app.aaps.plugins.aimilearning.bootstrap.ReadResult
import app.aaps.plugins.aimilearning.bootstrap.RebuiltMlUse
import app.aaps.plugins.aimilearning.bootstrap.RebuiltPredCurve
import app.aaps.plugins.aimilearning.bootstrap.RebuiltTick
import app.aaps.plugins.aimilearning.bootstrap.RejectReason
import app.aaps.plugins.aimilearning.bootstrap.SmbRunReader
import app.aaps.plugins.aimilearning.bootstrap.StoredApsRun
import app.aaps.plugins.aimilearning.enrich.NativeSampleEnricher
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlin.concurrent.Volatile

/** How an import ended. */
enum class BootstrapStatus {

    /** Every batch of the window was read and written. */
    COMPLETED,

    /** [MlBootstrapRunner.cancel] was called. The batches written before stay; no batch is half written. */
    CANCELLED,

    /** A read or a write failed. The batches written before stay; the failed batch wrote nothing. */
    FAILED,

    /** Another import was running. Nothing was done. */
    ALREADY_RUNNING,

    /** No OpenAPS SMB run in the database: nothing to import (start from zero). */
    NOTHING_TO_IMPORT,
}

/** Progress of a running import, for a progress bar: one-day batches done / batches planned. */
data class BootstrapProgress(val batchesDone: Int, val batchesPlanned: Int)

/**
 * The result of one import (spec 1 section 6.1, spec 5 section 2.3 screen 3).
 * [hosts] has one report, for OpenAPS SMB, also without history (its start situation is then
 * "start from zero"). [runsSkippedOtherAlgorithm] counts the runs of every other algorithm in the
 * window: AMA and AutoISF (R4), and AIMI, which is never imported.
 */
data class BootstrapReport(
    val status: BootstrapStatus,
    val windowStartMs: Long?,
    val windowEndMs: Long?,
    val batchesDone: Int,
    val batchesPlanned: Int,
    val runsSkippedOtherAlgorithm: Int,
    val hosts: List<HostImportReport>,
    val failure: String? = null,
)

/**
 * The bootstrap of lot L7 (spec 1 section 3, spec 6 section 4.5): rebuilds samples from the stored
 * APS results of OpenAPS SMB and writes them as `RECONSTRUCTED_BDD` rows. AIMI history is never
 * imported, whoever calls [run]: the AIMI model learns from the live loop only, so AIMI runs are
 * skipped and counted like the runs of any other algorithm. Never started by itself:
 * the status screen calls [detectStart] and, after an explicit gesture of the user, [run]
 * (consent rule of spec 5 section 2.3).
 *
 * - Off the loop: everything runs on [dispatcher] (the IO dispatcher in the app), from the caller's
 *   coroutine. Nothing here is called by a host.
 * - Batches: one day of runs at a time. For each batch the history is read once, the rows are built
 *   with [SmbRunReader] and the same enrichment as the native capture ([NativeSampleEnricher]), and
 *   written with one [MlSampleStore.insertSamples] call, which is one database transaction. The
 *   counts are added only after the write succeeded.
 * - Cancellable: [cancel] stops before the next batch and returns a report; a cancelled coroutine
 *   stops the same way (it throws, as coroutines must).
 * - Idempotent: the table has a unique (timestamp, provenance) index with IGNORE. Run twice, the
 *   second run writes nothing and counts every row as already present.
 * - Degraded mode (`RECONSTRUCTED_TREATMENTS`, spec 1 section 3.7) is not built in this lot: its rows
 *   never enter the corpus. Runs that exist are imported whatever their share of the window.
 */
class MlBootstrapRunner(
    private val source: MlBootstrapSource,
    private val historySource: MlHistorySource,
    private val store: MlSampleStore,
    private val dispatcher: CoroutineDispatcher,
    private val now: () -> Long,
    private val timeZone: () -> TimeZone,
    private val logError: (String) -> Unit,
) {

    private val running = Mutex()

    @Volatile
    private var cancelRequested = false

    /**
     * The start situation of each V1 host (spec 6 section 5 bis.1), for the status screen. Cheap: reads
     * only the spans. Only OpenAPS SMB can be imported ([run]).
     */
    suspend fun detectStart(): List<HostHistory> = withContext(dispatcher) { BootstrapPlan.hostHistories(source.spans()) }

    /** Asks a running import to stop before its next batch. */
    fun cancel() {
        cancelRequested = true
    }

    /**
     * Imports the runs of OpenAPS SMB. The window starts at the first OpenAPS SMB run, so an older
     * AIMI history does not move it. Every other run in the window, AIMI included, is not read into a
     * row and is counted in [BootstrapReport.runsSkippedOtherAlgorithm].
     */
    suspend fun run(onProgress: (BootstrapProgress) -> Unit = {}): BootstrapReport {
        if (!running.tryLock()) return BootstrapReport(BootstrapStatus.ALREADY_RUNNING, null, null, 0, 0, 0, emptyList())
        try {
            cancelRequested = false
            return withContext(dispatcher) { importAll(onProgress) }
        } finally {
            running.unlock()
        }
    }

    private suspend fun importAll(onProgress: (BootstrapProgress) -> Unit): BootstrapReport {
        val histories = BootstrapPlan.hostHistories(source.spans()).filter { it.hostId == IMPORT_HOST }
        val tally = HostTally(IMPORT_HOST)
        val window = BootstrapPlan.window(histories, now())
            ?: return report(BootstrapStatus.NOTHING_TO_IMPORT, null, 0, 0, histories, tally)
        var skippedOther = 0
        var done = 0
        val zone = timeZone()
        for (batch in window.batches) {
            currentCoroutineContext().ensureActive()
            if (cancelRequested) return report(BootstrapStatus.CANCELLED, window, done, skippedOther, histories, tally)
            try {
                val (smbRuns, otherRuns) = source.runs(batch.fromMs, batch.toMs).partition { BootstrapHosts.hostIdFor(it.algorithm) == IMPORT_HOST }
                skippedOther += otherRuns.size
                if (smbRuns.isNotEmpty()) importBatch(smbRuns, tally, zone)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("AIMI_ML bootstrap failed: from=${batch.fromMs} to=${batch.toMs} cause=${e.message}")
                return report(BootstrapStatus.FAILED, window, done, skippedOther, histories, tally, e.message ?: e::class.simpleName)
            }
            done++
            onProgress(BootstrapProgress(done, window.batches.size))
        }
        return report(BootstrapStatus.COMPLETED, window, done, skippedOther, histories, tally)
    }

    /** One batch: one history read, then one write (one transaction). */
    private suspend fun importBatch(hostRuns: List<StoredApsRun>, tally: HostTally, zone: TimeZone) {
        // Every count is kept here and added to the tally only after the write succeeded.
        val counts = mutableListOf<(HostTally) -> Unit>()
        counts += { it.runsRead += hostRuns.size }
        val (kept, dropped) = BootstrapPlan.deduplicate(hostRuns)
        counts += { it.duplicateRunsDropped += dropped }
        if (kept.isEmpty()) {
            counts.forEach { it(tally) }
            return
        }
        val history = historySource.load(HistoryWindow.forTicks(kept.first().timestamp, kept.last().timestamp))
        val createdAt = now()
        val samples = mutableListOf<MlSample>()
        for (run in kept) {
            // A reader never throws by contract; one bad row must still not stop the batch.
            val read = try {
                SmbRunReader.read(run, history)
            } catch (e: Exception) {
                logError("AIMI_ML bootstrap: run ${run.id} not readable: ${e.message}")
                null
            }
            when (read) {
                null                   -> counts += { it.reject(RejectReason.NO_RESULT_JSON) }
                is ReadResult.Rejected -> counts += { it.reject(read.reason) }
                is ReadResult.Rebuilt  -> {
                    val raw = read.tick.toSample(createdAt)
                    val enrichment = NativeSampleEnricher.enrich(raw.toFacts(), history, zone)
                    val sample = raw.enrichedWith(enrichment)
                    counts += { it.add(read.tick, enrichment.labelSmbU, enrichment.context, enrichment.exclusionFlags, enrichment.regimeFlags, enrichment.inResidualCorpus) }
                    samples += sample
                }
            }
        }
        val inserted = if (samples.isEmpty()) 0 else store.insertSamples(samples)
        counts.forEach { it(tally) }
        tally.rowsInserted += inserted
        tally.rowsAlreadyPresent += samples.size - inserted
    }

    private fun report(
        status: BootstrapStatus,
        window: BootstrapWindow?,
        done: Int,
        skippedOther: Int,
        histories: List<HostHistory>,
        tally: HostTally,
        failure: String? = null,
    ) = BootstrapReport(
        status = status,
        windowStartMs = window?.startMs,
        windowEndMs = window?.endMs,
        batchesDone = done,
        batchesPlanned = window?.batches?.size ?: 0,
        runsSkippedOtherAlgorithm = skippedOther,
        hosts = histories.map { tally.report(it) },
        failure = failure,
    )

    private companion object {

        /** The only host whose history is imported. */
        const val IMPORT_HOST = BootstrapHosts.OPENAPS_SMB
    }
}

/**
 * The bootstrap row before the plugin rules: provenance `RECONSTRUCTED_BDD`, label `DECIDED` (spec 1
 * sections 3.3 and 5). Resolved at once: a missing outcome is final (filter F2), never waited for.
 *
 * Decided by the historical loop (phase `BASELINE`), except when the run shows that an ACTIVE model
 * changed its dose ([RebuiltMlUse]): then the same marks as the native row (`ML`, `ACTIVE`, a(t) in
 * `predictedActiveU`), so the RESIDUAL corpus leaves the row out as ML influenced.
 *
 * Head RESIDUAL and feature schema 1, like the native OpenAPS SMB rows ([MlCapture] keeps the same
 * defaults). Only OpenAPS SMB ticks come here ([MlBootstrapRunner.run]).
 */
internal fun RebuiltTick.toSample(createdAtMs: Long) = MlSample(
    timestamp = timestamp,
    utcOffset = utcOffset,
    apsResultId = apsResultId,
    hostId = hostId,
    provenance = MlSample.Provenance.RECONSTRUCTED_BDD,
    reconstructionVersion = BootstrapVersions.RECONSTRUCTION_VERSION,
    schemaVersion = SmbFeatureSchemaV1.SCHEMA_VERSION,
    phase = if (mlUse is RebuiltMlUse.Applied) MlSample.Phase.ACTIVE else MlSample.Phase.BASELINE,
    decisionOrigin = when (mlUse) {
        RebuiltMlUse.None       -> MlSample.DecisionOrigin.HISTORICAL_LOOP
        is RebuiltMlUse.Applied -> MlSample.DecisionOrigin.ML
        RebuiltMlUse.Unknown    -> MlSample.DecisionOrigin.UNKNOWN
    },
    createdAtMs = createdAtMs,
    resolvedAtMs = createdAtMs,
    bgMgdl = bgMgdl,
    deltaMgdl5m = deltaMgdl5m,
    shortAvgDeltaMgdl5m = shortAvgDeltaMgdl5m,
    longAvgDeltaMgdl5m = longAvgDeltaMgdl5m,
    iobU = iobU,
    cobG = cobG,
    targetBgMgdl = targetBgMgdl,
    sensUsedMgdlPerU = sensUsedMgdlPerU,
    sensitivityRatio = sensitivityRatio,
    hourOfDay = hourOfDay,
    isWeekend = isWeekend,
    profileIsfMgdlPerU = profileIsfMgdlPerU,
    profileIcGPerU = profileIcGPerU,
    profileBasalUPerH = profileBasalUPerH,
    insulinEndHours = insulinEndHours,
    eventualBgMgdl = eventualBgMgdl,
    predBg30Mgdl = predBg30Mgdl,
    predCurve = predCurve?.toMlPredCurve(),
    baselineSmbU = baselineSmbU,
    baselineFormulaVersion = baselineFormulaVersion,
    adjustmentCapU = adjustmentCapU,
    // a(t) the host really added (spec 6 section 4.3), the column the RESIDUAL corpus reads.
    predictedActiveU = (mlUse as? RebuiltMlUse.Applied)?.adjustmentU,
    activeModelId = (mlUse as? RebuiltMlUse.Applied)?.modelId,
    maxIobU = maxIobU,
    smbIntervalMin = smbIntervalMin,
    // As stored; NaN or out of range is set to null by filter F9 in enrichedWith.
    labelSmbU = labelSmbU,
    labelKind = MlSample.LabelKind.DECIDED,
    outcomeBg30Mgdl = outcomeBg30Mgdl,
    outcomeTimestampMs = outcomeTimestampMs,
    headMode = MlHeadMode.RESIDUAL,
)

internal fun RebuiltPredCurve.toMlPredCurve(): MlPredCurve = when (this) {
    RebuiltPredCurve.IOB          -> MlPredCurve.IOB
    RebuiltPredCurve.COB          -> MlPredCurve.COB
    RebuiltPredCurve.UAM          -> MlPredCurve.UAM
    RebuiltPredCurve.ZT           -> MlPredCurve.ZT
    RebuiltPredCurve.HOST_DEFINED -> MlPredCurve.HOST_DEFINED
}

/**
 * The app instance of [MlBootstrapRunner]. The status screen uses it for OpenAPS SMB only
 * (`MlImportController`): it rebuilds RESIDUAL rows, which only an OpenAPS SMB model can use. AIMI
 * rows are not imported (decision of 2026-11-22, spec 7 section 7): the prediction at +30 min the
 * VALUE model needs is never stored (H6-1).
 */
@SingleIn(AppScope::class)
@Inject
class MlBootstrap(
    source: MlBootstrapSource,
    historySource: MlHistorySource,
    store: MlSampleStore,
    dateUtil: DateUtil,
    aapsLogger: AAPSLogger,
) {

    val runner = MlBootstrapRunner(
        source = source,
        historySource = historySource,
        store = store,
        dispatcher = aapsIoDispatcher,
        now = { dateUtil.now() },
        timeZone = { TimeZone.currentSystemDefault() },
        logError = { aapsLogger.error(LTag.APS, it) },
    )
}
