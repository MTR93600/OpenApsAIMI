// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.plugins.aimilearning.bootstrap.BootstrapVersions
import app.aaps.plugins.aimilearning.bootstrap.StartSituation
import app.aaps.plugins.aimilearning.bootstrap.StoredApsRun
import app.aaps.plugins.aimilearning.bootstrap.StoredApsSpan
import app.aaps.plugins.aimilearning.history.BasalBlock
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.history.ProfileEntry
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The bootstrap runner with fake sources. Every number is synthetic test data. */
class MlBootstrapTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour

    // 2026-11-21 12:00 UTC.
    private val tick = 1_795_219_200_000L + 12 * hour

    private val profileJson = """{"dia":5.0,"max_iob":6.0,"target_bg":100.0,"carb_ratio":10.0,"sens":50.0,"SMBInterval":3,"current_basal":1.0,"variable_sens":45.0,"insulinDivisor":75,"TDD":40.0}"""

    private fun smbRun(id: Long, at: Long, algorithm: String = "SMB", result: String? = null) = StoredApsRun(
        id = id, timestamp = at, utcOffset = 0L, algorithm = algorithm,
        glucoseStatusJson = """{"glucose":120.0,"delta":1.0,"shortAvgDelta":1.0,"longAvgDelta":1.0,"date":$at}""",
        iobDataJson = """[{"iob":1.0}]""", profileJson = profileJson, mealDataJson = """{}""", autosensDataJson = null,
        resultJson = result ?: smbResult(),
    )

    /** A run that reached the SMB block with insulinReq 0.4 (host baseline 0.2 U). */
    private fun smbResult(consoleError: String = "[]", reason: String = "Eventual BG 140 >= 120; insulinReq 0.4. Microbolusing 0.2U. ") =
        """{"runningDynamicIsf":false,"bg":120.0,"eventualBG":140.0,"targetBG":100.0,"sensitivityRatio":1.0,"insulinReq":0.4,""" +
            """"reason":"$reason","consoleError":$consoleError,"units":0.2,"predBGs":{"IOB":[120,121,122,123,124,125,126,127]}}"""

    private class FakeSource(val spans: List<StoredApsSpan>, val runs: List<StoredApsRun>, var failOnRead: Boolean = false) : MlBootstrapSource {
        val reads = mutableListOf<Pair<Long, Long>>()
        override suspend fun spans(): List<StoredApsSpan> = spans
        override suspend fun runs(fromMs: Long, toMs: Long): List<StoredApsRun> {
            if (failOnRead) error("disk")
            reads += fromMs to toMs
            return runs.filter { it.timestamp in fromMs until toMs }
        }
    }

    /** Same rule as the table: one row per (timestamp, provenance), a second one is ignored. */
    private class FakeStore : NotUsedSampleStore() {
        val rows = linkedMapOf<Pair<Long, MlSample.Provenance>, MlSample>()
        var inserts = 0
        override suspend fun insertSamples(samples: List<MlSample>): Int {
            inserts++
            var added = 0
            for (s in samples) {
                val key = s.timestamp to s.provenance
                if (key !in rows) {
                    rows[key] = s
                    added++
                }
            }
            return added
        }
    }

    private inner class FakeHistory : MlHistorySource {
        override suspend fun load(window: HistoryWindow): TreatmentHistory = TreatmentHistory(
            profiles = listOf(ProfileEntry(tick - 30 * day, 0L, listOf(BasalBlock(day, 1.0)), insulinEndHours = 5.0)),
            glucose = (-72..36).map { GlucoseEntry(tick + it * 5 * minute, 120.0) },
        )
    }

    private fun TestScope.runner(source: MlBootstrapSource, store: MlSampleStore, errors: MutableList<String> = mutableListOf()) = MlBootstrapRunner(
        source = source,
        historySource = FakeHistory(),
        store = store,
        dispatcher = StandardTestDispatcher(testScheduler),
        now = { tick + 2 * hour },
        timeZone = { TimeZone.UTC },
        logError = { errors += it },
    )

    private val spans = listOf(StoredApsSpan("SMB", tick, tick + 10 * minute, 4), StoredApsSpan("AMA", tick, tick, 1))
    private val runs = listOf(
        smbRun(1, tick),
        smbRun(2, tick + 5 * minute),
        smbRun(3, tick + 10 * minute),
        // Same time as run 3, bigger id: dropped by F3.
        smbRun(4, tick + 10 * minute),
        smbRun(5, tick + 15 * minute, algorithm = "AMA"),
    )

    @Test
    fun runs_are_imported_counted_and_written_as_reconstructed_rows() = runTest {
        val store = FakeStore()
        val report = runner(FakeSource(spans, runs), store).run()

        assertEquals(BootstrapStatus.COMPLETED, report.status)
        assertEquals(1, report.runsSkippedOtherAlgorithm)
        val smb = report.hosts.single { it.hostId == "OPENAPS_SMB" }
        assertEquals(4, smb.runsRead)
        assertEquals(1, smb.duplicateRunsDropped)
        assertEquals(3, smb.rowsBuilt)
        assertEquals(3, smb.rowsInserted)
        assertEquals(0, smb.rowsAlreadyPresent)
        assertEquals(StartSituation.SHORT_HISTORY, smb.history.start)
        assertTrue(smb.insufficientDepth)
        assertEquals(listOf("OPENAPS_SMB"), report.hosts.map { it.hostId })
        // One batch, one host: one write.
        assertEquals(1, store.inserts)

        val row = store.rows.values.first { it.timestamp == tick }
        assertEquals(MlSample.Provenance.RECONSTRUCTED_BDD, row.provenance)
        assertEquals(BootstrapVersions.RECONSTRUCTION_VERSION, row.reconstructionVersion)
        assertEquals(MlSample.DecisionOrigin.HISTORICAL_LOOP, row.decisionOrigin)
        assertEquals(MlSample.LabelKind.DECIDED, row.labelKind)
        assertEquals(MlSample.Phase.BASELINE, row.phase)
        // The exact host baseline, the same version as the native rows of the host.
        assertEquals(TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION, row.baselineFormulaVersion)
        assertEquals(0.2, row.baselineSmbU)
        assertEquals(0.05, row.adjustmentCapU)
        assertNull(row.predictedActiveU)
        assertEquals(MlHeadMode.RESIDUAL, row.headMode)
        assertEquals(SmbFeatureSchemaV1.SCHEMA_VERSION, row.schemaVersion)
        assertEquals("OPENAPS_SMB", row.hostId)
        assertEquals(1L, row.apsResultId)
        assertEquals(126.0, row.predBg30Mgdl)
        assertEquals(MlPredCurve.IOB, row.predCurve)
        assertEquals(0.2, row.labelSmbU)
        assertEquals(120.0, row.outcomeBg30Mgdl)
        assertEquals(row.createdAtMs, row.resolvedAtMs)
        assertNull(row.deliveredSmbU)
        // The plugin rules ran: TDD and context are filled.
        assertEquals(1.0, row.tdd24hPerHour!!, 1e-9)
        assertTrue(row.contextCode != null)
    }

    @Test
    fun a_second_import_writes_nothing_new() = runTest {
        val store = FakeStore()
        val source = FakeSource(spans, runs)
        runner(source, store).run()
        val second = runner(source, store).run()
        val smb = second.hosts.single { it.hostId == "OPENAPS_SMB" }
        assertEquals(0, smb.rowsInserted)
        assertEquals(3, smb.rowsAlreadyPresent)
        assertEquals(3, store.rows.size)
    }

    @Test
    fun a_run_without_result_json_is_rejected_and_not_written() = runTest {
        val store = FakeStore()
        val bad = listOf(smbRun(1, tick), smbRun(2, tick + 5 * minute, result = "not json"))
        val report = runner(FakeSource(spans, bad), store).run()
        val smb = report.hosts.single { it.hostId == "OPENAPS_SMB" }
        assertEquals(1, smb.rowsRejectedNoResultJson)
        assertEquals(1, store.rows.size)
    }

    @Test
    fun a_run_without_an_exact_host_baseline_is_rejected_and_not_written() = runTest {
        val store = FakeStore()
        val noReason = """{"runningDynamicIsf":false,"bg":120.0,"eventualBG":140.0,"insulinReq":0.4,"predBGs":{"IOB":[120,121,122,123,124,125,126,127]}}"""
        val report = runner(FakeSource(spans, listOf(smbRun(1, tick), smbRun(2, tick + 5 * minute, result = noReason))), store).run()
        val smb = report.hosts.single { it.hostId == "OPENAPS_SMB" }
        assertEquals(1, smb.rowsRejectedNoHostBaseline)
        assertEquals(1, smb.rowsBuilt)
        assertEquals(1, store.rows.size)
    }

    @Test
    fun a_run_where_the_model_changed_the_dose_is_written_as_ml_decided() = runTest {
        val store = FakeStore()
        val log = """["ML: SMB before caps 0.2 U + 0.03 U (cap 0.05 U, model smb-test-1)"]"""
        runner(FakeSource(spans, listOf(smbRun(1, tick, result = smbResult(consoleError = log)))), store).run()
        val row = store.rows.values.single()
        assertEquals(MlSample.DecisionOrigin.ML, row.decisionOrigin)
        assertEquals(MlSample.Phase.ACTIVE, row.phase)
        assertEquals(0.03, row.predictedActiveU)
        assertEquals("smb-test-1", row.activeModelId)
        assertEquals(0.2, row.baselineSmbU)
    }

    @Test
    fun a_run_that_cannot_tell_if_the_model_acted_is_written_as_unknown() = runTest {
        val store = FakeStore()
        val noLog = """{"runningDynamicIsf":false,"bg":120.0,"eventualBG":140.0,"insulinReq":0.4,"reason":"insulinReq 0.4. ",""" +
            """"units":0.2,"predBGs":{"IOB":[120,121,122,123,124,125,126,127]}}"""
        runner(FakeSource(spans, listOf(smbRun(1, tick, result = noLog))), store).run()
        assertEquals(MlSample.DecisionOrigin.UNKNOWN, store.rows.values.single().decisionOrigin)
    }

    @Test
    fun a_failed_read_stops_and_writes_nothing() = runTest {
        val store = FakeStore()
        val errors = mutableListOf<String>()
        val report = runner(FakeSource(spans, runs, failOnRead = true), store, errors).run()
        assertEquals(BootstrapStatus.FAILED, report.status)
        assertEquals(0, report.batchesDone)
        assertTrue(store.rows.isEmpty())
        assertEquals(1, errors.size)
    }

    @Test
    fun cancel_stops_before_the_next_batch() = runTest {
        val store = FakeStore()
        val longSpans = listOf(StoredApsSpan("SMB", tick - 3 * day, tick, 4))
        val runner = runner(FakeSource(longSpans, runs), store)
        val report = runner.run(onProgress = { runner.cancel() })
        assertEquals(BootstrapStatus.CANCELLED, report.status)
        assertEquals(1, report.batchesDone)
        assertTrue(report.batchesPlanned > 1)
    }

    @Test
    fun no_history_of_any_host_is_nothing_to_import() = runTest {
        val report = runner(FakeSource(listOf(StoredApsSpan("AMA", tick, tick, 1)), emptyList()), FakeStore()).run()
        assertEquals(BootstrapStatus.NOTHING_TO_IMPORT, report.status)
        assertTrue(report.hosts.all { it.history.start == StartSituation.START_FROM_ZERO })
    }

    @Test
    fun detect_start_reads_only_the_spans() = runTest {
        val source = FakeSource(listOf(StoredApsSpan("AIMI", tick - 40 * day, tick, 9000)), emptyList())
        val hosts = runner(source, FakeStore()).detectStart()
        assertEquals(StartSituation.ENOUGH_HISTORY, hosts.single { it.hostId == "AIMI" }.start)
        assertTrue(source.reads.isEmpty())
    }

    @Test
    fun only_openaps_smb_is_imported_and_aimi_runs_are_skipped() = runTest {
        val store = FakeStore()
        // AIMI history is older and longer: it must not move the window start either.
        val mixedSpans = listOf(StoredApsSpan("AIMI", tick - 40 * day, tick - day, 9000), StoredApsSpan("SMB", tick, tick + 10 * minute, 3))
        val mixedRuns = listOf(smbRun(1, tick - 2 * day, algorithm = "AIMI"), smbRun(2, tick), smbRun(3, tick + 5 * minute, algorithm = "AIMI"), smbRun(4, tick + 10 * minute))
        val source = FakeSource(mixedSpans, mixedRuns)
        val report = runner(source, store).run()

        assertEquals(BootstrapStatus.COMPLETED, report.status)
        assertEquals(listOf("OPENAPS_SMB"), report.hosts.map { it.hostId })
        assertEquals(2, report.hosts.single().rowsInserted)
        // Run 3 is an AIMI run inside the window: skipped and counted. Run 1 is before the window.
        assertEquals(1, report.runsSkippedOtherAlgorithm)
        assertEquals(tick, report.windowStartMs)
        assertTrue(store.rows.values.none { it.hostId == "AIMI" })
        assertTrue(store.rows.values.all { it.hostId == "OPENAPS_SMB" })
    }

    @Test
    fun an_aimi_run_is_never_written() = runTest {
        val store = FakeStore()
        // AIMI and SMB history over the same hours: every AIMI run is in the import window.
        val bothSpans = listOf(StoredApsSpan("AIMI", tick, tick + 20 * minute, 3), StoredApsSpan("SMB", tick, tick + 20 * minute, 2))
        val bothRuns = listOf(
            smbRun(1, tick, algorithm = "AIMI"),
            smbRun(2, tick + 5 * minute),
            smbRun(3, tick + 10 * minute, algorithm = "AIMI"),
            smbRun(4, tick + 15 * minute),
            smbRun(5, tick + 20 * minute, algorithm = "AIMI"),
        )
        val report = runner(FakeSource(bothSpans, bothRuns), store).run()

        assertEquals(BootstrapStatus.COMPLETED, report.status)
        assertEquals(3, report.runsSkippedOtherAlgorithm)
        assertEquals(2, report.hosts.single().runsRead)
        assertEquals(setOf(tick + 5 * minute, tick + 15 * minute), store.rows.values.map { it.timestamp }.toSet())
        assertTrue(store.rows.values.all { it.hostId == "OPENAPS_SMB" })
    }

    @Test
    fun aimi_history_alone_is_nothing_to_import() = runTest {
        val source = FakeSource(listOf(StoredApsSpan("AIMI", tick - 40 * day, tick, 9000)), listOf(smbRun(1, tick, algorithm = "AIMI")))
        val store = FakeStore()
        val report = runner(source, store).run()
        assertEquals(BootstrapStatus.NOTHING_TO_IMPORT, report.status)
        assertEquals(StartSituation.START_FROM_ZERO, report.hosts.single().history.start)
        assertTrue(source.reads.isEmpty())
        assertTrue(store.rows.isEmpty())
    }
}
