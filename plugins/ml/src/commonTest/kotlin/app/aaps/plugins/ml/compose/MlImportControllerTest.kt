// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import app.aaps.plugins.aimilearning.bootstrap.BootstrapHosts
import app.aaps.plugins.aimilearning.bootstrap.HostHistory
import app.aaps.plugins.aimilearning.bootstrap.HostImportReport
import app.aaps.plugins.aimilearning.bootstrap.RejectReason
import app.aaps.plugins.aimilearning.bootstrap.StartSituation
import app.aaps.plugins.ml.BootstrapProgress
import app.aaps.plugins.ml.BootstrapReport
import app.aaps.plugins.ml.BootstrapStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The history import of the status screen with a fake runner. Every number is synthetic. */
class MlImportControllerTest {

    private val smbHistory = HostHistory(BootstrapHosts.OPENAPS_SMB, storedRuns = 12_000, firstRunMs = 0L, lastRunMs = 1L, depthDays = 41.7, start = StartSituation.ENOUGH_HISTORY)
    private val aimiHistory = HostHistory(BootstrapHosts.AIMI, storedRuns = 9_000, firstRunMs = 0L, lastRunMs = 1L, depthDays = 80.0, start = StartSituation.ENOUGH_HISTORY)
    private val noSmbHistory = HostHistory(BootstrapHosts.OPENAPS_SMB, storedRuns = 0, firstRunMs = null, lastRunMs = null, depthDays = 0.0, start = StartSituation.START_FROM_ZERO)

    private fun hostReport(
        hostId: String = BootstrapHosts.OPENAPS_SMB,
        inserted: Int = 0,
        present: Int = 0,
        noResult: Int = 0,
        noBg: Int = 0,
        noBaseline: Int = 0,
    ) = HostImportReport(
        hostId = hostId,
        history = smbHistory,
        runsRead = inserted + present + noResult + noBg + noBaseline,
        duplicateRunsDropped = 0,
        rowsRejectedNoResultJson = noResult,
        rowsRejectedNoBg = noBg,
        rowsRejectedNoHostBaseline = noBaseline,
        rowsBuilt = inserted + present,
        rowsInserted = inserted,
        rowsAlreadyPresent = present,
        rowsLabelAbsent = 0,
        rowsBaselineUndefined = 0,
        rowsIobMissing = 0,
        rowsCobMissing = 0,
        rowsDeltasRecalculated = 0,
        rowsWithoutPredBg30 = 0,
        excludedByFilter = emptyMap(),
        excludedAnyFilter = 0,
        markedF7IobSaturation = 0,
        markedF7SmbSaturation = 0,
        residualCorpusRows = 0,
        labelZeroCount = 0,
        labelNonZeroCount = 0,
        labelAbsentCount = 0,
        coverage = emptyList(),
    )

    private fun report(status: BootstrapStatus, vararg hosts: HostImportReport) =
        BootstrapReport(status, windowStartMs = 0L, windowEndMs = 1L, batchesDone = 3, batchesPlanned = 3, runsSkippedOtherAlgorithm = 0, hosts = hosts.toList())

    /** A runner that waits for [finish] so a test can look at the running state. */
    private class FakeRunner(val histories: List<HostHistory>, var failDetect: Boolean = false, var failRun: Boolean = false) {

        val finish = CompletableDeferred<BootstrapReport>()
        var runs = 0
        var progress: ((BootstrapProgress) -> Unit)? = null
        var cancels = 0

        suspend fun detect(): List<HostHistory> {
            if (failDetect) error("synthetic read error")
            return histories
        }

        suspend fun run(onProgress: (BootstrapProgress) -> Unit): BootstrapReport {
            runs++
            progress = onProgress
            if (failRun) error("synthetic write error")
            return finish.await()
        }
    }

    private fun CoroutineScope.controller(
        runner: FakeRunner,
        pluginOn: () -> Boolean = { true },
        errors: MutableList<String> = mutableListOf(),
        onFinished: () -> Unit = {},
    ) =
        MlImportController(
            scope = this,
            detect = runner::detect,
            runImport = runner::run,
            cancelImport = { runner.cancels++ },
            pluginEnabled = pluginOn,
            logError = { errors += it },
            onFinished = onFinished,
        )


