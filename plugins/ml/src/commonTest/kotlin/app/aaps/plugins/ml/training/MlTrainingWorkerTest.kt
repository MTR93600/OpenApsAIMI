// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.plugins.aimilearning.corpus.CorpusEncoder
import app.aaps.plugins.aimilearning.corpus.CorpusHeadMode
import app.aaps.plugins.aimilearning.corpus.CorpusMarker
import app.aaps.plugins.aimilearning.corpus.CorpusSchema
import app.aaps.plugins.aimilearning.corpus.residual.AimiResidualCorpusBuilder
import app.aaps.plugins.aimilearning.enrich.ExclusionFlags
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.ModelPaths
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.ModelRegistryJson
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.aimilearning.registry.NewChallenger
import app.aaps.plugins.aimilearning.registry.RegistryFiles
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.registry.StoreRead
import app.aaps.plugins.aimilearning.regime.RegimeEvent
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.training.TrainingOutcome
import app.aaps.plugins.aimilearning.training.TrainingOutcomeKind
import app.aaps.plugins.ml.MlRegimeEventSource
import app.aaps.plugins.ml.NotUsedSampleStore
import app.aaps.plugins.ml.hostRegimeIds
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.KernelAbi
import app.aaps.plugins.ml.kernel.KernelFailure
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.kernel.ModelInfo
import app.aaps.plugins.ml.kernel.TrainRunId
import app.aaps.plugins.ml.kernel.TrainRunOutput
import app.aaps.plugins.ml.kernel.TrainStatus
import app.aaps.plugins.ml.toAimiResidualCorpusSample
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The training worker with a fake kernel, a store in memory and SYNTHETIC samples only. */
class MlTrainingWorkerTest {

    private val minute = 60_000L
    private val day = 24L * 60L * minute
    private val t0 = 1_800_000_000_000L
    private val host = HostModelKind.HOST_AIMI

    // ---- fakes ------------------------------------------------------------------------------

    private class MemoryStore : ModelFileStore {
        val files = mutableMapOf<String, ByteArray>()

        /** The files other than the training run journal, which every run writes on purpose. */
        val modelFiles: Map<String, ByteArray> get() = files.filterKeys { !it.endsWith("/" + TrainingRunJournal.FILE_NAME) }
        var failWrites = false

        /** Reads and folder lists: what a check costs on the disk. */
        var diskReads = 0

        override fun read(path: String): StoreRead<ByteArray> {
            diskReads++
            return files[path]?.let { StoreRead.Found(it.copyOf()) } ?: StoreRead.Missing
        }

        override fun writeAtomically(path: String, bytes: ByteArray): Boolean {
            if (failWrites) return false
            files[path] = bytes.copyOf()
            return true
        }

        override fun list(dir: String): StoreRead<List<String>> {
            diskReads++
            val inDir = files.keys.filter { it.startsWith("$dir/") }
            if (inDir.isEmpty()) return StoreRead.Missing
            return StoreRead.Found(inDir.map { it.removePrefix("$dir/") })
        }

        override fun delete(path: String): Boolean {
            files.remove(path)
            return true
        }
    }

    /** A store in memory that pages like the database: (timestamp, row id) order, keyset after [after]. */
    private class FakeSamples(var rows: List<MlSampleRow> = emptyList()) : NotUsedSampleStore() {
        var loads = 0
        var pageReads = 0

        private fun inWindow(fromMs: Long, toMs: Long): List<MlSampleRow> =
            rows.filter { it.sample.timestamp in fromMs..toMs }.sortedWith(compareBy<MlSampleRow>({ it.sample.timestamp }, { it.rowId }))

        override suspend fun loadRegimeRows(fromMs: Long, toMs: Long): List<MlSampleRegimeRow> {
            loads++
            return inWindow(fromMs, toMs).map {
                MlSampleRegimeRow(it.rowId, it.sample.timestamp, it.sample.hostId, it.sample.baselineFormulaVersion, it.sample.provenance)
            }
        }

        override suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow> {
            pageReads++
            return inWindow(fromMs, toMs).filter { row ->
                row.sample.hostId == hostId && (after == null || row.sample.timestamp > after.sample.timestamp ||
                    (row.sample.timestamp == after.sample.timestamp && row.rowId > after.rowId))
            }.take(limit)
        }
    }

