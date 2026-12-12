// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.plugins.aimilearning.corpus.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelPaths
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.ModelRegistryJson
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.aimilearning.registry.NewChallenger
import app.aaps.plugins.aimilearning.registry.RegistryFiles
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.ResidualTrainingReference
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import app.aaps.plugins.ml.kernel.KernelFailure
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.residual.ResidualFixtures.DAY
import app.aaps.plugins.ml.residual.ResidualFixtures.HOST
import app.aaps.plugins.ml.residual.ResidualFixtures.HOUR
import app.aaps.plugins.ml.residual.ResidualFixtures.MINUTE
import app.aaps.plugins.ml.residual.ResidualFixtures.T0
import app.aaps.plugins.ml.serving.MlShadowSkip
import app.aaps.plugins.ml.serving.RegistryStatus
import app.aaps.plugins.ml.serving.ShadowEvidenceWrite
import app.aaps.plugins.ml.serving.ShadowSchedule
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * [MlResidualShadowEvaluator] with the real [MlResidualModelHolder] as registry writer and a fake
 * kernel. Synthetic values only: no real model, no real data.
 */
class MlResidualShadowEvaluatorTest {

    /** The shadow phase starts at [T0]. */
    private var clock = T0 + 15 * DAY + ShadowSchedule.EVIDENCE_LAG_MS + HOUR
    private var oldestUnwritten: Long? = null

    private val store = MemoryFileStore()
    private val samples = PagingSamples()
    private val history = GlucoseHistory()
    private val reference = ResidualTrainingReference(medianLabelU = 0.0, meanLabelU = 0.0)

    private fun TestScope.holder(kernel: ResidualKernel) = MlResidualModelHolder(
        host = ResidualHost.OPENAPS_SMB,
        store = { store },
        kernel = { kernel },
        binding = MemoryBinding(),
        history = history,
        scope = backgroundScope,
        now = { clock },
        log = {},
        logError = {},
    )

    private fun TestScope.evaluator(kernel: ResidualKernel = ResidualKernel()) = MlResidualShadowEvaluator(
        samples = samples,
        history = history,
        holder = holder(kernel),
        isPluginEnabled = { true },
        oldestUnwrittenTickMs = { oldestUnwritten },
        scope = backgroundScope,
        now = { clock },
        log = {},
        logError = {},
    )

    private val modelBytes = "synthetic-residual-model".encodeToByteArray()

    /** Writes a registry with one RESIDUAL challenger "s1" that started its shadow at [T0], and its file. */
    private fun putChallenger(withReference: Boolean = true) {
        val challenger = NewChallenger(
            modelId = "s1",
            schemaId = SmbFeatureSchemaV1.SCHEMA_ID,
            headMode = HeadMode.RESIDUAL,
            modelVersion = 1,
            formatVersion = 1,
            trainingRunId = "run-s1",
            datasetFingerprint = Sha256.fingerprint("corpus-s1".encodeToByteArray()),
            artifactSha256 = Sha256.fingerprint(modelBytes),
            artifactSizeBytes = modelBytes.size.toLong(),
            blockMask = 0,
            stepsMissingPermille = 0,
            trainingReference = if (withReference) reference else null,
        )
        val empty = assertNotNull(ModelRegistry.empty(HOST))
        val registry = assertIs<RegistryOutcome.Applied>(RegistryMachine.addChallenger(empty, challenger, T0)).registry
        store.files[assertNotNull(ModelPaths.registryFile(HOST))] = ModelRegistryJson.encode(registry).encodeToByteArray()
        store.files[assertNotNull(ModelPaths.modelFile(HOST, "s1"))] = modelBytes
    }

    /** One SMB tick every 5 minutes over the first 14 days of the shadow, with a label of 0.1 U. */
    private fun shadowRows(): List<MlSampleRow> {
        val count = (14 * DAY / (5 * MINUTE)).toInt()
        return List(count) { i -> MlSampleRow(i + 1L, ResidualFixtures.smbSample(T0 + 1 + i * 5 * MINUTE)) }
    }

