// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.aps.ml.MlValueState
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.inference.ValueModelInputPlan
import app.aaps.plugins.aimilearning.registry.DecisionBy
import app.aaps.plugins.aimilearning.registry.DecisionCode
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.HypoVetoSummary
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.ModelRegistryJson
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.aimilearning.registry.NewChallenger
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.registry.ShadowEvidence
import app.aaps.plugins.aimilearning.registry.StoreRead
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.tdd.TddFeatures
import app.aaps.plugins.ml.MlHistorySource
import app.aaps.plugins.ml.MlTickDecision
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.KernelFailure
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.kernel.ModelInfo
import app.aaps.plugins.ml.kernel.TrainRunId
import app.aaps.plugins.ml.kernel.TrainRunOutput
import app.aaps.plugins.ml.kernel.TrainStatus
import app.aaps.plugins.ml.serving.ActiveModelBinding
import app.aaps.plugins.ml.serving.BoundModel
import app.aaps.plugins.ml.serving.MlTickFacts
import app.aaps.plugins.ml.serving.ModelSnapshot
import app.aaps.plugins.ml.serving.RegistryStatus
import app.aaps.plugins.ml.serving.ServedModelHolder
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The AIMI VALUE path of the plugin (spec 7 section 2.1 and 2.2, D7-14), with a fake kernel and a
 * store in memory. Synthetic models and ticks only.
 */
class MlValuePathTest {

    private val day = 24L * 60L * 60L * 1000L
    private val t0 = 1_800_000_000_000L
    private val masked = ValueModelInputPlan.STEPS_MASKED_BIT

    // ---- fakes ------------------------------------------------------------------------------

    private class MemoryStore : ModelFileStore {
        val files = mutableMapOf<String, ByteArray>()
        var failReads = false
        var reads = 0
        var writes = 0

        /** Paths whose next read fails once (a passing storage error). */
        val failOnce = mutableSetOf<String>()

        /** Called before each read with its path (a test can change files there). */
        var onRead: ((String) -> Unit)? = null

        override fun read(path: String): StoreRead<ByteArray> {
            onRead?.invoke(path)
            reads++
            if (failReads) return StoreRead.Failed("read failed")
            if (failOnce.remove(path)) return StoreRead.Failed("read failed once")
            return files[path]?.let { StoreRead.Found(it.copyOf()) } ?: StoreRead.Missing
        }

        override fun writeAtomically(path: String, bytes: ByteArray): Boolean {
            writes++
            files[path] = bytes.copyOf()
            return true
        }

        override fun list(dir: String): StoreRead<List<String>> {
            if (failReads) return StoreRead.Failed("list failed")
            val inDir = files.keys.filter { it.startsWith("$dir/") }
            if (inDir.isEmpty()) return StoreRead.Missing
            return StoreRead.Found(inDir.map { it.removePrefix("$dir/") })
        }

        override fun delete(path: String): Boolean {
            files.remove(path)
            return true
        }
    }

    /** Answers per model id. The id is read back from the synthetic bytes. */
    private class FakeKernel : AimiMlKernel {
        val outputs = mutableMapOf<String, KernelResult<Float>>()
        val predictCalls = mutableListOf<String>()
        val infoCalls = mutableListOf<String>()
        val features = mutableListOf<FloatArray>()
        var infoChange: (ModelInfo) -> ModelInfo = { it }
        val infos = mutableMapOf<String, ModelInfo>()

        override val isAvailable = true

        private fun idOf(bytes: ByteArray) = bytes.decodeToString().removePrefix("synthetic-model-")