    private class NoRegimeEvents : MlRegimeEventSource {
        override suspend fun load(fromMs: Long, toMs: Long): List<RegimeEvent> = emptyList()
    }

    private class MemoryState : MlTrainingState {
        var lastStart = 0L
        var outcome: TrainingOutcome? = null
        var seed: Long? = null
        override fun lastStartMs(): Long = lastStart
        override fun saveLastStartMs(ms: Long) {
            lastStart = ms
        }

        override fun saveOutcome(outcome: TrainingOutcome) {
            this.outcome = outcome
        }

        override fun masterSeed(): Long? = seed
        override fun saveMasterSeed(seed: Long) {
            this.seed = seed
        }
    }

    /**
     * A kernel that "trains" synthetic bytes. [runningPolls] status reads say "running" before the
     * run ends. [gate] lets a test hold the run while it checks something.
     */
    private class FakeKernel(private val available: Boolean = true) : AimiMlKernel {

        /** How many times a check asked for the kernel: one per check that got past the time rule. */
        var availabilityReads = 0
        override val isAvailable: Boolean
            get() {
                availabilityReads++
                return available
            }
        var startResult: KernelResult<TrainRunId>? = null
        var refusal: KernelFailure? = null
        var runningPolls = 2
        var gate: CompletableDeferred<Unit>? = null
        var starts = 0
        var cancels = 0
        var collects = 0
        var lastConfig: ByteArray? = null
        var lastCorpus: ByteArray? = null
        var modelVersion = 0L
        var journalText = "{\"synthetic\":true}"
        private var polls = 0
        val runId = TrainRunId(ByteArray(KernelAbi.RUN_ID_LEN) { (it * 17).toByte() })
        val model = "synthetic-trained-model".encodeToByteArray()

        override fun trainStart(corpus: ByteArray, config: ByteArray): KernelResult<TrainRunId> {
            starts++
            lastCorpus = corpus
            lastConfig = config
            // teacher_model_version, u64 at offset 24.
            modelVersion = (0 until 8).fold(0L) { acc, i -> acc or ((config[24 + i].toLong() and 0xFF) shl (8 * i)) }
            polls = 0
            return startResult ?: KernelResult.Ok(runId)
        }

        override fun trainStatus(runId: TrainRunId): KernelResult<TrainStatus> {
            polls++
            val running = polls <= runningPolls || gate?.isCompleted == false
            return KernelResult.Ok(TrainStatus(running = running, step = 10, outcomeCode = if (running) 0 else 1, epochsDone = 5, bestEpoch = 4, maxEpochs = 300))
        }

        override fun trainCollect(runId: TrainRunId): KernelResult<TrainRunOutput> {
            collects++
            val journal = journalText.encodeToByteArray()
            val failure = refusal
            return if (failure != null) KernelResult.Ok(TrainRunOutput(null, journal, failure, "steps gate refused the model"))
            else KernelResult.Ok(TrainRunOutput(model, journal, null, ""))
        }

        override fun trainCancel(runId: TrainRunId): KernelResult<Unit> {
            cancels++
            return KernelResult.Ok(Unit)
        }

        override fun readModelInfo(modelBytes: ByteArray, hostId: String): KernelResult<ModelInfo> = KernelResult.Ok(
            ModelInfo(
                hostId = hostId,
                headMode = HeadMode.RESIDUAL,
                schemaId = AimiUamFeatureSchemaV1.SCHEMA_ID,
                featureCount = AimiUamFeatureSchemaV1.FEATURE_COUNT,
                modelVersion = modelVersion,
                formatVersion = 1,
                trainingRunId = runId.hex(),
                datasetFingerprint = Sha256.fingerprint(lastCorpus ?: ByteArray(0)),
                artifactSha256 = Sha256.fingerprint(modelBytes),
                artifactSizeBytes = modelBytes.size.toLong(),
                blockMask = 0,
                stepsMissingPermille = 0,
            )
        )