    @Test
    fun detect_shows_the_openaps_smb_history_only() = runTest {
        val controller = controller(FakeRunner(listOf(smbHistory, aimiHistory)))
        assertEquals(MlImportHistory.Reading, controller.state.value.history)
        controller.detectStart()
        advanceUntilIdle()
        assertEquals(MlImportHistory.Found(days = 41, storedRuns = 12_000, start = StartSituation.ENOUGH_HISTORY), controller.state.value.history)
    }

    @Test
    fun a_failed_detect_is_shown_as_not_readable_and_logged() = runTest {
        val errors = mutableListOf<String>()
        val controller = controller(FakeRunner(emptyList(), failDetect = true), errors = errors)
        controller.detectStart()
        advanceUntilIdle()
        assertEquals(MlImportHistory.NotReadable, controller.state.value.history)
        assertEquals(1, errors.size)
    }

    @Test
    fun without_openaps_smb_history_no_import_can_start() = runTest {
        val runner = FakeRunner(listOf(noSmbHistory, aimiHistory))
        val controller = controller(runner)
        controller.detectStart()
        advanceUntilIdle()
        assertEquals(MlImportHistory.Found(0, 0, StartSituation.START_FROM_ZERO), controller.state.value.history)
        controller.askImport()
        assertFalse(controller.state.value.dialogOpen)
        assertEquals(0, runner.runs)
    }

    @Test
    fun with_the_plugin_off_no_import_can_start() = runTest {
        val runner = FakeRunner(listOf(smbHistory))
        val controller = controller(runner, pluginOn = { false })
        controller.detectStart()
        advanceUntilIdle()
        controller.askImport()
        assertFalse(controller.state.value.dialogOpen)
    }

    @Test
    fun closing_the_dialog_writes_nothing() = runTest {
        val runner = FakeRunner(listOf(smbHistory))
        val controller = controller(runner)
        controller.detectStart()
        advanceUntilIdle()
        controller.askImport()
        assertTrue(controller.state.value.dialogOpen)
        controller.dismissDialog()
        // A confirm without an open dialog does nothing either.
        controller.confirmImport()
        advanceUntilIdle()
        assertFalse(controller.state.value.dialogOpen)
        assertFalse(controller.state.value.running)
        assertEquals(0, runner.runs)
    }

    @Test
    fun a_confirmed_import_runs_once_shows_progress_then_the_report() = runTest {
        val runner = FakeRunner(listOf(smbHistory, aimiHistory))
        val controller = controller(runner)
        controller.detectStart()
        advanceUntilIdle()
        controller.askImport()
        controller.confirmImport()
        advanceUntilIdle()

        assertTrue(controller.state.value.running)
        assertFalse(controller.state.value.dialogOpen)
        assertEquals(1, runner.runs)
        // No second import while one runs.
        controller.askImport()
        assertFalse(controller.state.value.dialogOpen)

        assertNotNull(runner.progress).invoke(BootstrapProgress(batchesDone = 2, batchesPlanned = 90))
        assertEquals(BootstrapProgress(2, 90), controller.state.value.progress)

        runner.finish.complete(report(BootstrapStatus.COMPLETED, hostReport(inserted = 8_000, present = 100, noBaseline = 40)))
        advanceUntilIdle()
        val state = controller.state.value
        assertFalse(state.running)
        assertNull(state.progress)
        assertEquals(
            MlImportReport(BootstrapStatus.COMPLETED, rowsImported = 8_000, rowsAlreadyThere = 100, rejected = listOf(MlRejectedRuns(RejectReason.NO_EXACT_HOST_BASELINE, 40))),
            state.report
        )
    }

    @Test
    fun stop_asks_the_runner_to_cancel_and_shows_the_cancelled_report() = runTest {
        val runner = FakeRunner(listOf(smbHistory))
        val controller = controller(runner)
        controller.detectStart()
        advanceUntilIdle()
        controller.askImport()
        controller.confirmImport()
        advanceUntilIdle()

        controller.stop()
        assertTrue(controller.state.value.stopRequested)
        assertEquals(1, runner.cancels)
        // The next progress asks again, in case the runner cleared the first request when it started.
        assertNotNull(runner.progress).invoke(BootstrapProgress(1, 90))
        assertEquals(2, runner.cancels)

        runner.finish.complete(report(BootstrapStatus.CANCELLED, hostReport(inserted = 288)))
        advanceUntilIdle()
        assertFalse(controller.state.value.stopRequested)
        assertEquals(BootstrapStatus.CANCELLED, assertNotNull(controller.state.value.report).status)
        assertEquals(288, assertNotNull(controller.state.value.report).rowsImported)
    }