    @Test
    fun the_challenger_is_run_on_native_smb_rows_and_the_evidence_is_stored_without_promotion() = runTest {
        putChallenger()
        val rows = shadowRows()
        val others = listOf(
            MlSampleRow(900_001L, ResidualFixtures.smbSample(T0 + 2 * HOUR + 1).copy(provenance = MlSample.Provenance.RECONSTRUCTED_BDD)),
            MlSampleRow(900_002L, ResidualFixtures.smbSample(T0 + 2 * HOUR + 2).copy(headMode = MlHeadMode.VALUE)),
            MlSampleRow(900_003L, ResidualFixtures.smbSample(T0 + 2 * HOUR + 3, host = HostModelKind.HOST_AIMI)),
            MlSampleRow(900_004L, ResidualFixtures.smbSample(T0 + 2 * HOUR + 4).copy(iobU = null)),
            // A pending row: the tick is stored, its result is not.
            MlSampleRow(900_005L, ResidualFixtures.smbSample(T0 + 2 * HOUR + 5).copy(resolvedAtMs = null)),
        )
        samples.rows = rows + others
        val kernel = ResidualKernel().apply { residual = { KernelResult.Ok(0.05f) } }

        val check = assertIs<MlResidualShadowCheck.Evaluated>(evaluator(kernel).evaluateNow())

        assertEquals(rows.size, kernel.predictions)
        assertEquals(rows.size, check.evidence.predictions)
        assertEquals(T0, check.evidence.fromMs)
        // y = 0.1 U, r = 0.05 U, constants 0.0 U.
        assertEquals(0.05, check.evidence.modelMaeU, 1e-6)
        assertEquals(0.1, check.evidence.constantMaeU, 1e-9)
        assertEquals(ShadowEvidenceWrite.STILL_SHADOW, check.write)
        val entry = assertNotNull(RegistryFiles.load(store, HOST)?.byId("s1"))
        assertEquals(ModelState.SHADOW, entry.state)
        assertEquals(check.evidence, entry.residualEvidence)
    }

    @Test
    fun a_challenger_that_passes_the_rule_is_made_ready_and_never_active() = runTest {
        putChallenger()
        samples.rows = shadowRows()
        // One low after tick 100: the ticks of the hour before it form the hypo set (12 ticks, at least 10).
        val lowTick = T0 + 1 + 100 * 5 * MINUTE
        history.glucose = listOf(GlucoseEntry(lowTick + 20 * MINUTE, 60.0))
        // r = 0.02 U: errors 0.08 U against 0.1 U for the constant, and a(t) is not above 0.02 U.
        val kernel = ResidualKernel().apply { residual = { KernelResult.Ok(0.02f) } }

        val check = assertIs<MlResidualShadowCheck.Evaluated>(evaluator(kernel).evaluateNow())

        assertEquals(ShadowEvidenceWrite.PROMOTED, check.write)
        val registry = assertNotNull(RegistryFiles.load(store, HOST))
        assertEquals(ModelState.READY, registry.byId("s1")?.state)
        assertNull(registry.active)
    }

    @Test
    fun a_ready_challenger_whose_new_evidence_fails_goes_back_to_shadow() = runTest {
        putChallenger()
        samples.rows = shadowRows()
        val lowTick = T0 + 1 + 100 * 5 * MINUTE
        history.glucose = listOf(GlucoseEntry(lowTick + 20 * MINUTE, 60.0))
        assertEquals(
            ShadowEvidenceWrite.PROMOTED,
            assertIs<MlResidualShadowCheck.Evaluated>(evaluator(ResidualKernel().apply { residual = { KernelResult.Ok(0.02f) } }).evaluateNow()).write,
        )
        // Later the model answers -0.1 U: its errors become larger than the constant ones.
        clock += 4 * HOUR
        val worse = ResidualKernel().apply { residual = { KernelResult.Ok(-0.1f) } }
        assertEquals(ShadowEvidenceWrite.BACK_TO_SHADOW, assertIs<MlResidualShadowCheck.Evaluated>(evaluator(worse).evaluateNow()).write)
        assertEquals(ModelState.SHADOW, RegistryFiles.load(store, HOST)?.byId("s1")?.state)
    }

    @Test
    fun the_same_evidence_again_is_not_written() = runTest {
        putChallenger()
        samples.rows = shadowRows()
        val first = assertIs<MlResidualShadowCheck.Evaluated>(evaluator().evaluateNow())
        assertEquals(ShadowEvidenceWrite.STILL_SHADOW, first.write)
        clock += 4 * HOUR
        val second = assertIs<MlResidualShadowCheck.Evaluated>(evaluator().evaluateNow())
        assertEquals(ShadowEvidenceWrite.UNCHANGED, second.write)
    }