        override fun predictValue(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> = no()
        override fun predictResidual(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> = no()
        private fun no() = KernelResult.Failed(KernelFailure.NOT_IMPLEMENTED, "not used here")
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** A synthetic AIMI sample that passes every corpus filter. */
    private fun sample(timestamp: Long) = MlSample(
        timestamp = timestamp,
        utcOffset = 0L,
        hostId = host,
        provenance = MlSample.Provenance.NATIVE,
        phase = MlSample.Phase.BASELINE,
        decisionOrigin = MlSample.DecisionOrigin.BASELINE,
        createdAtMs = timestamp,
        resolvedAtMs = timestamp,
        bgMgdl = 150.0,
        deltaMgdl5m = 3.0,
        shortAvgDeltaMgdl5m = 2.5,
        longAvgDeltaMgdl5m = 1.5,
        iobU = 2.0,
        cobG = 10.0,
        targetBgMgdl = 105.0,
        sensUsedMgdlPerU = 45.0,
        tdd7dPerHour = 1.8,
        tdd2dPerHour = 1.9,
        tddDailyPerHour = 2.0,
        tdd24hPerHour = 2.1,
        hourOfDay = 14,
        isWeekend = 0,
        profileIsfMgdlPerU = 48.0,
        profileIcGPerU = 9.0,
        profileBasalUPerH = 0.9,
        insulinEndHours = 6.0,
        predBg30Mgdl = 150.0,
        baselineSmbU = 0.4,
        baselineFormulaVersion = 3,
        maxSmbU = 2.0,
        labelKind = MlSample.LabelKind.DECIDED,
        deliveredSmbU = 0.3,
        outcomeBg30Mgdl = 160.0,
        headMode = MlHeadMode.VALUE,
    )

    /**
     * Rows for a run the split check lets through (`TrainingSplit`): one every 5 minutes, 4200 rows
     * are about 14.6 days, so more than 7 days of rows come before the 7 days kept aside.
     */
    private val ENOUGH_ROWS = 4_200

    /** [count] samples, one every 5 minutes, ending one hour before [t0]. */
    private fun rows(count: Int): List<MlSampleRow> =
        List(count) { i -> MlSampleRow(rowId = i + 1L, sample = sample(t0 - 60 * minute - (count - i) * 5 * minute)) }

    private class Setup(
        val worker: MlTrainingWorker,
        val store: MemoryStore,
        val kernel: FakeKernel,
        val state: MemoryState,
        val samples: FakeSamples,
        val registryChanges: () -> Int,
        val errors: MutableList<String>,
        /** What went to the training log, as `<host> <text>`. */
        val events: MutableList<String>,
    )

    private fun TestScope.setup(
        kernel: FakeKernel = FakeKernel(),
        rows: List<MlSampleRow> = rows(ENOUGH_ROWS),
        enabled: () -> Boolean = { true },
        store: MemoryStore = MemoryStore(),
        state: MemoryState = MemoryState(),
    ): Setup {
        var changes = 0
        val errors = mutableListOf<String>()
        val events = mutableListOf<String>()
        val samples = FakeSamples(rows)
        val worker = MlTrainingWorker(
            samples = samples,
            regimeEvents = NoRegimeEvents(),
            store = { store },
            kernel = { kernel },
            state = state,
            isPluginEnabled = enabled,
            onRegistryChanged = { changes++ },
            commitRegistry = { outcome, readSha256 -> RegistryFiles.commit(store, outcome, readSha256) },
            scope = backgroundScope,
            now = { t0 + testScheduler.currentTime },
            newMasterSeed = { 20_260_822L },
            log = {},
            logError = { errors += it },
            pollEveryMs = 1_000L,
            events = { host, text -> events += "$host $text" },
        )
        return Setup(worker, store, kernel, state, samples, { changes }, errors, events)
    }

    private fun MemoryStore.registry(): ModelRegistry = assertNotNull(RegistryFiles.load(this, HostModelKind.HOST_AIMI))

    private fun MemoryStore.putRegistry(registry: ModelRegistry) {
        files[assertNotNull(ModelPaths.registryFile(registry.hostId))] = ModelRegistryJson.encode(registry).encodeToByteArray()
    }

    private fun ran(check: MlTrainingCheck): TrainingOutcome = assertIs<MlTrainingCheck.Ran>(check).outcome

    // ---- tests ------------------------------------------------------------------------------

    @Test
    fun success_adds_a_shadow_challenger_and_tells_the_holder() = runTest {
        val s = setup()

        val outcome = ran(s.worker.runIfDue())

        assertEquals(TrainingOutcomeKind.MODEL_ADDED, outcome.kind, outcome.detail)
        val registry = s.store.registry()
        val challenger = assertNotNull(registry.challenger)
        assertEquals(ModelState.SHADOW, challenger.state)
        assertEquals(outcome.modelId, challenger.modelId)
        assertEquals(1L, challenger.modelVersion)
        val file = assertNotNull(s.store.files[assertNotNull(ModelPaths.modelFile(host, challenger.modelId))])
        assertTrue(s.kernel.model.contentEquals(file))
        assertEquals(1, s.registryChanges())
        assertEquals(t0, s.state.lastStart)
        assertEquals(outcome, s.state.outcome)
        assertEquals(20_260_822L, s.state.seed)
        assertEquals(ENOUGH_ROWS, outcome.corpusRows)
        assertEquals(128, s.kernel.lastConfig?.size)
    }

    @Test
    fun a_kernel_refusal_stores_the_code_and_adds_nothing() = runTest {
        val kernel = FakeKernel().apply { refusal = KernelFailure.MODEL_REFUSED }
        val s = setup(kernel = kernel)

        val outcome = ran(s.worker.runIfDue())

        assertEquals(TrainingOutcomeKind.KERNEL_FAILED, outcome.kind)
        assertEquals(KernelFailure.MODEL_REFUSED.name, outcome.failureCode)
        assertEquals(outcome, s.state.outcome)
        assertTrue(s.store.modelFiles.isEmpty())
        assertEquals(0, s.registryChanges())
        assertTrue(s.errors.any { it.contains("MODEL_REFUSED") })
        // The run itself is in the run journal of the AIMI report, with its code and no model.
        val run = TrainingRunJournal.read(s.store, host).single()
        assertEquals(KernelFailure.MODEL_REFUSED.name, run.failureCode)
        assertNull(run.modelId)
    }

    @Test
    fun a_failed_start_is_stored_and_not_tried_again_the_same_day() = runTest {
        val kernel = FakeKernel().apply { startResult = KernelResult.Failed(KernelFailure.BUSY, "busy") }
        val s = setup(kernel = kernel)

        assertEquals(KernelFailure.BUSY.name, ran(s.worker.runIfDue()).failureCode)
        assertEquals(MlTrainingCheck.Skipped(MlTrainingSkip.NOT_DUE), s.worker.runIfDue())
        assertEquals(1, kernel.starts)
    }

    @Test
    fun a_run_is_due_again_after_24_hours() = runTest {
        val state = MemoryState().apply { lastStart = t0 - day + minute }
        val s = setup(state = state)

        assertEquals(MlTrainingCheck.Skipped(MlTrainingSkip.NOT_DUE), s.worker.runIfDue())
        assertEquals(0, s.kernel.starts)

        state.lastStart = t0 - day
        assertEquals(TrainingOutcomeKind.MODEL_ADDED, ran(s.worker.runIfDue()).kind)
        assertEquals(1, s.kernel.starts)
    }

    @Test
    fun only_one_run_at_a_time() = runTest {
        val kernel = FakeKernel().apply { gate = CompletableDeferred() }
        val s = setup(kernel = kernel)

        val first = async { s.worker.runIfDue() }
        runCurrent()
        assertEquals(1, kernel.starts)

        assertEquals(MlTrainingCheck.Skipped(MlTrainingSkip.ALREADY_RUNNING), s.worker.runIfDue())

        kernel.gate?.complete(Unit)
        assertEquals(TrainingOutcomeKind.MODEL_ADDED, ran(first.await()).kind)
        assertEquals(1, kernel.starts)
    }

    @Test
    fun plugin_off_does_nothing() = runTest {
        val s = setup(enabled = { false })

        assertEquals(MlTrainingCheck.Skipped(MlTrainingSkip.PLUGIN_OFF), s.worker.runIfDue())
        assertEquals(0, s.kernel.starts)
        assertEquals(0, s.samples.loads)
        assertEquals(0L, s.state.lastStart)
        assertNull(s.state.outcome)
    }

    @Test
    fun a_missing_kernel_does_nothing() = runTest {
        val s = setup(kernel = FakeKernel(available = false))

        assertEquals(MlTrainingCheck.Skipped(MlTrainingSkip.KERNEL_MISSING), s.worker.runIfDue())
        assertEquals(0, s.kernel.starts)
        assertEquals(0, s.samples.loads)
        assertEquals(0L, s.state.lastStart)
        assertNull(s.state.outcome)
    }

    @Test
    fun too_few_rows_never_call_the_kernel() = runTest {
        val s = setup(rows = rows(1_999))

        val outcome = ran(s.worker.runIfDue())

        assertEquals(TrainingOutcomeKind.NOT_ENOUGH_DATA, outcome.kind)
        assertEquals(1_999, outcome.corpusRows)
        assertEquals(0, s.kernel.starts)
        assertEquals(t0, s.state.lastStart)
    }

    @Test
    fun too_few_rows_say_why_rows_were_left_out() = runTest {
        val good = rows(1_500)
        // 600 more rows that a filter left out (F5, TDD not reliable), and 2 still pending.
        val tddFlagged = List(600) { i ->
            MlSampleRow(rowId = 10_000L + i, sample = sample(t0 - 60 * minute - (2_200 - i) * 5 * minute).copy(exclusionFlags = ExclusionFlags.F5_TDD))
        }
        val pending = List(2) { i -> MlSampleRow(rowId = 20_000L + i, sample = sample(t0 - 30 * minute + i * 5 * minute).copy(resolvedAtMs = null)) }
        val s = setup(rows = (tddFlagged + good + pending).sortedWith(compareBy({ it.sample.timestamp }, { it.rowId })))

        val outcome = ran(s.worker.runIfDue())

        assertEquals(TrainingOutcomeKind.NOT_ENOUGH_DATA, outcome.kind)
        assertEquals(1_500, outcome.corpusRows)
        assertTrue(outcome.detail.contains("Left out: TDD_NOT_RELIABLE=600 PENDING=2"), outcome.detail)
        // The reasons come before the split. `TrainingOutcomeText.cleanDetail` keeps the head of the
        // text, so the order is the order of usefulness: on a long run the split is what may be cut,
        // never the reasons, which are the answer to "why can I not train".
        assertTrue(outcome.detail.indexOf("Left out: ") < outcome.detail.indexOf("Split: "), outcome.detail)
    }

    /**
     * A run the engine refused carries the reasons too. They used to be written only on the path
     * that refused in Kotlin and in the start log, so the one run a person most needed to explain
     * stored the numbers of its refusal and not a word about the rows that never reached it.
     */
    @Test
    fun a_kernel_refusal_also_says_why_rows_were_left_out() = runTest {
        val tddFlagged = List(600) { i ->
            MlSampleRow(rowId = 10_000L + i, sample = sample(t0 - 60 * minute - (2_200 - i) * 5 * minute).copy(exclusionFlags = ExclusionFlags.F5_TDD))
        }
        val rows = (tddFlagged + rows(ENOUGH_ROWS)).sortedWith(compareBy({ it.sample.timestamp }, { it.rowId }))
        val s = setup(kernel = FakeKernel().apply { refusal = KernelFailure.INSUFFICIENT_DATA }, rows = rows)

        val outcome = ran(s.worker.runIfDue())

        assertEquals(TrainingOutcomeKind.KERNEL_FAILED, outcome.kind)
        assertTrue(outcome.detail.contains("Left out: TDD_NOT_RELIABLE=600"), outcome.detail)
    }

    @Test
    fun a_young_challenger_keeps_its_place() = runTest {
        val store = MemoryStore()
        val bytes = "synthetic-model-old".encodeToByteArray()
        val old = NewChallenger(
            modelId = "old", schemaId = AimiUamFeatureSchemaV1.SCHEMA_ID, headMode = HeadMode.RESIDUAL, modelVersion = 1,
            formatVersion = 1, trainingRunId = "run-old", datasetFingerprint = Sha256.fingerprint("corpus-old".encodeToByteArray()),
            artifactSha256 = Sha256.fingerprint(bytes), artifactSizeBytes = bytes.size.toLong(),
            blockMask = 0, stepsMissingPermille = 0,
        )
        val empty = assertNotNull(ModelRegistry.empty(host))
        store.putRegistry(assertIs<RegistryOutcome.Applied>(RegistryMachine.addChallenger(empty, old, t0 - 3 * day)).registry)
        val s = setup(store = store)

        assertEquals(MlTrainingCheck.Skipped(MlTrainingSkip.CHALLENGER_IN_EVALUATION), s.worker.runIfDue())
        assertEquals(0, s.kernel.starts)
        assertEquals(0L, s.state.lastStart)
    }

    @Test
    fun during_the_hold_the_registry_is_read_at_most_once_an_hour() = runTest {
        val store = MemoryStore()
        val bytes = "synthetic-model-old".encodeToByteArray()
        val old = NewChallenger(
            modelId = "old", schemaId = AimiUamFeatureSchemaV1.SCHEMA_ID, headMode = HeadMode.RESIDUAL, modelVersion = 1,
            formatVersion = 1, trainingRunId = "run-old", datasetFingerprint = Sha256.fingerprint("corpus-old".encodeToByteArray()),
            artifactSha256 = Sha256.fingerprint(bytes), artifactSizeBytes = bytes.size.toLong(),
            blockMask = 0, stepsMissingPermille = 0,
        )
        val empty = assertNotNull(ModelRegistry.empty(host))
        store.putRegistry(assertIs<RegistryOutcome.Applied>(RegistryMachine.addChallenger(empty, old, t0 - 3 * day)).registry)
        val s = setup(store = store)
        val held = MlTrainingCheck.Skipped(MlTrainingSkip.CHALLENGER_IN_EVALUATION)

        assertEquals(held, s.worker.runIfDue())
        val readsAfterFirstCheck = store.diskReads
        assertTrue(readsAfterFirstCheck > 0)

        // The next checks of the hour skip without touching the disk.
        testScheduler.advanceTimeBy(MlTrainingWorker.CHECK_EVERY_MS)
        assertEquals(held, s.worker.runIfDue())
        testScheduler.advanceTimeBy(MlTrainingWorker.HOLD_RECHECK_MS - MlTrainingWorker.CHECK_EVERY_MS - 1L)
        assertEquals(held, s.worker.runIfDue())
        assertEquals(readsAfterFirstCheck, store.diskReads)

        // One hour after the first check, the registry is read again.
        testScheduler.advanceTimeBy(1L)
        assertEquals(held, s.worker.runIfDue())
        assertTrue(store.diskReads > readsAfterFirstCheck)
        assertEquals(0, s.kernel.starts)
    }

    @Test
    fun a_model_file_that_cannot_be_written_leaves_the_registry_as_it_was() = runTest {
        val store = MemoryStore().apply { failWrites = true }
        val s = setup(store = store)

        val outcome = ran(s.worker.runIfDue())

        assertEquals(TrainingOutcomeKind.FILE_NOT_WRITTEN, outcome.kind)
        assertTrue(store.modelFiles.isEmpty())
        assertEquals(0, s.registryChanges())
    }

    @Test
    fun a_run_over_its_time_budget_is_asked_to_stop() = runTest {
        val kernel = FakeKernel().apply { runningPolls = Int.MAX_VALUE }
        val s = setup(kernel = kernel)

        val outcome = ran(s.worker.runIfDue())

        assertEquals(1, kernel.cancels)
        assertEquals(TrainingOutcomeKind.KERNEL_FAILED, outcome.kind)
        assertEquals(KernelFailure.BUDGET_EXCEEDED.name, outcome.failureCode)
        assertTrue(s.store.modelFiles.isEmpty())
    }

    @Test
    fun turning_the_plugin_off_during_the_run_cancels_it_and_adds_nothing() = runTest {
        var enabled = true
        val kernel = FakeKernel().apply { runningPolls = Int.MAX_VALUE }
        val s = setup(kernel = kernel, enabled = { enabled })

        val run = async { s.worker.runIfDue() }
        runCurrent()
        assertEquals(1, kernel.starts)
        enabled = false
        val outcome = ran(run.await())

        assertEquals(TrainingOutcomeKind.PLUGIN_TURNED_OFF, outcome.kind)
        assertEquals(1, kernel.cancels)
        assertEquals(0, kernel.collects)
        assertTrue(s.store.modelFiles.isEmpty())
        assertEquals(0, s.registryChanges())
        assertEquals(outcome, s.state.outcome)
    }

    @Test
    fun turning_the_plugin_off_after_the_run_writes_and_adds_nothing() = runTest {
        val kernel = FakeKernel()
        // Off as soon as the run was collected: before the model file is written.
        val s = setup(kernel = kernel, enabled = { kernel.collects == 0 })

        val outcome = ran(s.worker.runIfDue())

        assertEquals(TrainingOutcomeKind.PLUGIN_TURNED_OFF, outcome.kind)
        assertEquals(1, kernel.collects)
        assertTrue(s.store.modelFiles.isEmpty())
        assertEquals(0, s.registryChanges())
    }

    @Test
    fun pending_rows_are_left_out_of_the_aimi_corpus() = runTest {
        // The last 5 rows are pending: the tick is stored, its result is not known yet.
        val all = rows(20).mapIndexed { i, row -> if (i < 15) row else row.copy(sample = row.sample.copy(resolvedAtMs = null)) }
        val corpus = readAimiResidualCorpus(FakeSamples(all), NoRegimeEvents(), host, t0 - 30 * day, t0)

        assertEquals(15, corpus.labelledRows)
    }

    @Test
    fun the_corpus_is_read_page_by_page_and_gives_the_same_bytes_as_one_page() = runTest {
        // 25 AIMI rows and, in the middle, one row of another host: it starts a new regime.
        val aimi = rows(25)
        val other = MlSampleRow(rowId = 1_000L, sample = sample(aimi[12].sample.timestamp + minute).copy(hostId = "OPENAPS_SMB"))
        val samples = FakeSamples(aimi + other)
        val fromMs = t0 - 30 * day

        val paged = readAimiResidualCorpus(samples, NoRegimeEvents(), host, fromMs, t0, pageRows = 4)
        val pageReads = samples.pageReads
        val whole = readAimiResidualCorpus(samples, NoRegimeEvents(), host, fromMs, t0, pageRows = 1_000)

        assertEquals(7, pageReads)
        assertEquals(25, paged.labelledRows)
        assertEquals(25, whole.labelledRows)
        assertEquals(whole.bytes.toList(), paged.bytes.toList())
        // The same rows built at once, the old way: same buffer, rows_in_table counts every host.
        val regimes = hostRegimeIds(
            (aimi + other).map { MlSampleRegimeRow(it.rowId, it.sample.timestamp, it.sample.hostId, it.sample.baselineFormulaVersion, it.sample.provenance) },
            emptyList(),
            host,
        )
        val atOnce = AimiResidualCorpusBuilder.build(
            aimi.map { row -> assertNotNull(regimes.regimeOf(row.rowId)).let { row.toAimiResidualCorpusSample(it, regimes.isIncoherent(it)) } },
        )
        assertEquals(
            CorpusEncoder.encode(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.RESIDUAL, host, 26, atOnce.rows).toList(),
            paged.bytes.toList(),
        )
        assertEquals(setOf(0, 2), atOnce.rows.map { it.regimeId }.toSet())
        // Spec 7 D7-17: the rows before the host change are marked, the current rows are not.
        assertTrue(atOnce.rows.filter { it.regimeId == 0 }.all { it.markers and CorpusMarker.REGIME_INCOHERENT != 0 })
        assertTrue(atOnce.rows.filter { it.regimeId == 2 }.none { it.markers and CorpusMarker.REGIME_INCOHERENT != 0 })
        assertTrue(paged.rowIncoherent.count { it } > 0)
    }

    @Test
    fun a_store_that_gives_rows_out_of_order_is_refused() = runTest {
        val shuffled = object : MlSampleStore by FakeSamples(rows(10)) {
            override suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow> =
                rows(10).reversed()
        }

        assertFailsWith<IllegalStateException> { readAimiResidualCorpus(shuffled, NoRegimeEvents(), host, t0 - 30 * day, t0) }
    }

    @Test
    fun the_tick_posts_at_most_one_check_every_five_minutes() = runTest {
        val s = setup(kernel = FakeKernel(available = false))

        s.worker.onTick(t0)
        s.worker.onTick(t0 + minute)
        runCurrent()
        assertEquals(1, s.kernel.availabilityReads)

        s.worker.onTick(t0 + 5 * minute)
        runCurrent()
        assertEquals(2, s.kernel.availabilityReads)

        // Kernel missing: nothing is started or stored, whatever the number of checks.
        assertEquals(0, s.kernel.starts)
        assertNull(s.state.outcome)
    }

    @Test
    fun the_tick_starts_a_run_off_the_tick() = runTest {
        val s = setup()

        s.worker.onTick(t0)
        assertEquals(0, s.kernel.starts)
        testScheduler.advanceTimeBy(10_000L)
        runCurrent()

        assertEquals(TrainingOutcomeKind.MODEL_ADDED, s.state.outcome?.kind)
    }

    // ---- the split check, the training log and the "Train now" button ------------------------------

    @Test
    fun rows_of_the_last_7_days_only_are_not_enough_and_the_kernel_is_not_called() = runTest {
        // 2100 rows, one every 5 minutes: 7.3 days. Almost all of them are in the 7 days kept aside.
        val s = setup(rows = rows(2_100))

        val outcome = ran(s.worker.runIfDue())

        assertEquals(TrainingOutcomeKind.NOT_ENOUGH_DATA, outcome.kind)
        assertEquals(0, s.kernel.starts)
        val split = assertNotNull(MlTrainingWorker.parseSplit(outcome.detail), outcome.detail)
        assertTrue(split.trainRows < 1_500, outcome.detail)
        assertNotNull(split.readyAtMs)
        assertTrue(outcome.detail.contains("Left out: "), outcome.detail)
        assertEquals(1, split.regimeCount, outcome.detail)
    }

    /**
     * The corpus is written to the detail of every outcome of a run that read it, not only when the
     * data was too little: the screen says what the training learned from, and how many profiles the
     * window holds.
     */
    @Test
    fun the_corpus_is_stored_whatever_the_result() = runTest {
        val s = setup(rows = rows(2_100))
        val outcome = ran(s.worker.runIfDue())

        assertTrue(outcome.detail.contains(MlTrainingWorker.SPLIT_MARKER), outcome.detail)
        val split = assertNotNull(MlTrainingWorker.parseSplit(outcome.detail), outcome.detail)
        assertEquals(1, split.regimeCount)
        assertTrue(split.currentRegimeRows > 0, outcome.detail)
    }

    @Test
    fun train_now_does_not_wait_24_hours_but_keeps_the_other_rules() = runTest {
        val s = setup(rows = rows(2_100))
        ran(s.worker.runIfDue())
        assertEquals(MlTrainingCheck.Skipped(MlTrainingSkip.NOT_DUE), s.worker.runIfDue())

        assertIs<MlTrainingCheck.Ran>(s.worker.runNow())

        val off = setup(enabled = { false })
        assertEquals(MlTrainingCheck.Skipped(MlTrainingSkip.PLUGIN_OFF), off.worker.runNow())
        val noEngine = setup(kernel = FakeKernel(available = false))
        assertEquals(MlTrainingCheck.Skipped(MlTrainingSkip.KERNEL_MISSING), noEngine.worker.runNow())
    }

    @Test
    fun a_skip_goes_to_the_log_once_until_its_reason_changes() = runTest {
        val s = setup(rows = rows(2_100))
        ran(s.worker.runIfDue())
        s.worker.runIfDue()
        s.worker.runIfDue()
        s.worker.runIfDue()

        assertEquals(1, s.events.count { it.contains("No run: NOT_DUE") }, s.events.toString())
        assertTrue(s.events.any { it.startsWith("AIMI End: NOT_ENOUGH_DATA") }, s.events.toString())
        // A manual run always says why it did not start.
        val off = setup(enabled = { false })
        off.worker.runNow()
        off.worker.runNow()
        assertEquals(2, off.events.count { it.contains("No run: PLUGIN_OFF") }, off.events.toString())
    }

    @Test
    fun the_numbers_of_the_kernel_journal_are_stored_with_a_kernel_failure() = runTest {
        val kernel = FakeKernel().apply {
            refusal = KernelFailure.INSUFFICIENT_DATA
            journalText = """{"outcome":"DONNEES_INSUFFISANTES","outcome_detail":"train or validation set below the minimum",""" +
                """"rows_heldout_promotion":2020,"rows_train_pre_balance":680,"rows_val":170,"seed_trainer":"123"}"""
        }
        val s = setup(kernel = kernel)

        val outcome = ran(s.worker.runIfDue())

        assertEquals(TrainingOutcomeKind.KERNEL_FAILED, outcome.kind)
        assertTrue(
            outcome.detail.startsWith("Kernel: DONNEES_INSUFFISANTES (train or validation set below the minimum) heldout=2020 train=680 val=170"),
            outcome.detail
        )
        assertTrue(!outcome.detail.contains("seed"), outcome.detail)
        assertTrue(s.events.any { it.startsWith("AIMI Kernel: DONNEES_INSUFFISANTES") }, s.events.toString())
    }
}