        override fun predictValue(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> {
            val id = idOf(modelBytes)
            predictCalls += id
            this.features += features
            return outputs[id] ?: KernelResult.Ok(0.5f)
        }

        override fun readModelInfo(modelBytes: ByteArray, hostId: String): KernelResult<ModelInfo> {
            val id = idOf(modelBytes)
            infoCalls += id
            val info = infos[id] ?: return KernelResult.Failed(KernelFailure.INVALID_ARGUMENT, "unknown file")
            return KernelResult.Ok(infoChange(info))
        }

        override fun predictResidual(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> = no()
        override fun trainStart(corpus: ByteArray, config: ByteArray): KernelResult<TrainRunId> = no()
        override fun trainStatus(runId: TrainRunId): KernelResult<TrainStatus> = no()
        override fun trainCollect(runId: TrainRunId): KernelResult<TrainRunOutput> = no()
        override fun trainCancel(runId: TrainRunId): KernelResult<Unit> = no()
        private fun no() = KernelResult.Failed(KernelFailure.NOT_IMPLEMENTED, "not used here")
    }

    private class FakeFacts(var tdd: TddFeatures? = TddFeatures(1.7, 1.7, 1.7, 1.7)) : MlTickFacts {
        var ticks = 0
        override fun onTick(nowMs: Long) {
            ticks++
        }

        override fun tddAt(tickMs: Long): TddFeatures? = tdd
        override fun lastCarbAgeMinAt(tickMs: Long): Int? = null
    }

    private class FakeBinding(var record: BoundModel? = null) : ActiveModelBinding {
        override fun read(): BoundModel? = record
        override fun write(model: BoundModel?) {
            record = model
        }
    }

    /** Glucose readings in memory; the window of each read is kept. */
    private class FakeHistory : MlHistorySource {
        val glucose = mutableListOf<GlucoseEntry>()
        val windows = mutableListOf<HistoryWindow>()
        override suspend fun load(window: HistoryWindow): TreatmentHistory {
            windows += window
            return TreatmentHistory(glucose = glucose.filter { it.timestamp in window.recentFromMs..window.toMs })
        }
    }

    // ---- registry fixtures --------------------------------------------------------------------

    private fun bytesOf(id: String) = "synthetic-model-$id".encodeToByteArray()

    private fun challenger(id: String, blockMask: Int, permille: Int): NewChallenger {
        val bytes = bytesOf(id)
        return NewChallenger(
            modelId = id,
            schemaId = AimiUamFeatureSchemaV1.SCHEMA_ID,
            headMode = HeadMode.VALUE,
            modelVersion = 1,
            formatVersion = 1,
            trainingRunId = "run-$id",
            datasetFingerprint = Sha256.fingerprint("corpus-$id".encodeToByteArray()),
            artifactSha256 = Sha256.fingerprint(bytes),
            artifactSizeBytes = bytes.size.toLong(),
            blockMask = blockMask,
            stepsMissingPermille = permille,
        )
    }

    private fun infoOf(c: NewChallenger) = ModelInfo(
        hostId = HostModelKind.HOST_AIMI,
        headMode = HeadMode.VALUE,
        schemaId = c.schemaId,
        featureCount = AimiUamFeatureSchemaV1.FEATURE_COUNT,
        modelVersion = c.modelVersion,
        formatVersion = c.formatVersion,
        trainingRunId = c.trainingRunId,
        datasetFingerprint = c.datasetFingerprint,
        artifactSha256 = c.artifactSha256,
        artifactSizeBytes = c.artifactSizeBytes,
        blockMask = c.blockMask,
        stepsMissingPermille = c.stepsMissingPermille,
    )

    private fun applied(o: RegistryOutcome) = assertIs<RegistryOutcome.Applied>(o).registry

    private fun add(r: ModelRegistry, c: NewChallenger, now: Long, kernel: FakeKernel, store: MemoryStore): ModelRegistry {
        kernel.infos[c.modelId] = infoOf(c)
        store.files["AIMI/${c.modelId}.aimi"] = bytesOf(c.modelId)
        return applied(RegistryMachine.addChallenger(r, c, now))
    }

    private fun activate(r: ModelRegistry, c: NewChallenger, start: Long, kernel: FakeKernel, store: MemoryStore): ModelRegistry {
        var reg = add(r, c, start, kernel, store)
        val end = start + 14 * day
        val evidence = ShadowEvidence(
            fromMs = start, toMs = end, predictions = 4_000, modelMaeU = 0.20, uamModelMaeU = 0.25,
            hypo = HypoVetoSummary(hypoSetTicks = 12, vetoEvents = 0, maxExcessU = 0.01, worstTickMs = start + day),
            recordedAtMs = end,
        )
        reg = applied(RegistryMachine.recordShadowEvidence(reg, c.modelId, evidence, end))
        reg = applied(RegistryMachine.promoteToReady(reg, c.modelId, end))
        return applied(RegistryMachine.activateByUser(reg, c.modelId, c.artifactSha256, c.artifactSizeBytes, end))
    }

    private fun MemoryStore.putRegistry(r: ModelRegistry) {
        files["AIMI/model_registry.json"] = ModelRegistryJson.encode(r).encodeToByteArray()
    }

    private fun MemoryStore.registry(): ModelRegistry =
        assertNotNull(ModelRegistryJson.decode(files["AIMI/model_registry.json"]!!.decodeToString()))

    private fun empty() = ModelRegistry.empty(HostModelKind.HOST_AIMI)!!

    // ---- the path ------------------------------------------------------------------------------

    private fun request(
        timestamp: Long,
        maxSmb: Double? = 1.0,
        stepsAvailable: Boolean = false,
        host: String = HostModelKind.HOST_AIMI,
    ) = MlSmbRequest(
        hostId = host, hostBaselineVersion = 3, timestamp = timestamp, bgMgdl = 150.0, bgTimestamp = timestamp,
        deltaMgdl5m = 2.0, shortAvgDeltaMgdl5m = 1.5, longAvgDeltaMgdl5m = 1.0, iobU = 1.2, cobG = 0.0,
        targetBgMgdl = 100.0, sensUsedMgdlPerU = 45.0, sensitivityRatio = 1.0, profileIsfMgdlPerU = 50.0,
        profileIcGPerU = 10.0, profileBasalUPerH = 0.8, insulinEndHours = 5.0, baselineSmbU = 0.3,
        eventualBgMgdl = 160.0, predBg30Mgdl = 155.0, predCurve = null, maxIobU = 6.0, smbIntervalMin = 3,
        stepsAvailable = stepsAvailable, mealSignalAgeMin = 120, headMode = MlHeadMode.VALUE, maxSmbU = maxSmb,
    )

    private class Setup(
        val path: MlValuePath,
        val holder: MlValueModelHolder,
        val kernel: FakeKernel,
        val store: MemoryStore,
        val facts: FakeFacts,
        val binding: FakeBinding,
        val history: FakeHistory,
    )

    private var clock = t0 + 60 * day

    private fun TestScope.setup(
        kernel: FakeKernel = FakeKernel(),
        store: MemoryStore = MemoryStore(),
        switchOn: () -> Boolean = { true },
    ): Setup {
        val facts = FakeFacts()
        val binding = FakeBinding()
        val history = FakeHistory()
        val holder = MlValueModelHolder(
            store = { store }, kernel = { kernel }, binding = binding, history = history, scope = backgroundScope,
            now = { clock }, log = {}, logError = {},
        )
        val path = MlValuePath(holder, facts, isInferenceOn = switchOn, timeZone = { TimeZone.UTC }, log = {})
        return Setup(path, holder, kernel, store, facts, binding, history)
    }

    /** First tick posts the load (no model yet), the load runs, then the tick under test. */
    private fun TestScope.loadThenAnswer(s: Setup, request: MlSmbRequest = request(clock)): MlValuePath.Answer {
        val first = s.path.answer(request(clock - 5 * 60_000L), clock - 5 * 60_000L)
        assertNull(first.value) // one tick of delay: the files are read off the tick
        runCurrent()
        return s.path.answer(request, clock)
    }

    /** A registry with only a SHADOW model [id] (masked steps block). */
    private fun shadowOnly(s: Setup, id: String = "s1", blockMask: Int = masked, permille: Int = 0) {
        s.store.putRegistry(add(empty(), challenger(id, blockMask, permille), t0, s.kernel, s.store))
    }

    /**
     * m1 turned on, then m2 turned on: m2 ACTIVE, m1 RETIRED (a valid rollback target). m2 is the
     * model turned on on this phone, unless [bind] is false.
     */
    private fun twoActivated(s: Setup, bind: Boolean = true) {
        val r1 = activate(empty(), challenger("m1", masked, 0), t0, s.kernel, s.store)
        s.store.putRegistry(activate(r1, challenger("m2", masked, 0), t0 + 30 * day, s.kernel, s.store))
        if (bind) s.binding.record = BoundModel("m2", Sha256.fingerprint(bytesOf("m2")))
    }

    // ---- tests ---------------------------------------------------------------------------------

    @Test
    fun no_registry_gives_null_and_the_baseline_decision() = runTest {
        val s = setup()
        val answer = loadThenAnswer(s)
        assertNull(answer.value)
        assertEquals(MlSample.Phase.BASELINE, answer.decision.phase)
        assertEquals(MlSample.DecisionOrigin.BASELINE, answer.decision.decisionOrigin)
        assertNull(answer.decision.pluginValueU)
        assertEquals("no_model:NO_MODEL", s.path.lastOutcome())
        assertTrue(s.kernel.predictCalls.isEmpty())
    }

    @Test
    fun shadow_model_answers_in_state_shadow_and_is_recorded() = runTest {
        val s = setup()
        shadowOnly(s)
        s.kernel.outputs["s1"] = KernelResult.Ok(0.42f)
        val answer = loadThenAnswer(s)
        val value = assertNotNull(answer.value)
        assertEquals(MlValueState.SHADOW, value.state)
        assertEquals("s1", value.modelId)
        assertEquals(0.42, value.valueU, 1e-6)
        assertEquals(MlSample.Phase.SHADOW, answer.decision.phase)
        assertEquals(MlSample.DecisionOrigin.SHADOW_BASELINE, answer.decision.decisionOrigin)
        assertEquals(0.42, answer.decision.pluginValueU!!, 1e-6)
        assertEquals(0.42, answer.decision.predictedShadowU!!, 1e-6)
        assertEquals("s1", answer.decision.shadowModelId)
        assertNull(answer.decision.activeModelId)
        assertNull(answer.decision.predictedActiveU)
        assertEquals(listOf("s1"), s.kernel.infoCalls)
        assertEquals(AimiUamFeatureSchemaV1.FEATURE_COUNT, s.kernel.features.single().size)
    }

    @Test
    fun active_model_answers_with_a_capped_value_and_origin_ml() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Ok(0.6f)
        val answer = loadThenAnswer(s, request(clock, maxSmb = 1.0))
        val value = assertNotNull(answer.value)
        assertEquals(MlValueState.ACTIVE, value.state)
        assertEquals("m2", value.modelId)
        assertEquals(0.6, value.valueU, 1e-6)
        assertEquals(MlSample.Phase.ACTIVE, answer.decision.phase)
        assertEquals(MlSample.DecisionOrigin.ML, answer.decision.decisionOrigin)
        assertEquals("m2", answer.decision.activeModelId)
        assertEquals(0.6, answer.decision.predictedActiveU!!, 1e-6)
        assertEquals(0.6, answer.decision.pluginValueU!!, 1e-6)
    }