    @Test
    fun a_challenger_asking_for_insulin_before_a_low_is_rejected() = runTest {
        putChallenger()
        samples.rows = shadowRows()
        val lowTick = T0 + 1 + 100 * 5 * MINUTE
        history.glucose = listOf(GlucoseEntry(lowTick + 20 * MINUTE, 60.0))
        val kernel = ResidualKernel().apply { residual = { KernelResult.Ok(0.5f) } }

        val check = assertIs<MlResidualShadowCheck.Evaluated>(evaluator(kernel).evaluateNow())

        assertEquals(ShadowEvidenceWrite.REJECTED_HYPO_VETO, check.write)
        val entry = assertNotNull(RegistryFiles.load(store, HOST)?.byId("s1"))
        assertEquals(ModelState.REJECTED, entry.state)
        assertNull(store.files[assertNotNull(ModelPaths.modelFile(HOST, "s1"))])
    }

    @Test
    fun kernel_failures_give_no_answer() = runTest {
        putChallenger()
        samples.rows = shadowRows()
        val kernel = ResidualKernel().apply { residual = { KernelResult.Failed(KernelFailure.INTERNAL, "synthetic") } }

        val check = assertIs<MlResidualShadowCheck.Evaluated>(evaluator(kernel).evaluateNow())

        assertEquals(0, check.evidence.predictions)
    }

    @Test
    fun no_reference_no_kernel_or_no_challenger_skip_the_check() = runTest {
        assertEquals(MlShadowSkip.NO_CHALLENGER, assertIs<MlResidualShadowCheck.Skipped>(evaluator().evaluateNow()).reason)
        putChallenger(withReference = false)
        assertEquals(MlShadowSkip.NO_REFERENCE, assertIs<MlResidualShadowCheck.Skipped>(evaluator().evaluateNow()).reason)
        putChallenger()
        assertEquals(MlShadowSkip.KERNEL_MISSING, assertIs<MlResidualShadowCheck.Skipped>(evaluator(ResidualKernel(available = false)).evaluateNow()).reason)
    }

    @Test
    fun a_check_before_the_lag_is_too_early() = runTest {
        putChallenger()
        clock = T0 + ShadowSchedule.EVIDENCE_LAG_MS - 1
        assertEquals(MlShadowSkip.TOO_EARLY, assertIs<MlResidualShadowCheck.Skipped>(evaluator().evaluateNow()).reason)
    }

    @Test
    fun the_tick_posts_at_most_one_check_every_four_hours() = runTest {
        putChallenger()
        samples.rows = shadowRows()
        val kernel = ResidualKernel()
        val e = evaluator(kernel)
        e.onTick(clock)
        runCurrent()
        val afterFirst = kernel.predictions
        e.onTick(clock + HOUR)
        runCurrent()
        assertEquals(afterFirst, kernel.predictions)
        assertFalse(afterFirst == 0)
    }

    @Test
    fun the_status_reads_the_smb_registry_and_does_not_say_a_challenger_is_served() = runTest {
        putChallenger()
        val status = assertIs<RegistryStatus.Known>(holder(ResidualKernel()).readForStatus(clock))
        assertEquals("s1", status.registry.challenger?.modelId)
        assertFalse(status.activeBound)
        assertFalse(status.activeServed)
    }

    @Test
    fun the_shadow_tick_carries_the_origin_and_the_applied_adjustment_of_the_corpus() {
        val ml = ResidualFixtures.smbSample(T0).copy(decisionOrigin = MlSample.DecisionOrigin.ML, predictedActiveU = 0.02)
        val tick = assertNotNull(ml.toResidualShadowTick { 0.1 })
        assertEquals(SampleDecisionOrigin.ML, tick.decisionOrigin)
        assertEquals(0.02, tick.appliedAdjustmentU)

        val unknown = assertNotNull(ResidualFixtures.smbSample(T0).copy(decisionOrigin = MlSample.DecisionOrigin.UNKNOWN).toResidualShadowTick { 0.1 })
        assertEquals(SampleDecisionOrigin.UNKNOWN, unknown.decisionOrigin)
        assertNull(unknown.appliedAdjustmentU)
    }
}