    @Test
    fun the_screen_reads_again_after_an_import_that_may_have_written_rows() = runTest {
        // null: the runner throws, which the controller shows as FAILED.
        val ends = listOf(BootstrapStatus.COMPLETED, BootstrapStatus.CANCELLED, null, BootstrapStatus.ALREADY_RUNNING, BootstrapStatus.NOTHING_TO_IMPORT)
        for (end in ends) {
            val runner = FakeRunner(listOf(smbHistory), failRun = end == null)
            val reportsSeen = mutableListOf<MlImportReport?>()
            lateinit var imports: MlImportController
            imports = controller(runner, onFinished = { reportsSeen += imports.state.value.report })
            imports.detectStart()
            advanceUntilIdle()
            imports.askImport()
            imports.confirmImport()
            advanceUntilIdle()
            // A failing runner throws at once, so that import is already over here.
            if (end != null) assertTrue(reportsSeen.isEmpty(), "not while the import runs: $end")
            if (end != null) runner.finish.complete(report(end, hostReport(inserted = 1)))
            advanceUntilIdle()
            // Nothing was written when another import ran or there was nothing to import.
            val expected = if (end == BootstrapStatus.ALREADY_RUNNING || end == BootstrapStatus.NOTHING_TO_IMPORT) 0 else 1
            assertEquals(expected, reportsSeen.size, "$end")
            // The report is already in the state when the screen reads again.
            reportsSeen.forEach { assertNotNull(it, "$end") }
        }
    }

    @Test
    fun stop_without_a_running_import_does_nothing() = runTest {
        val runner = FakeRunner(listOf(smbHistory))
        val controller = controller(runner)
        controller.stop()
        assertFalse(controller.state.value.stopRequested)
        assertEquals(0, runner.cancels)
    }

    @Test
    fun an_import_that_throws_is_shown_as_failed() = runTest {
        val errors = mutableListOf<String>()
        val runner = FakeRunner(listOf(smbHistory), failRun = true)
        val controller = controller(runner, errors = errors)
        controller.detectStart()
        advanceUntilIdle()
        controller.askImport()
        controller.confirmImport()
        advanceUntilIdle()
        val report = assertNotNull(controller.state.value.report)
        assertEquals(BootstrapStatus.FAILED, report.status)
        assertEquals(0, report.rowsImported)
        assertFalse(controller.state.value.running)
        assertEquals(1, errors.size)
    }

    @Test
    fun the_report_lists_only_reasons_with_results_in_a_fixed_order() {
        val mapped = report(BootstrapStatus.COMPLETED, hostReport(inserted = 5, noResult = 2, noBg = 0, noBaseline = 7)).toImportReport(BootstrapHosts.OPENAPS_SMB)
        assertEquals(
            listOf(MlRejectedRuns(RejectReason.NO_RESULT_JSON, 2), MlRejectedRuns(RejectReason.NO_EXACT_HOST_BASELINE, 7)),
            mapped.rejected
        )
        assertEquals(5, mapped.rowsImported)
    }

    @Test
    fun the_report_reads_the_openaps_smb_host_and_gives_zero_without_it() {
        val withAimi = report(BootstrapStatus.COMPLETED, hostReport(hostId = BootstrapHosts.AIMI, inserted = 50), hostReport(inserted = 3))
        assertEquals(3, withAimi.toImportReport(BootstrapHosts.OPENAPS_SMB).rowsImported)

        val empty = report(BootstrapStatus.ALREADY_RUNNING).toImportReport(BootstrapHosts.OPENAPS_SMB)
        assertEquals(MlImportReport(BootstrapStatus.ALREADY_RUNNING, 0, 0, emptyList()), empty)
    }

    @Test
    fun a_list_without_openaps_smb_means_start_from_zero() {
        assertEquals(MlImportHistory.Found(0, 0, StartSituation.START_FROM_ZERO), listOf(aimiHistory).toImportHistory())
    }
}
