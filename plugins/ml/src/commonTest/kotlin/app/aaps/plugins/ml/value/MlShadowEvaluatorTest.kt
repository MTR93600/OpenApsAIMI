// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlHostSampleStats
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleCompletion
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.aimilearning.inference.ValueModelInputPlan
import app.aaps.plugins.aimilearning.registry.DecisionCode
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.ModelRegistryJson
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.aimilearning.registry.NewChallenger
import app.aaps.plugins.aimilearning.registry.PromotionBlock
import app.aaps.plugins.aimilearning.registry.PromotionRule
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.registry.StoreRead
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.training.TrainingRules
import app.aaps.plugins.ml.MlHistorySource
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.KernelFailure
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.kernel.ModelInfo
import app.aaps.plugins.ml.kernel.TrainRunId
import app.aaps.plugins.ml.kernel.TrainRunOutput
import app.aaps.plugins.ml.kernel.TrainStatus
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
 * [MlShadowEvaluator] with the real [MlValueModelHolder] as registry writer. Synthetic values
 * only: no real model, no real data.
 */
class MlShadowEvaluatorTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour
    private val t0 = 1_800_000_000_000L

    /** The shadow phase starts at [t0]. */
    private var clock = t0 + 15 * day + MlShadowEvaluator.EVIDENCE_LAG_MS + hour
    private var pluginOn = true

    /** What the capture still holds in memory for the AIMI host: the oldest tick, or null. */
    private var oldestUnwritten: Long? = null

    // ---- fakes ------------------------------------------------------------------------------

    private class MemoryStore : ModelFileStore {
        val files = mutableMapOf<String, ByteArray>()

        /** Called before each read with its path (a test can change files there). */
        var onRead: ((String) -> Unit)? = null

        override fun read(path: String): StoreRead<ByteArray> {
            onRead?.invoke(path)
            return files[path]?.let { StoreRead.Found(it.copyOf()) } ?: StoreRead.Missing
        }

        override fun writeAtomically(path: String, bytes: ByteArray): Boolean {
            files[path] = bytes.copyOf()
            return true
        }

        override fun list(dir: String): StoreRead<List<String>> {
            val inDir = files.keys.filter { it.startsWith("$dir/") }
            if (inDir.isEmpty()) return StoreRead.Missing
            return StoreRead.Found(inDir.map { it.removePrefix("$dir/") })
        }

        override fun delete(path: String): Boolean {
            files.remove(path)
            return true
        }
    }

    /** The evaluator never needs the kernel. */
    private class NoKernel : AimiMlKernel {
        override val isAvailable: Boolean = false
        override fun predictValue(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> = no()
        override fun readModelInfo(modelBytes: ByteArray, hostId: String): KernelResult<ModelInfo> = no()
        override fun predictResidual(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> = no()
        override fun trainStart(corpus: ByteArray, config: ByteArray): KernelResult<TrainRunId> = no()
        override fun trainStatus(runId: TrainRunId): KernelResult<TrainStatus> = no()
        override fun trainCollect(runId: TrainRunId): KernelResult<TrainRunOutput> = no()
        override fun trainCancel(runId: TrainRunId): KernelResult<Unit> = no()
        private fun no() = KernelResult.Failed(KernelFailure.NOT_IMPLEMENTED, "not used here")
    }

    private class NoBinding : ActiveModelBinding {
        override fun read(): BoundModel? = null
        override fun write(model: BoundModel?) = Unit
    }

    /** A store in memory that pages like the database: (timestamp, row id) order, keyset after `after`. */
    private class FakeSamples(var rows: List<MlSampleRow> = emptyList()) : MlSampleStore {
        var pageReads = 0

        /** Called before each page read (a test can change the registry there). */
        var onPage: (() -> Unit)? = null

        override suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow> {
            pageReads++
            onPage?.invoke()
            return rows.filter { it.sample.timestamp in fromMs..toMs && it.sample.hostId == hostId }
                .sortedWith(compareBy<MlSampleRow>({ it.sample.timestamp }, { it.rowId }))
                .filter { row ->
                    after == null || row.sample.timestamp > after.sample.timestamp ||
                        (row.sample.timestamp == after.sample.timestamp && row.rowId > after.rowId)
                }
                .take(limit)
        }

        override suspend fun loadRegimeRows(fromMs: Long, toMs: Long): List<MlSampleRegimeRow> = throw UnsupportedOperationException("not used here")
        override suspend fun insertSamples(samples: List<MlSample>): Int = throw UnsupportedOperationException("not used here")
        override suspend fun insertPendingSamples(samples: List<MlSample>): List<Long?> = throw UnsupportedOperationException("not used here")
        override suspend fun completeSamples(completions: List<MlSampleCompletion>): Int = throw UnsupportedOperationException("not used here")
        override suspend fun loadPendingSamples(after: MlSampleRow?, limit: Int): List<MlSampleRow> = throw UnsupportedOperationException("not used here")
        override suspend fun oldestPendingMs(hostId: String): Long? = throw UnsupportedOperationException("not used here")
        override suspend fun countSamples(hostId: String): Int = throw UnsupportedOperationException("not used here")
        override suspend fun hostStats(hostId: String, recentSinceMs: Long): MlHostSampleStats = throw UnsupportedOperationException("not used here")
    }

    private class FakeHistory(var glucose: List<GlucoseEntry> = emptyList()) : MlHistorySource {
        override suspend fun load(window: HistoryWindow): TreatmentHistory =
            TreatmentHistory(glucose = glucose.filter { it.timestamp >= window.recentFromMs && it.timestamp <= window.toMs })
    }

    // ---- fixtures --------------------------------------------------------------------------------

    private val store = MemoryStore()
    private val samples = FakeSamples()
    private val history = FakeHistory()

    private fun bytesOf(id: String) = "synthetic-model-$id".encodeToByteArray()

    private fun challenger(id: String): NewChallenger {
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
            blockMask = ValueModelInputPlan.STEPS_KEPT_GATE_PASSED_BIT,
            stepsMissingPermille = 0,
        )
    }

    private fun applied(o: RegistryOutcome) = assertIs<RegistryOutcome.Applied>(o).registry

    private fun empty() = ModelRegistry.empty(HostModelKind.HOST_AIMI)!!

    /** Adds [id] as SHADOW at [start] and writes the registry and the model file. */
    private fun putShadow(id: String = "s1", start: Long = t0, base: ModelRegistry = empty()): ModelRegistry {
        store.files["AIMI/$id.aimi"] = bytesOf(id)
        val reg = applied(RegistryMachine.addChallenger(base, challenger(id), start))
        putRegistry(reg)
        return reg
    }

    private fun putRegistry(r: ModelRegistry) {
        store.files[REGISTRY] = ModelRegistryJson.encode(r).encodeToByteArray()
    }

    private fun registry(): ModelRegistry = assertNotNull(ModelRegistryJson.decode(store.files[REGISTRY]!!.decodeToString()))

    /**
     * One shadow tick of [modelId]. The label D7-3 is `0.4 + (130 - 100) / 50` = 1.0 U. With the
     * defaults the model (1.0) has no error and TFLite (1.2) an error of 0.2 U; the model gives less
     * than TFLite, so it never has an excess.
     */
    private fun row(rowId: Long, at: Long, model: Double = 1.0, tflite: Double = 1.2, modelId: String = "s1") = MlSampleRow(
        rowId,
        MlSample(
            timestamp = at,
            utcOffset = 0,
            hostId = HostModelKind.HOST_AIMI,
            provenance = MlSample.Provenance.NATIVE,
            phase = MlSample.Phase.SHADOW,
            decisionOrigin = MlSample.DecisionOrigin.SHADOW_BASELINE,
            createdAtMs = at,
            resolvedAtMs = at,
            bgMgdl = 120.0,
            sensUsedMgdlPerU = 50.0,
            hourOfDay = 0,
            isWeekend = 0,
            predBg30Mgdl = 100.0,
            baselineSmbU = tflite,
            baselineFormulaVersion = 3,
            predictedShadowU = model,
            shadowModelId = modelId,
            maxSmbU = 2.0,
            labelKind = MlSample.LabelKind.PRE_CAP,
            deliveredSmbU = 0.4,
            outcomeBg30Mgdl = 130.0,
            headMode = MlHeadMode.VALUE,
            pluginValueU = model,
        ),
    )

    /** A tick every [stepMin] minutes over [days] days from [from]. */
    private fun ticks(
        days: Int,
        from: Long = t0,
        model: Double = 1.0,
        tflite: Double = 1.2,
        firstRowId: Long = 1,
        stepMin: Int = 5,
    ): List<MlSampleRow> =
        (0 until days * 24 * 60 / stepMin).map { row(firstRowId + it, from + it * stepMin * minute, model, tflite) }

    /**
     * Glucose at 120 mg/dL every 5 minutes, plus one reading of 65 mg/dL at noon on days 1 to 12.
     * Each low puts the 12 ticks of the hour before it in the hypo set, so the set is large enough
     * (spec 4: at least 10 ticks) and the hypo veto can conclude.
     */
    private fun glucose(days: Int): List<GlucoseEntry> =
        (0..(days * 24 * 12)).map { GlucoseEntry(t0 + it * 5 * minute, 120.0) } +
            (1..12).map { GlucoseEntry(t0 + it * day + 12 * hour + 1, 65.0) }

    private fun TestScope.holder() = MlValueModelHolder(
        store = { store }, kernel = { NoKernel() }, binding = NoBinding(), history = history, scope = backgroundScope,
        now = { clock }, log = {}, logError = {},
    )

    private fun TestScope.evaluator(holder: MlValueModelHolder = holder()) = MlShadowEvaluator(
        samples = samples, history = history, holder = holder, isPluginEnabled = { pluginOn },
        oldestUnwrittenTickMs = { oldestUnwritten }, scope = backgroundScope, now = { clock }, log = {}, logError = {},
    )

    private fun evaluated(c: MlShadowCheck) = assertIs<MlShadowCheck.Evaluated>(c)

    // ---- tests ---------------------------------------------------------------------------------

    @Test
    fun evidence_from_synthetic_samples_makes_a_better_model_ready() = runTest {
        putShadow()
        samples.rows = ticks(15)
        history.glucose = glucose(16)

        val check = evaluated(evaluator().evaluateNow())

        assertEquals(ShadowEvidenceWrite.PROMOTED, check.write)
        assertEquals(t0, check.evidence.fromMs)
        assertEquals(clock - MlShadowEvaluator.EVIDENCE_LAG_MS, check.evidence.toMs)
        assertEquals(15 * 24 * 12, check.evidence.predictions)
        assertEquals(0.0, check.evidence.modelMaeU, 1e-9)
        assertEquals(0.2, check.evidence.tfliteMaeU, 1e-9)
        assertEquals(12 * 12, check.evidence.hypo.hypoSetTicks)
        assertEquals(0, check.evidence.hypo.vetoEvents)
        val entry = assertNotNull(registry().byId("s1"))
        assertEquals(ModelState.READY, entry.state)
        assertEquals(DecisionCode.PROMOTED, entry.decisionCode)
        assertEquals(check.evidence, entry.shadowEvidence)
        // Only the user can turn a model on.
        assertNull(registry().active)
    }

    @Test
    fun less_than_14_days_of_shadow_keeps_the_model_in_shadow() = runTest {
        putShadow()
        // A tick every 3 minutes, so 13 days give more than 4 000 predictions: only the days are short.
        samples.rows = ticks(15, stepMin = 3)
        history.glucose = glucose(16)
        // The evidence ends 13 days after the shadow start.
        clock = t0 + 13 * day + MlShadowEvaluator.EVIDENCE_LAG_MS

        val check = evaluated(evaluator().evaluateNow())

        assertEquals(ShadowEvidenceWrite.STILL_SHADOW, check.write)
        assertEquals(13 * day, check.evidence.toMs - check.evidence.fromMs)
        assertTrue(check.evidence.predictions >= PromotionRule.MIN_PREDICTIONS)
        assertEquals(listOf(PromotionBlock.SHADOW_TOO_SHORT), PromotionRule.blocks(check.evidence, lastActivationMs = null, nowMs = clock))
        val entry = assertNotNull(registry().byId("s1"))
        assertEquals(ModelState.SHADOW, entry.state)
        assertEquals(check.evidence, entry.shadowEvidence)
    }

    @Test
    fun the_model_error_must_be_strictly_below_the_tflite_error() = runTest {
        putShadow()
        // Model and TFLite give the same value: the same error, so no promotion.
        samples.rows = ticks(15, model = 1.0, tflite = 1.0)
        history.glucose = glucose(16)

        val check = evaluated(evaluator().evaluateNow())

        assertEquals(check.evidence.modelMaeU, check.evidence.tfliteMaeU)
        assertEquals(listOf(PromotionBlock.NOT_BETTER_THAN_TFLITE), PromotionRule.blocks(check.evidence, lastActivationMs = null, nowMs = clock))
        assertEquals(ShadowEvidenceWrite.STILL_SHADOW, check.write)
        assertEquals(ModelState.SHADOW, registry().byId("s1")?.state)
    }

    @Test
    fun one_hypo_veto_event_rejects_the_model_and_deletes_its_file() = runTest {
        putShadow()
        // Day 3, 11:30: the model gives 1.0 U where TFLite gave 0, and a low of 65 mg/dL follows at noon.
        val veto = row(rowId = 100_000, at = t0 + 3 * day + 11 * hour + 30 * minute, model = 1.0, tflite = 0.0)
        samples.rows = ticks(15).filter { it.sample.timestamp != veto.sample.timestamp } + veto
        history.glucose = glucose(16)

        val check = evaluated(evaluator().evaluateNow())

        assertEquals(ShadowEvidenceWrite.REJECTED_HYPO_VETO, check.write)
        assertEquals(1, check.evidence.hypo.vetoEvents)
        val entry = assertNotNull(registry().byId("s1"))
        assertEquals(ModelState.REJECTED, entry.state)
        assertEquals(DecisionCode.HYPO_VETO_LIVE, entry.decisionCode)
        assertEquals(1, entry.liveVetoEvents)
        assertFalse("AIMI/s1.aimi" in store.files)
    }

    @Test
    fun a_ready_model_that_no_longer_passes_goes_back_to_shadow() = runTest {
        putShadow()
        samples.rows = ticks(15)
        history.glucose = glucose(16)
        val evaluator = evaluator()
        assertEquals(ShadowEvidenceWrite.PROMOTED, evaluated(evaluator.evaluateNow()).write)

        // Ten more days where the model is much worse than TFLite (model 2.0, label 1.0, TFLite 1.0).
        // It gives more than TFLite, but no low follows: no veto event.
        samples.rows = samples.rows + ticks(10, from = t0 + 15 * day, model = 2.0, tflite = 1.0, firstRowId = 50_000)
        clock += 10 * day

        assertEquals(ShadowEvidenceWrite.BACK_TO_SHADOW, evaluated(evaluator.evaluateNow()).write)
        assertEquals(ModelState.SHADOW, registry().byId("s1")?.state)
        assertNull(registry().byId("s1")?.readyAtMs)
    }

    @Test
    fun a_new_challenger_added_during_the_evaluation_is_never_overwritten() = runTest {
        val first = putShadow()
        samples.rows = ticks(15)
        history.glucose = glucose(16)
        // While the samples are read, the training adds a new challenger (it replaces s1).
        var withNewChallenger: ByteArray? = null
        samples.onPage = {
            samples.onPage = null
            putShadow(id = "s2", start = clock, base = first)
            withNewChallenger = store.files[REGISTRY]!!.copyOf()
        }

        val check = evaluated(evaluator().evaluateNow())

        assertEquals(ShadowEvidenceWrite.MOVED_ON, check.write)
        assertContentEquals(assertNotNull(withNewChallenger), store.files[REGISTRY])
        assertEquals(ModelState.SHADOW, registry().byId("s2")?.state)
        assertNull(registry().byId("s2")?.shadowEvidence)
    }

    @Test
    fun a_registry_changed_just_before_the_write_is_read_again_and_decided_again() = runTest {
        putShadow()
        samples.rows = ticks(15)
        history.glucose = glucose(16)
        // Reads of the registry file: 1 = the challenger, 2 = the decision of the write, 3 = inside
        // the compare and swap. Just before read 3, another writer gives the file other bytes (same
        // content), so the compare and swap refuses and the holder reads and decides again.
        var registryReads = 0
        var changed = false
        store.onRead = { path ->
            if (path == REGISTRY && !changed) {
                registryReads++
                if (registryReads == 3) {
                    changed = true
                    store.files[REGISTRY] = (store.files[REGISTRY]!!.decodeToString() + "\n").encodeToByteArray()
                }
            }
        }

        val check = evaluated(evaluator().evaluateNow())

        assertTrue(changed)
        assertEquals(ShadowEvidenceWrite.PROMOTED, check.write)
        assertEquals(ModelState.READY, registry().byId("s1")?.state)
    }

    @Test
    fun plugin_off_reads_and_writes_nothing() = runTest {
        putShadow()
        samples.rows = ticks(15)
        history.glucose = glucose(16)
        val before = store.files[REGISTRY]!!.copyOf()
        pluginOn = false
        val evaluator = evaluator()

        assertEquals(MlShadowCheck.Skipped(MlShadowSkip.PLUGIN_OFF), evaluator.evaluateNow())
        evaluator.onTick(clock)
        runCurrent()

        assertEquals(0, samples.pageReads)
        assertContentEquals(before, store.files[REGISTRY])
    }

    @Test
    fun the_tick_posts_a_check_at_most_every_few_hours() = runTest {
        putShadow()
        samples.rows = ticks(15)
        history.glucose = glucose(16)
        val evaluator = evaluator()

        evaluator.onTick(clock)
        runCurrent()
        val reads = samples.pageReads
        assertTrue(reads > 0)
        assertEquals(ModelState.READY, registry().byId("s1")?.state)

        evaluator.onTick(clock + MlShadowEvaluator.CHECK_EVERY_MS - 1)
        runCurrent()
        assertEquals(reads, samples.pageReads)

        evaluator.onTick(clock + MlShadowEvaluator.CHECK_EVERY_MS)
        runCurrent()
        assertTrue(samples.pageReads > reads)
    }

    @Test
    fun evidence_with_no_new_answer_is_not_written_again() = runTest {
        putShadow()
        // Not better than TFLite: the model stays in shadow.
        samples.rows = ticks(15, model = 1.0, tflite = 1.0)
        history.glucose = glucose(16)
        val evaluator = evaluator()
        assertEquals(ShadowEvidenceWrite.STILL_SHADOW, evaluated(evaluator.evaluateNow()).write)
        val before = store.files[REGISTRY]!!.copyOf()

        // Four hours later with no new answer (the switch is off): only the end would move.
        clock += MlShadowEvaluator.CHECK_EVERY_MS

        assertEquals(ShadowEvidenceWrite.UNCHANGED, evaluated(evaluator.evaluateNow()).write)
        assertContentEquals(before, store.files[REGISTRY])
    }

    @Test
    fun the_evidence_ends_before_the_oldest_sample_not_yet_written() = runTest {
        putShadow()
        samples.rows = ticks(15)
        history.glucose = glucose(16)
        // The capture still holds a batch that starts at day 14 + 1 hour.
        oldestUnwritten = t0 + 14 * day + hour

        val check = evaluated(evaluator().evaluateNow())

        assertEquals(t0 + 14 * day + hour - 1, check.evidence.toMs)
        assertTrue(check.evidence.predictions < 15 * 24 * 12)
    }

    @Test
    fun no_check_while_the_samples_after_the_stored_evidence_are_not_written() = runTest {
        putShadow()
        samples.rows = ticks(15)
        history.glucose = glucose(16)
        val evaluator = evaluator()
        val first = evaluated(evaluator.evaluateNow())
        val before = store.files[REGISTRY]!!.copyOf()

        clock += MlShadowEvaluator.CHECK_EVERY_MS
        oldestUnwritten = first.evidence.toMs - hour

        assertEquals(MlShadowCheck.Skipped(MlShadowSkip.SAMPLES_NOT_WRITTEN_YET), evaluator.evaluateNow())
        assertContentEquals(before, store.files[REGISTRY])
    }

    @Test
    fun the_hold_of_the_training_leaves_time_for_the_last_evidence() {
        assertTrue(MlShadowEvaluator.EVIDENCE_LAG_MS + MlShadowEvaluator.CHECK_EVERY_MS <= TrainingRules.EVIDENCE_GRACE_MS)
    }

    @Test
    fun a_shadow_phase_younger_than_the_lag_is_not_evaluated() = runTest {
        putShadow(start = clock - MlShadowEvaluator.EVIDENCE_LAG_MS + 1)

        assertEquals(MlShadowCheck.Skipped(MlShadowSkip.TOO_EARLY), evaluator().evaluateNow())
        assertNull(registry().byId("s1")?.shadowEvidence)
    }

    @Test
    fun no_challenger_does_nothing() = runTest {
        putRegistry(empty())

        assertEquals(MlShadowCheck.Skipped(MlShadowSkip.NO_CHALLENGER), evaluator().evaluateNow())
        assertEquals(0, samples.pageReads)
    }

    @Test
    fun rows_of_another_model_or_not_native_are_not_counted() {
        val own = row(1, t0).sample
        assertNotNull(own.toShadowTick("s1"))
        assertNull(own.toShadowTick("other"))
        assertNull(own.copy(provenance = MlSample.Provenance.RECONSTRUCTED_BDD).toShadowTick("s1"))
        assertNull(own.copy(headMode = MlHeadMode.RESIDUAL).toShadowTick("s1"))
        assertNull(own.copy(predictedShadowU = null).toShadowTick("s1"))
        // A pending row has no result yet, even when a test gives it one.
        assertNull(own.copy(resolvedAtMs = null).toShadowTick("s1"))
    }

    private companion object {

        const val REGISTRY = "AIMI/model_registry.json"
    }
}