    @Test
    fun negative_raw_output_becomes_zero() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Ok(-0.3f)
        val answer = loadThenAnswer(s)
        assertEquals(0.0, assertNotNull(answer.value).valueU)
        assertEquals(0.0, answer.decision.predictedActiveU)
    }

    @Test
    fun output_above_max_smb_becomes_max_smb() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Ok(3.5f)
        val answer = loadThenAnswer(s, request(clock, maxSmb = 0.8))
        assertEquals(0.8, assertNotNull(answer.value).valueU)
    }

    @Test
    fun unknown_max_smb_gives_null() = runTest {
        val s = setup()
        twoActivated(s)
        val answer = loadThenAnswer(s, request(clock, maxSmb = null))
        assertNull(answer.value)
        assertEquals(MlSample.DecisionOrigin.BASELINE, answer.decision.decisionOrigin)
        assertEquals(MlValuePath.OUTCOME_MAX_SMB_UNKNOWN, s.path.lastOutcome())
    }

    @Test
    fun nan_from_the_active_model_gives_null_then_quarantine_and_rollback() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Failed(KernelFailure.NUMERIC_FAILURE, "output is NaN")
        s.kernel.outputs["m1"] = KernelResult.Ok(0.25f)
        val answer = loadThenAnswer(s)
        assertNull(answer.value)
        assertEquals(MlValuePath.OUTCOME_NON_FINITE, s.path.lastOutcome())
        assertEquals(MlSample.Phase.ACTIVE, answer.decision.phase)
        assertEquals(MlSample.DecisionOrigin.BASELINE, answer.decision.decisionOrigin)
        assertNull(answer.decision.activeModelId)

        runCurrent() // the registry action runs off the tick
        val registry = s.store.registry()
        val m2 = registry.byId("m2")!!
        assertEquals(ModelState.QUARANTINED, m2.state)
        assertEquals(DecisionCode.QUARANTINE_NONFINITE_PROD, m2.decisionCode)
        val m1 = assertNotNull(registry.active)
        assertEquals("m1", m1.modelId)
        assertEquals(DecisionCode.ROLLBACK_AUTO, m1.decisionCode)
        assertEquals(DecisionBy.AUTO, m1.decisionBy)
        // The model turned on here was m2: the record follows the rollback.
        assertEquals(BoundModel("m1", Sha256.fingerprint(bytesOf("m1"))), s.binding.record)

        clock += 5 * 60_000L
        val next = s.path.answer(request(clock), clock)
        assertEquals("m1", assertNotNull(next.value).modelId)
        assertEquals(0.25, next.value!!.valueU, 1e-6)
    }

    @Test
    fun an_infinite_ok_value_is_treated_as_non_finite() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Ok(Float.POSITIVE_INFINITY)
        assertNull(loadThenAnswer(s).value)
        runCurrent()
        assertEquals(ModelState.QUARANTINED, s.store.registry().byId("m2")!!.state)
    }

    @Test
    fun the_stopped_model_is_never_used_again_even_before_the_registry_is_written() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Failed(KernelFailure.NUMERIC_FAILURE, "NaN")
        assertNull(loadThenAnswer(s).value)
        // No runCurrent: the registry job has not run yet. The next tick must not call m2.
        s.kernel.predictCalls.clear()
        clock += 5 * 60_000L
        assertNull(s.path.answer(request(clock), clock).value)
        assertTrue("m2" !in s.kernel.predictCalls)
    }

    @Test
    fun a_file_plan_that_is_not_valid_gives_null() = runTest {
        val s = setup()
        shadowOnly(s)
        // The file says "steps kept, gate not passed": not a valid plan, and not what the registry knows.
        s.kernel.infoChange = { it.copy(blockMask = 0) }
        val answer = loadThenAnswer(s)
        assertNull(answer.value)
        assertEquals("no_model:NOT_VERIFIED", s.path.lastOutcome())
        assertTrue(s.kernel.predictCalls.isEmpty())
    }

    @Test
    fun steps_fallback_gives_null_and_records_its_reason() = runTest {
        val s = setup()
        // Steps block kept, only 1 % of the training rows had no steps, and this tick has none.
        shadowOnly(s, blockMask = ValueModelInputPlan.STEPS_KEPT_GATE_PASSED_BIT, permille = 10)
        val answer = loadThenAnswer(s, request(clock, stepsAvailable = false))
        assertNull(answer.value)
        assertEquals("fallback:STEPS_MISSING_RARE_IN_TRAINING", s.path.lastOutcome())
        assertEquals(1L, s.path.outcomeCounts()["fallback:STEPS_MISSING_RARE_IN_TRAINING"])
        assertEquals(MlSample.Phase.SHADOW, answer.decision.phase)
        assertNull(answer.decision.pluginValueU)
        assertTrue(s.kernel.predictCalls.isEmpty())
    }

    @Test
    fun missing_tdd_falls_back_on_a_required_feature() = runTest {
        val s = setup()
        shadowOnly(s)
        s.facts.tdd = null
        assertNull(loadThenAnswer(s).value)
        assertEquals("fallback:REQUIRED_FEATURE_MISSING:10", s.path.lastOutcome())
    }

    @Test
    fun switch_off_never_calls_the_kernel_nor_reads_a_file() = runTest {
        val s = setup(switchOn = { false })
        twoActivated(s)
        val readsBefore = s.store.reads
        val answer = loadThenAnswer(s)
        assertNull(answer.value)
        assertEquals(MlTickDecision.BASELINE, answer.decision)
        assertEquals(MlValuePath.OUTCOME_SWITCH_OFF, s.path.lastOutcome())
        runCurrent()
        assertTrue(s.kernel.predictCalls.isEmpty())
        assertTrue(s.kernel.infoCalls.isEmpty())
        assertEquals(readsBefore, s.store.reads)
        assertEquals(0, s.facts.ticks)
    }

    @Test
    fun another_host_is_never_served() = runTest {
        val s = setup()
        twoActivated(s)
        runCurrent()
        val answer = s.path.answer(request(clock, host = HostModelKind.HOST_OPENAPS_SMB), clock)
        assertNull(answer.value)
        assertTrue(s.kernel.predictCalls.isEmpty())
    }

    @Test
    fun store_failed_gives_null_and_the_registry_is_never_written() = runTest {
        val s = setup()
        twoActivated(s)
        val before = s.store.files["AIMI/model_registry.json"]!!.copyOf()
        s.store.failReads = true
        s.kernel.outputs["m2"] = KernelResult.Failed(KernelFailure.NUMERIC_FAILURE, "NaN")
        val answer = loadThenAnswer(s)
        assertNull(answer.value)
        assertEquals("no_model:NO_REGISTRY", s.path.lastOutcome())
        runCurrent()
        assertEquals(0, s.store.writes)
        assertTrue(before.contentEquals(s.store.files["AIMI/model_registry.json"]!!))
        assertTrue(s.kernel.predictCalls.isEmpty())
    }

    @Test
    fun a_changed_model_file_is_quarantined_and_the_previous_model_comes_back() = runTest {
        val s = setup()
        twoActivated(s)
        s.store.files["AIMI/m2.aimi"] = "synthetic-model-m2-changed".encodeToByteArray()
        s.kernel.outputs["m1"] = KernelResult.Ok(0.3f)
        val answer = loadThenAnswer(s)
        val registry = s.store.registry()
        assertEquals(ModelState.QUARANTINED, registry.byId("m2")!!.state)
        assertEquals(DecisionCode.QUARANTINE_HASH, registry.byId("m2")!!.decisionCode)
        assertEquals("m1", registry.active!!.modelId)
        assertEquals("m1", assertNotNull(answer.value).modelId)
        assertTrue("m2" !in s.kernel.predictCalls)
    }

    @Test
    fun the_kernel_reads_a_file_only_once() = runTest {
        val s = setup()
        shadowOnly(s)
        loadThenAnswer(s)
        s.holder.registryChanged()
        clock += 5 * 60_000L
        s.path.answer(request(clock), clock)
        runCurrent()
        clock += 5 * 60_000L
        assertNotNull(s.path.answer(request(clock), clock).value)
        assertEquals(listOf("s1"), s.kernel.infoCalls)
    }

    // ---- S1: what is in memory is never older than allowed ---------------------------------------

    @Test
    fun switch_off_then_on_with_a_changed_registry_never_doses_with_the_old_model() = runTest {
        var on = true
        val s = setup(switchOn = { on })
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Ok(0.6f)
        assertEquals("m2", assertNotNull(loadThenAnswer(s).value).modelId)

        on = false
        clock += 5 * 60_000L
        assertNull(s.path.answer(request(clock), clock).value)
        runCurrent()
        // While the switch is off, the user turns the ML off: no ACTIVE model any more.
        s.store.putRegistry(applied(RegistryMachine.deactivate(s.store.registry(), DecisionBy.USER, clock)))

        on = true
        s.kernel.predictCalls.clear()
        clock += 60_000L
        val first = s.path.answer(request(clock), clock)
        assertNull(first.value)
        assertTrue(s.kernel.predictCalls.isEmpty())
        runCurrent()
        clock += 60_000L
        assertNull(s.path.answer(request(clock), clock).value)
        assertEquals("no_model:NO_MODEL", s.path.lastOutcome())
        assertTrue(s.kernel.predictCalls.isEmpty())
    }

    @Test
    fun a_stuck_worker_stops_the_active_model_after_the_age_limit() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Ok(0.6f)
        assertNotNull(loadThenAnswer(s).value)
        // No runCurrent from here: the worker never runs again, so the registry is never read again.
        clock += 5 * 60_000L
        assertNotNull(s.path.answer(request(clock), clock).value)
        clock += 4 * 60_000L
        assertNotNull(s.path.answer(request(clock), clock).value)
        clock += 60_000L
        val stale = s.path.answer(request(clock), clock)
        assertNull(stale.value)
        assertEquals(MlSample.DecisionOrigin.BASELINE, stale.decision.decisionOrigin)
        assertEquals(MlValuePath.OUTCOME_ACTIVE_BLOCKED + ModelSnapshot.BLOCK_STALE, s.path.lastOutcome())
        // The worker runs again: a good read brings the model back.
        runCurrent()
        clock += 60_000L
        assertEquals("m2", assertNotNull(s.path.answer(request(clock), clock).value).modelId)
    }

    // ---- S2: live hypo veto -----------------------------------------------------------------------

    /** m2 ACTIVE gives [m2Output] on one tick (UAM model baseline 0.3 U, maxSMB 1 U). Returns the tick time. */
    private fun TestScope.oneActiveTick(s: Setup, m2Output: Float): Long {
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Ok(m2Output)
        s.kernel.outputs["m1"] = KernelResult.Ok(0.25f)
        assertEquals("m2", assertNotNull(loadThenAnswer(s).value).modelId)
        assertEquals(1, s.holder.pendingVetoTicks())
        return clock
    }

    /** Moves the clock to [timeMs], ticks, and lets the worker run (registry check, then the veto). */
    private fun TestScope.checkAt(s: Setup, timeMs: Long) {
        clock = timeMs
        s.path.answer(request(clock), clock)
        runCurrent()
    }

    private fun glucoseAt(s: Setup, timeMs: Long, mgdl: Double) {
        s.history.glucose += GlucoseEntry(timeMs, mgdl)
    }

    @Test
    fun live_hypo_veto_stops_the_active_model_and_restores_the_previous_one() = runTest {
        val s = setup()
        val tick = oneActiveTick(s, 0.6f)
        glucoseAt(s, tick + 30 * 60_000L, 65.0)
        checkAt(s, tick + 61 * 60_000L)

        val registry = s.store.registry()
        val m2 = registry.byId("m2")!!
        assertEquals(ModelState.RETIRED, m2.state)
        assertEquals(DecisionCode.BASELINE_ONLY_AUDIT, m2.decisionCode)
        assertEquals(DecisionBy.VETO, m2.decisionBy)
        assertNotNull(m2.safetyStoppedAtMs)
        val m1 = assertNotNull(registry.active)
        assertEquals("m1", m1.modelId)
        assertEquals(DecisionCode.ROLLBACK_AUTO, m1.decisionCode)
        assertEquals(BoundModel("m1", Sha256.fingerprint(bytesOf("m1"))), s.binding.record)
        assertEquals(0, s.holder.pendingVetoTicks())

        s.kernel.predictCalls.clear()
        clock += 60_000L
        val next = s.path.answer(request(clock), clock)
        assertEquals("m1", assertNotNull(next.value).modelId)
        assertEquals(0.25, next.value!!.valueU, 1e-6)
        assertTrue("m2" !in s.kernel.predictCalls)
    }

    @Test
    fun bg_72_after_the_tick_is_no_veto() = runTest {
        val s = setup()
        val tick = oneActiveTick(s, 0.6f)
        glucoseAt(s, tick + 30 * 60_000L, 72.0)
        checkAt(s, tick + 61 * 60_000L)
        assertEquals("m2", s.store.registry().active!!.modelId)
        // Kept a little longer for late readings, then dropped.
        assertEquals(1, s.holder.pendingVetoTicks())
        checkAt(s, tick + 76 * 60_000L)
        assertEquals(0, s.holder.pendingVetoTicks())
        assertEquals("m2", s.store.registry().active!!.modelId)
        assertEquals(BoundModel("m2", Sha256.fingerprint(bytesOf("m2"))), s.binding.record)
    }

    @Test
    fun an_excess_of_one_hundredth_of_a_unit_is_no_veto() = runTest {
        val s = setup()
        // 0.31 U against a UAM model value of 0.30 U.
        val tick = oneActiveTick(s, 0.31f)
        glucoseAt(s, tick + 30 * 60_000L, 60.0)
        checkAt(s, tick + 61 * 60_000L)
        assertEquals("m2", s.store.registry().active!!.modelId)
    }

    @Test
    fun a_tick_whose_hour_is_not_over_waits() = runTest {
        val s = setup()
        val tick = oneActiveTick(s, 0.6f)
        glucoseAt(s, tick + 20 * 60_000L, 65.0)
        checkAt(s, tick + 30 * 60_000L)
        assertEquals("m2", s.store.registry().active!!.modelId)
        assertEquals(1, s.holder.pendingVetoTicks())
        assertTrue(s.history.windows.isEmpty())
        checkAt(s, tick + 61 * 60_000L)
        assertEquals("m1", s.store.registry().active!!.modelId)
    }

    @Test
    fun a_low_before_the_tick_or_after_the_hour_is_no_veto() = runTest {
        val s = setup()
        val tick = oneActiveTick(s, 0.6f)
        glucoseAt(s, tick, 60.0)
        glucoseAt(s, tick + 61 * 60_000L, 60.0)
        checkAt(s, tick + 62 * 60_000L)
        assertEquals("m2", s.store.registry().active!!.modelId)
    }

    @Test
    fun the_live_veto_still_runs_after_the_switch_is_turned_off() = runTest {
        var on = true
        val s = setup(switchOn = { on })
        val tick = oneActiveTick(s, 0.6f)
        on = false
        glucoseAt(s, tick + 30 * 60_000L, 65.0)
        checkAt(s, tick + 61 * 60_000L)
        val registry = s.store.registry()
        assertEquals(DecisionCode.BASELINE_ONLY_AUDIT, registry.byId("m2")!!.decisionCode)
        assertEquals("m1", registry.active!!.modelId)
    }

    // ---- S3: only the model turned on on this phone doses ------------------------------------------

    @Test
    fun an_active_model_not_turned_on_here_never_doses() = runTest {
        val s = setup()
        twoActivated(s, bind = false)
        val answer = loadThenAnswer(s)
        assertNull(answer.value)
        assertEquals(MlSample.DecisionOrigin.BASELINE, answer.decision.decisionOrigin)
        assertEquals(MlValuePath.OUTCOME_ACTIVE_BLOCKED + ModelSnapshot.BLOCK_NOT_BOUND, s.path.lastOutcome())
        assertTrue("m2" !in s.kernel.predictCalls)
        assertEquals(0, s.holder.pendingVetoTicks())
    }

    @Test
    fun a_record_with_another_fingerprint_never_doses() = runTest {
        val s = setup()
        twoActivated(s, bind = false)
        s.binding.record = BoundModel("m2", Sha256.fingerprint(bytesOf("m2-from-another-phone")))
        assertNull(loadThenAnswer(s).value)
        assertTrue("m2" !in s.kernel.predictCalls)
    }

    @Test
    fun a_rollback_on_a_registry_not_turned_on_here_does_not_turn_a_model_on() = runTest {
        val s = setup()
        twoActivated(s, bind = false)
        s.store.files["AIMI/m2.aimi"] = "synthetic-model-m2-changed".encodeToByteArray()
        assertNull(loadThenAnswer(s).value)
        // The safety action itself is written ...
        assertEquals("m1", s.store.registry().active!!.modelId)
        // ... but the restored model was never turned on here: no record, no dose.
        assertNull(s.binding.record)
        assertTrue(s.kernel.predictCalls.isEmpty())
    }

    // ---- S4: a passing read failure stops nothing -------------------------------------------------

    @Test
    fun a_passing_read_failure_of_a_model_file_stops_nothing_and_is_tried_again() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Ok(0.6f)
        s.store.failOnce += "AIMI/m2.aimi"
        assertNull(loadThenAnswer(s).value)
        assertEquals(0, s.store.writes)
        assertEquals(ModelState.ACTIVE, s.store.registry().byId("m2")!!.state)
        // Next check: the registry did not change, but the file is read again and served.
        clock += 5 * 60_000L
        s.path.answer(request(clock), clock)
        runCurrent()
        clock += 60_000L
        assertEquals("m2", assertNotNull(s.path.answer(request(clock), clock).value).modelId)
        assertEquals(0, s.store.writes)
    }

    @Test
    fun a_missing_model_file_is_tried_again_at_the_next_check() = runTest {
        val s = setup()
        twoActivated(s)
        val file = s.store.files.remove("AIMI/m2.aimi")!!
        assertNull(loadThenAnswer(s).value)
        assertEquals(0, s.store.writes)
        s.store.files["AIMI/m2.aimi"] = file
        clock += 5 * 60_000L
        s.path.answer(request(clock), clock)
        runCurrent()
        clock += 60_000L
        assertEquals("m2", assertNotNull(s.path.answer(request(clock), clock).value).modelId)
    }

    // ---- S5: registry writes are a compare and swap ----------------------------------------------

    @Test
    fun a_safety_write_refused_because_of_another_writer_is_read_and_decided_again() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Failed(KernelFailure.NUMERIC_FAILURE, "NaN")
        assertNull(loadThenAnswer(s).value)
        // Another writer adds a challenger after our registry read, before our write.
        var changed = false
        s.store.onRead = { path ->
            if (path == "AIMI/m1.aimi" && !changed) {
                changed = true
                s.store.putRegistry(add(s.store.registry(), challenger("c3", masked, 0), clock, s.kernel, s.store))
            }
        }
        runCurrent()
        assertTrue(changed)
        val registry = s.store.registry()
        assertEquals(DecisionCode.QUARANTINE_NONFINITE_PROD, registry.byId("m2")!!.decisionCode)
        assertEquals("m1", registry.active!!.modelId)
        // The change of the other writer is kept.
        assertEquals(ModelState.SHADOW, registry.byId("c3")!!.state)
        assertFalse(s.store.writes > 1)
    }

    // ---- status screen ---------------------------------------------------------------------------

    @Test
    fun status_read_with_switch_off_reads_the_file_and_changes_nothing() = runTest {
        val s = setup(switchOn = { false })
        twoActivated(s)
        val writesBefore = s.store.writes
        val status = assertIs<RegistryStatus.Known>(s.holder.readForStatus(clock))
        assertTrue(status.activeBound)
        // Read from the file: bound, but never said to be served.
        assertFalse(status.activeServed)
        assertEquals("m2", status.registry.active?.modelId)
        assertEquals(writesBefore, s.store.writes)
        // The tick still sees no model: the status read did not fill the holder.
        assertNull(s.holder.snapshot().registry)
        assertTrue(s.holder.kernelAvailable())
    }

    @Test
    fun status_read_after_a_fresh_load_comes_from_memory() = runTest {
        val s = setup()
        shadowOnly(s)
        s.kernel.outputs["s1"] = KernelResult.Ok(0.1f)
        loadThenAnswer(s)
        val readsBefore = s.store.reads
        val status = assertIs<RegistryStatus.Known>(s.holder.readForStatus(clock))
        assertFalse(status.activeBound)
        assertFalse(status.activeServed)
        assertEquals(ModelState.SHADOW, status.registry.byId("s1")?.state)
        assertEquals(readsBefore, s.store.reads)
    }

    @Test
    fun status_read_says_served_when_the_tick_would_use_the_active_model() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.outputs["m2"] = KernelResult.Ok(0.6f)
        val answer = loadThenAnswer(s, request(clock, maxSmb = 1.0))
        assertEquals(MlValueState.ACTIVE, assertNotNull(answer.value).state)
        val status = assertIs<RegistryStatus.Known>(s.holder.readForStatus(clock))
        assertTrue(status.activeBound)
        assertTrue(status.activeServed)
        // Ten minutes later the read is stale: the tick would block the model, so the screen must not say served.
        val stale = assertIs<RegistryStatus.Known>(s.holder.readForStatus(clock + ServedModelHolder.ACTIVE_MAX_AGE_MS))
        assertFalse(stale.activeServed)
    }

    @Test
    fun status_read_does_not_say_served_for_an_active_model_not_turned_on_here() = runTest {
        val s = setup()
        twoActivated(s, bind = false)
        s.kernel.outputs["m2"] = KernelResult.Ok(0.6f)
        loadThenAnswer(s, request(clock, maxSmb = 1.0))
        val status = assertIs<RegistryStatus.Known>(s.holder.readForStatus(clock))
        assertFalse(status.activeBound)
        assertFalse(status.activeServed)
    }

    @Test
    fun status_read_after_a_stale_load_reads_the_file_again() = runTest {
        val s = setup()
        shadowOnly(s)
        loadThenAnswer(s)
        val readsBefore = s.store.reads
        val status = assertIs<RegistryStatus.Known>(s.holder.readForStatus(clock + ServedModelHolder.ACTIVE_MAX_AGE_MS))
        assertTrue(s.store.reads > readsBefore)
        assertFalse(status.activeServed)
    }

    @Test
    fun status_read_of_a_missing_registry_is_an_empty_list() = runTest {
        val s = setup(switchOn = { false })
        val status = assertIs<RegistryStatus.Known>(s.holder.readForStatus(clock))
        assertTrue(status.registry.models.isEmpty())
        assertFalse(status.activeBound)
    }

    @Test
    fun status_read_of_an_unreadable_registry_says_so() = runTest {
        val s = setup(switchOn = { false })
        twoActivated(s)
        s.store.failReads = true
        assertEquals(RegistryStatus.NotReadable, s.holder.readForStatus(clock))
        s.store.failReads = false
        s.store.files["AIMI/model_registry.json"] = "not json".encodeToByteArray()
        assertEquals(RegistryStatus.NotReadable, s.holder.readForStatus(clock))
    }
}
