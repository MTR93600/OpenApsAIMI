// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.aimi

import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.history.TreatmentHistory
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
import app.aaps.plugins.aimilearning.registry.PromotionBlock
import app.aaps.plugins.aimilearning.registry.RefusalReason
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.ResidualShadowEvidence
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.registry.StoreRead
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.ml.MlHistorySource
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.KernelFailure
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.kernel.ModelInfo
import app.aaps.plugins.ml.kernel.TrainRunId
import app.aaps.plugins.ml.kernel.TrainRunOutput
import app.aaps.plugins.ml.kernel.TrainStatus
import app.aaps.plugins.ml.residual.MlResidualModelHolder
import app.aaps.plugins.ml.residual.ResidualHost
import app.aaps.plugins.ml.serving.ActiveModelBinding
import app.aaps.plugins.ml.serving.BoundModel
import app.aaps.plugins.ml.serving.ModelGestureResult
import app.aaps.plugins.ml.serving.ModelSnapshot
import app.aaps.plugins.ml.serving.turnOnRefusal
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The user gestures of the AIMI holder ([MlResidualModelHolder] of [ResidualHost.AIMI], spec 7
 * D7-18): turn a READY model on, turn the ACTIVE model off. Synthetic values only: no real model,
 * no real data.
 */
class MlAimiModelGestureTest {

    private val day = 24L * 60L * 60L * 1000L
    private val t0 = 1_800_000_000_000L
    private var clock = t0 + 60 * day

    // ---- fakes ------------------------------------------------------------------------------

    private class MemoryStore : ModelFileStore {
        val files = mutableMapOf<String, ByteArray>()
        var failReads = false
        var failWrites = false
        var writes = 0

        /** Called before each read with its path (a test can change files there). */
        var onRead: ((String) -> Unit)? = null

        override fun read(path: String): StoreRead<ByteArray> {
            onRead?.invoke(path)
            if (failReads) return StoreRead.Failed("read failed")
            return files[path]?.let { StoreRead.Found(it.copyOf()) } ?: StoreRead.Missing
        }

        override fun writeAtomically(path: String, bytes: ByteArray): Boolean {
            if (failWrites) return false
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

    private class FakeKernel(override val isAvailable: Boolean = true) : AimiMlKernel {
        val infos = mutableMapOf<String, ModelInfo>()

        private fun idOf(bytes: ByteArray) = bytes.decodeToString().removePrefix("synthetic-model-")

        override fun predictValue(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> = KernelResult.Ok(0.5f)

        override fun readModelInfo(modelBytes: ByteArray, hostId: String): KernelResult<ModelInfo> {
            val info = infos[idOf(modelBytes)] ?: return KernelResult.Failed(KernelFailure.INVALID_ARGUMENT, "unknown file")
            return KernelResult.Ok(info)
        }

        override fun predictResidual(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> = no()
        override fun trainStart(corpus: ByteArray, config: ByteArray): KernelResult<TrainRunId> = no()
        override fun trainStatus(runId: TrainRunId): KernelResult<TrainStatus> = no()
        override fun trainCollect(runId: TrainRunId): KernelResult<TrainRunOutput> = no()
        override fun trainCancel(runId: TrainRunId): KernelResult<Unit> = no()
        private fun no() = KernelResult.Failed(KernelFailure.NOT_IMPLEMENTED, "not used here")
    }

    private class FakeBinding(var record: BoundModel? = null) : ActiveModelBinding {

        /** Called after the record is taken and before it is returned, once (a test can act there). */
        var onRead: (() -> Unit)? = null

        override fun read(): BoundModel? {
            val taken = record
            val hook = onRead
            onRead = null
            hook?.invoke()
            return taken
        }

        override fun write(model: BoundModel?) {
            record = model
        }
    }

    private class NoHistory : MlHistorySource {
        override suspend fun load(window: HistoryWindow): TreatmentHistory = TreatmentHistory(glucose = emptyList())
    }

    // ---- registry fixtures --------------------------------------------------------------------

    private val store = MemoryStore()
    private val binding = FakeBinding()

    private fun bytesOf(id: String) = "synthetic-model-$id".encodeToByteArray()

    private fun shaOf(id: String) = Sha256.fingerprint(bytesOf(id))

    private fun challenger(id: String): NewChallenger {
        val bytes = bytesOf(id)
        return NewChallenger(
            modelId = id,
            schemaId = AimiUamFeatureSchemaV1.SCHEMA_ID,
            headMode = HeadMode.RESIDUAL,
            modelVersion = 1,
            formatVersion = 1,
            trainingRunId = "run-$id",
            datasetFingerprint = Sha256.fingerprint("corpus-$id".encodeToByteArray()),
            artifactSha256 = Sha256.fingerprint(bytes),
            artifactSizeBytes = bytes.size.toLong(),
            blockMask = 0,
            stepsMissingPermille = 0,
        )
    }

    private fun infoOf(c: NewChallenger) = ModelInfo(
        hostId = HostModelKind.HOST_AIMI,
        headMode = HeadMode.RESIDUAL,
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

    /** Adds [id] as SHADOW at [start], with 14 days of passing evidence, then READY at the end. */
    private fun ready(r: ModelRegistry, id: String, start: Long, kernel: FakeKernel): ModelRegistry {
        val c = challenger(id)
        kernel.infos[id] = infoOf(c)
        store.files["AIMI/$id.aimi"] = bytesOf(id)
        var reg = applied(RegistryMachine.addChallenger(r, c, start))
        val end = start + 14 * day
        val evidence = ResidualShadowEvidence(
            fromMs = start, toMs = end, predictions = 4_000, modelMaeU = 0.20, constantMaeU = 0.25, modelRmseU = 0.24, constantRmseU = 0.30,
            hypo = HypoVetoSummary(hypoSetTicks = 12, vetoEvents = 0, maxExcessU = 0.01, worstTickMs = start + day),
            recordedAtMs = end,
        )
        reg = applied(RegistryMachine.recordResidualShadowEvidence(reg, id, evidence, end))
        return applied(RegistryMachine.promoteToReady(reg, id, end))
    }

    /** [id] READY, then turned on by the registry rules at the end of its evidence (start + 14 days). */
    private fun active(r: ModelRegistry, id: String, start: Long, kernel: FakeKernel): ModelRegistry {
        val reg = ready(r, id, start, kernel)
        val bytes = bytesOf(id)
        return applied(RegistryMachine.activateByUser(reg, id, Sha256.fingerprint(bytes), bytes.size.toLong(), start + 14 * day))
    }

    private fun putRegistry(r: ModelRegistry) {
        store.files[REGISTRY] = ModelRegistryJson.encode(r).encodeToByteArray()
    }

    private fun registry(): ModelRegistry = assertNotNull(ModelRegistryJson.decode(store.files[REGISTRY]!!.decodeToString()))

    private fun empty() = ModelRegistry.empty(HostModelKind.HOST_AIMI)!!

    private fun TestScope.holder(kernel: FakeKernel) = MlResidualModelHolder(
        host = ResidualHost.AIMI,
        store = { store }, kernel = { kernel }, binding = binding, history = NoHistory(), scope = backgroundScope,
        now = { clock }, log = {}, logError = {},
    )

    // ---- turn on -------------------------------------------------------------------------------

    @Test
    fun turn_on_makes_a_ready_model_active_and_writes_the_private_record() = runTest {
        val kernel = FakeKernel()
        putRegistry(ready(empty(), "r1", t0, kernel))

        assertEquals(ModelGestureResult.DONE, holder(kernel).turnOnByUser("r1"))

        val entry = assertNotNull(registry().active)
        assertEquals("r1", entry.modelId)
        assertEquals(DecisionBy.USER, entry.decisionBy)
        assertEquals(DecisionCode.ACTIVATED_MANUAL, entry.decisionCode)
        assertEquals(BoundModel("r1", shaOf("r1")), binding.record)
    }

    @Test
    fun turn_on_replaces_the_active_model_and_moves_the_record() = runTest {
        val kernel = FakeKernel()
        val withActive = active(empty(), "m1", t0, kernel)
        putRegistry(ready(withActive, "m2", t0 + 30 * day, kernel))
        binding.record = BoundModel("m1", shaOf("m1"))

        assertEquals(ModelGestureResult.DONE, holder(kernel).turnOnByUser("m2"))

        val reg = registry()
        assertEquals("m2", reg.active?.modelId)
        assertEquals(ModelState.RETIRED, reg.byId("m1")?.state)
        assertEquals(BoundModel("m2", shaOf("m2")), binding.record)
    }

    @Test
    fun a_changed_model_file_is_stopped_for_safety_and_nothing_is_turned_on() = runTest {
        val kernel = FakeKernel()
        putRegistry(ready(empty(), "r1", t0, kernel))
        store.files["AIMI/r1.aimi"] = "synthetic-other-bytes".encodeToByteArray()

        assertEquals(ModelGestureResult.FILE_DAMAGED, holder(kernel).turnOnByUser("r1"))

        val reg = registry()
        assertNull(reg.active)
        assertEquals(ModelState.QUARANTINED, reg.byId("r1")?.state)
        assertEquals(DecisionCode.QUARANTINE_HASH, reg.byId("r1")?.decisionCode)
        assertNull(binding.record)
    }

    @Test
    fun one_bad_read_of_the_model_file_is_not_damage() = runTest {
        val kernel = FakeKernel()
        putRegistry(ready(empty(), "r1", t0, kernel))
        val before = store.files[REGISTRY]!!.copyOf()
        var reads = 0
        store.onRead = { path ->
            // Only the first read of the model file gives wrong bytes.
            if (path == "AIMI/r1.aimi") {
                reads++
                store.files[path] = if (reads == 1) "synthetic-other-bytes".encodeToByteArray() else bytesOf("r1")
            }
        }
        val holder = holder(kernel)

        assertEquals(ModelGestureResult.FILE_NOT_READABLE, holder.turnOnByUser("r1"))
        assertContentEquals(before, store.files[REGISTRY])
        assertEquals(ModelState.READY, registry().byId("r1")?.state)
        assertNull(binding.record)

        // The user tries again: the file reads well now.
        assertEquals(ModelGestureResult.DONE, holder.turnOnByUser("r1"))
        assertEquals("r1", registry().active?.modelId)
    }

    @Test
    fun a_missing_model_file_changes_nothing() = runTest {
        val kernel = FakeKernel()
        putRegistry(ready(empty(), "r1", t0, kernel))
        store.files.remove("AIMI/r1.aimi")
        val before = store.files[REGISTRY]!!.copyOf()

        assertEquals(ModelGestureResult.FILE_NOT_READABLE, holder(kernel).turnOnByUser("r1"))

        assertContentEquals(before, store.files[REGISTRY])
        assertNull(binding.record)
    }

    @Test
    fun a_file_the_engine_refuses_is_never_turned_on() = runTest {
        val kernel = FakeKernel()
        putRegistry(ready(empty(), "r1", t0, kernel))
        kernel.infos.remove("r1")

        assertEquals(ModelGestureResult.ENGINE_REFUSED, holder(kernel).turnOnByUser("r1"))

        assertEquals(ModelState.READY, registry().byId("r1")?.state)
        assertNull(binding.record)
    }

    @Test
    fun a_file_whose_facts_differ_from_the_list_is_never_turned_on() = runTest {
        val kernel = FakeKernel()
        putRegistry(ready(empty(), "r1", t0, kernel))
        kernel.infos["r1"] = kernel.infos["r1"]!!.copy(blockMask = 1)

        assertEquals(ModelGestureResult.ENGINE_REFUSED, holder(kernel).turnOnByUser("r1"))

        assertEquals(ModelState.READY, registry().byId("r1")?.state)
    }

    @Test
    fun no_engine_on_this_phone_changes_nothing() = runTest {
        val kernel = FakeKernel(isAvailable = false)
        putRegistry(ready(empty(), "r1", t0, kernel))

        assertEquals(ModelGestureResult.NO_ENGINE, holder(kernel).turnOnByUser("r1"))

        assertEquals(ModelState.READY, registry().byId("r1")?.state)
        assertNull(binding.record)
    }

    @Test
    fun a_model_that_is_not_ready_cannot_be_turned_on() = runTest {
        val kernel = FakeKernel()
        val c = challenger("s1")
        kernel.infos["s1"] = infoOf(c)
        store.files["AIMI/s1.aimi"] = bytesOf("s1")
        putRegistry(applied(RegistryMachine.addChallenger(empty(), c, t0)))

        assertEquals(ModelGestureResult.LIST_CHANGED, holder(kernel).turnOnByUser("s1"))
        assertEquals(ModelGestureResult.LIST_CHANGED, holder(kernel).turnOnByUser("unknown"))
        assertNull(binding.record)
    }

    @Test
    fun turn_on_less_than_7_days_after_an_activation_is_refused() = runTest {
        val kernel = FakeKernel()
        // m1 then m2 turned on, m3 ready, then the user goes back to m1 at t0 + 60 days.
        val two = active(active(empty(), "m1", t0, kernel), "m2", t0 + 30 * day, kernel)
        val withReady = ready(two, "m3", t0 + 44 * day, kernel)
        val m1 = bytesOf("m1")
        putRegistry(applied(RegistryMachine.rollbackByUser(withReady, Sha256.fingerprint(m1), m1.size.toLong(), t0 + 60 * day)))
        clock = t0 + 62 * day

        assertEquals(ModelGestureResult.TOO_SOON, holder(kernel).turnOnByUser("m3"))

        assertEquals("m1", registry().active?.modelId)
        assertEquals(ModelState.READY, registry().byId("m3")?.state)
    }

    @Test
    fun an_unreadable_list_changes_nothing() = runTest {
        val kernel = FakeKernel()
        putRegistry(ready(empty(), "r1", t0, kernel))
        store.failReads = true

        assertEquals(ModelGestureResult.LIST_NOT_READABLE, holder(kernel).turnOnByUser("r1"))
        assertNull(binding.record)
    }

    @Test
    fun a_list_changed_during_the_turn_on_is_never_overwritten() = runTest {
        val kernel = FakeKernel()
        val reg = ready(empty(), "r1", t0, kernel)
        putRegistry(reg)
        var changed = false
        store.onRead = { path ->
            // Another writer rejects the model while the gesture reads its file.
            if (!changed && path == "AIMI/r1.aimi") {
                changed = true
                putRegistry(applied(RegistryMachine.rejectChallenger(reg, "r1", DecisionCode.REPLAY_PARITY_FAIL, DecisionBy.AUTO, clock)))
            }
        }

        assertEquals(ModelGestureResult.LIST_CHANGED, holder(kernel).turnOnByUser("r1"))

        assertEquals(ModelState.REJECTED, registry().byId("r1")?.state)
        assertNull(binding.record)
    }

    @Test
    fun a_failed_write_is_not_saved_and_writes_no_record() = runTest {
        val kernel = FakeKernel()
        putRegistry(ready(empty(), "r1", t0, kernel))
        store.failWrites = true

        assertEquals(ModelGestureResult.NOT_SAVED, holder(kernel).turnOnByUser("r1"))

        assertEquals(ModelState.READY, registry().byId("r1")?.state)
        assertNull(binding.record)
    }

    // ---- turn off ------------------------------------------------------------------------------

    @Test
    fun turn_off_retires_the_active_model_and_clears_the_record() = runTest {
        val kernel = FakeKernel()
        putRegistry(active(empty(), "m1", t0, kernel))
        binding.record = BoundModel("m1", shaOf("m1"))

        assertEquals(ModelGestureResult.DONE, holder(kernel).turnOffByUser())

        val entry = registry().byId("m1")
        assertEquals(ModelState.RETIRED, entry?.state)
        assertEquals(DecisionCode.BASELINE_ONLY_MANUAL, entry?.decisionCode)
        assertEquals(DecisionBy.USER, entry?.decisionBy)
        assertNull(registry().active)
        assertNull(binding.record)
    }

    @Test
    fun turn_off_stops_the_model_in_memory_even_when_the_list_cannot_be_written() = runTest {
        val kernel = FakeKernel()
        putRegistry(active(empty(), "m1", t0, kernel))
        binding.record = BoundModel("m1", shaOf("m1"))
        val holder = holder(kernel)
        holder.onTick(clock)
        runCurrent()
        assertTrue(holder.snapshot().activeBound)
        store.failWrites = true

        assertEquals(ModelGestureResult.OFF_LIST_NOT_SAVED, holder.turnOffByUser())

        assertFalse(holder.snapshot().activeBound)
        assertEquals(ModelSnapshot.BLOCK_NOT_BOUND, holder.snapshot().activeBlock(clock))
        assertNull(binding.record)
        assertEquals("m1", registry().active?.modelId)
    }

    @Test
    fun a_load_that_read_the_old_record_does_not_undo_a_turn_off() = runTest {
        val kernel = FakeKernel()
        putRegistry(active(empty(), "m1", t0, kernel))
        binding.record = BoundModel("m1", shaOf("m1"))
        val holder = holder(kernel)
        var result: ModelGestureResult? = null
        // The load takes the record (still m1), then the user turns the model off before it publishes.
        binding.onRead = { result = holder.turnOffByUser() }

        holder.onTick(clock)
        runCurrent()

        assertEquals(ModelGestureResult.DONE, result)
        assertFalse(holder.snapshot().activeBound)
        assertNull(binding.record)
        assertNull(registry().active)
    }

    @Test
    fun turn_on_waits_while_a_safety_stop_of_the_active_model_is_not_written() = runTest {
        val kernel = FakeKernel()
        putRegistry(ready(active(empty(), "m1", t0, kernel), "m2", t0 + 30 * day, kernel))
        binding.record = BoundModel("m1", shaOf("m1"))
        val holder = holder(kernel)
        holder.onTick(clock)
        runCurrent()
        val m1 = assertNotNull(holder.snapshot().models["m1"])

        // The model gives a value that is not finite; its safety write runs later on the worker.
        holder.reportNonFinite(m1, "synthetic NaN")
        assertEquals(ModelGestureResult.LIST_CHANGED, holder.turnOnByUser("m2"))
        assertEquals("m1", registry().active?.modelId)

        runCurrent()
        // The safety stop is written, with its mark: m1 can never come back.
        val stopped = assertNotNull(registry().byId("m1"))
        assertEquals(DecisionCode.QUARANTINE_NONFINITE_PROD, stopped.decisionCode)
        assertNotNull(stopped.safetyStoppedAtMs)
        assertEquals(ModelGestureResult.DONE, holder.turnOnByUser("m2"))
        assertEquals("m2", registry().active?.modelId)
    }

    @Test
    fun turn_off_does_not_write_over_a_safety_stop_that_is_not_written_yet() = runTest {
        val kernel = FakeKernel()
        putRegistry(active(empty(), "m1", t0, kernel))
        binding.record = BoundModel("m1", shaOf("m1"))
        val holder = holder(kernel)
        holder.onTick(clock)
        runCurrent()
        val m1 = assertNotNull(holder.snapshot().models["m1"])

        holder.reportNonFinite(m1, "synthetic NaN")
        assertEquals(ModelGestureResult.DONE, holder.turnOffByUser())
        assertEquals(DecisionCode.ACTIVATED_MANUAL, registry().byId("m1")?.decisionCode)
        assertNull(binding.record)

        runCurrent()
        assertEquals(DecisionCode.QUARANTINE_NONFINITE_PROD, registry().byId("m1")?.decisionCode)
    }

    @Test
    fun turn_off_with_no_active_model_writes_nothing() = runTest {
        val kernel = FakeKernel()
        putRegistry(ready(empty(), "r1", t0, kernel))
        val writes = store.writes

        assertEquals(ModelGestureResult.DONE, holder(kernel).turnOffByUser())

        assertEquals(writes, store.writes)
    }

    // ---- refusal mapping -----------------------------------------------------------------------

    @Test
    fun refusals_give_plain_results() {
        fun of(reason: RefusalReason, blocks: List<PromotionBlock> = emptyList()) =
            turnOnRefusal(RegistryOutcome.Refused(reason, "synthetic", blocks))

        assertEquals(ModelGestureResult.LIST_CHANGED, of(RefusalReason.WRONG_STATE))
        assertEquals(ModelGestureResult.LIST_CHANGED, of(RefusalReason.UNKNOWN_MODEL))
        assertEquals(ModelGestureResult.LIST_NOT_READABLE, of(RefusalReason.REGISTRY_NOT_VALID))
        assertEquals(ModelGestureResult.FILE_DAMAGED, of(RefusalReason.INTEGRITY_MISMATCH))
        assertEquals(ModelGestureResult.TOO_SOON, of(RefusalReason.PROMOTION_BLOCKED, listOf(PromotionBlock.TOO_SOON_AFTER_LAST_ACTIVATION)))
        // Waiting is not enough when another check fails too.
        assertEquals(
            ModelGestureResult.CHECKS_NOT_PASSED,
            of(RefusalReason.PROMOTION_BLOCKED, listOf(PromotionBlock.HYPO_VETO, PromotionBlock.TOO_SOON_AFTER_LAST_ACTIVATION)),
        )
        assertEquals(ModelGestureResult.CHECKS_NOT_PASSED, of(RefusalReason.PROMOTION_BLOCKED, listOf(PromotionBlock.SHADOW_TOO_SHORT)))
    }

    private companion object {

        const val REGISTRY = "AIMI/model_registry.json"
    }
}
