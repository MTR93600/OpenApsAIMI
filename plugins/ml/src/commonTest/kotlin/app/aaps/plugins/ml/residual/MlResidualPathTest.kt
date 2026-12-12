// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.progress.CoverageLevel
import app.aaps.plugins.aimilearning.registry.DecisionBy
import app.aaps.plugins.aimilearning.registry.DecisionCode
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HypoVetoSummary
import app.aaps.plugins.aimilearning.registry.ModelPaths
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.ModelRegistryJson
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.aimilearning.registry.NewChallenger
import app.aaps.plugins.aimilearning.registry.RegistryFiles
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.ResidualShadowEvidence
import app.aaps.plugins.aimilearning.registry.ResidualTrainingReference
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import app.aaps.plugins.aimilearning.tdd.TddFeatures
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.KernelFailure
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.kernel.UnavailableAimiMlKernel
import app.aaps.plugins.ml.residual.ResidualFixtures.DAY
import app.aaps.plugins.ml.residual.ResidualFixtures.HOST
import app.aaps.plugins.ml.residual.ResidualFixtures.MINUTE
import app.aaps.plugins.ml.residual.ResidualFixtures.T0
import app.aaps.plugins.ml.serving.BoundModel
import app.aaps.plugins.ml.serving.MlSmbTickFacts
import app.aaps.plugins.ml.serving.ModelGestureResult
import app.aaps.plugins.ml.serving.ModelSnapshot
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The OpenAPS SMB serving path ([MlResidualPath]) with the real [MlResidualModelHolder], a fake
 * kernel and a store in memory: the cap, the clamp, the switch, the live hypo veto with its
 * rollback, and the gestures of the user. Synthetic models and ticks only.
 */
class MlResidualPathTest {

    private var clock = T0 + 60 * DAY
    private val reference = ResidualTrainingReference(medianLabelU = 0.0, meanLabelU = 0.0)

    // ---- fakes ------------------------------------------------------------------------------

    /** TDD known, no carbs ever entered (the last carb age is unknown and takes its neutral value). */
    private class FakeFacts : MlSmbTickFacts {
        var tdd: TddFeatures? = TddFeatures(1.6, 1.7, 1.8, 1.9)
        var context: SampleContext? = SampleContext.OTHER
        override fun onTick(nowMs: Long) = Unit
        override fun tddAt(tickMs: Long): TddFeatures? = tdd
        override fun lastCarbAgeMinAt(tickMs: Long): Int? = null
        override fun contextAt(tickMs: Long, bgMgdl: Double, shortAvgDeltaMgdl5m: Double?, cobG: Double?, localHour: Int): SampleContext? = context
    }

    private class FakeCoverage : MlCoverageFacts {
        var level: CoverageLevel? = CoverageLevel.COVERED
        override fun onTick(nowMs: Long) = Unit
        override fun levelAt(context: SampleContext, nowMs: Long): CoverageLevel? = level
    }

    private class Setup(
        val path: MlResidualPath,
        val holder: MlResidualModelHolder,
        val kernel: ResidualKernel,
        val store: MemoryFileStore,
        val facts: FakeFacts,
        val coverage: FakeCoverage,
        val binding: MemoryBinding,
        val history: GlucoseHistory,
    )

    private fun TestScope.setup(
        switchOn: () -> Boolean = { true },
        kernelOverride: AimiMlKernel? = null,
    ): Setup {
        val kernel = ResidualKernel()
        val store = MemoryFileStore()
        val facts = FakeFacts()
        val coverage = FakeCoverage()
        val binding = MemoryBinding()
        val history = GlucoseHistory()
        val holder = MlResidualModelHolder(
            host = ResidualHost.OPENAPS_SMB,
            store = { store }, kernel = { kernelOverride ?: kernel }, binding = binding, history = history, scope = backgroundScope,
            now = { clock }, log = {}, logError = {},
        )
        val path = MlResidualPath(holder, facts, coverage, isSwitchOn = switchOn, timeZone = { TimeZone.UTC }, log = {})
        return Setup(path, holder, kernel, store, facts, coverage, binding, history)
    }

    // ---- registry fixtures --------------------------------------------------------------------

    private fun bytesOf(id: String) = "synthetic-residual-$id".encodeToByteArray()

    private fun challenger(id: String): NewChallenger {
        val bytes = bytesOf(id)
        return NewChallenger(
            modelId = id,
            schemaId = SmbFeatureSchemaV1.SCHEMA_ID,
            headMode = HeadMode.RESIDUAL,
            modelVersion = 1,
            formatVersion = 1,
            trainingRunId = "run-$id",
            datasetFingerprint = Sha256.fingerprint("corpus-$id".encodeToByteArray()),
            artifactSha256 = Sha256.fingerprint(bytes),
            artifactSizeBytes = bytes.size.toLong(),
            blockMask = 0,
            stepsMissingPermille = 0,
            trainingReference = reference,
        )
    }

    private fun applied(o: RegistryOutcome) = assertIs<RegistryOutcome.Applied>(o).registry

    private fun empty() = assertNotNull(ModelRegistry.empty(HOST))

    private fun add(r: ModelRegistry, id: String, now: Long, store: MemoryFileStore): ModelRegistry {
        store.files[assertNotNull(ModelPaths.modelFile(HOST, id))] = bytesOf(id)
        return applied(RegistryMachine.addChallenger(r, challenger(id), now))
    }

    private fun goodEvidence(start: Long) = ResidualShadowEvidence(
        fromMs = start,
        toMs = start + 14 * DAY,
        predictions = 4_000,
        modelMaeU = 0.10,
        constantMaeU = 0.20,
        modelRmseU = 0.12,
        constantRmseU = 0.25,
        hypo = HypoVetoSummary(hypoSetTicks = 12, vetoEvents = 0, maxExcessU = 0.01, worstTickMs = start + DAY),
        recordedAtMs = start + 14 * DAY,
    )

    private fun ready(r: ModelRegistry, id: String, start: Long, store: MemoryFileStore): ModelRegistry {
        var reg = add(r, id, start, store)
        val end = start + 14 * DAY
        reg = applied(RegistryMachine.recordResidualShadowEvidence(reg, id, goodEvidence(start), end))
        return applied(RegistryMachine.promoteToReady(reg, id, end))
    }

    private fun activate(r: ModelRegistry, id: String, start: Long, store: MemoryFileStore): ModelRegistry {
        val reg = ready(r, id, start, store)
        val bytes = bytesOf(id)
        return applied(RegistryMachine.activateByUser(reg, id, Sha256.fingerprint(bytes), bytes.size.toLong(), start + 14 * DAY))
    }

    private fun MemoryFileStore.putRegistry(r: ModelRegistry) {
        files[assertNotNull(ModelPaths.registryFile(HOST))] = ModelRegistryJson.encode(r).encodeToByteArray()
    }

    private fun MemoryFileStore.registry(): ModelRegistry = assertNotNull(RegistryFiles.load(this, HOST))

    /** m1 turned on, then m2 turned on: m2 ACTIVE and turned on on this phone, m1 RETIRED (a rollback target). */
    private fun twoActivated(s: Setup, bind: Boolean = true) {
        val r1 = activate(empty(), "m1", T0, s.store)
        s.store.putRegistry(activate(r1, "m2", T0 + 30 * DAY, s.store))
        if (bind) s.binding.record = BoundModel("m2", Sha256.fingerprint(bytesOf("m2")))
    }

    private fun request(timestamp: Long, baselineU: Double = 0.3, host: String = HOST) = MlSmbRequest(
        hostId = host, hostBaselineVersion = 1, timestamp = timestamp, bgMgdl = 150.0, bgTimestamp = timestamp,
        deltaMgdl5m = 2.0, shortAvgDeltaMgdl5m = 1.5, longAvgDeltaMgdl5m = 1.0, iobU = 1.5, cobG = 0.0,
        targetBgMgdl = 100.0, sensUsedMgdlPerU = 50.0, sensitivityRatio = 1.0, profileIsfMgdlPerU = 50.0,
        profileIcGPerU = 10.0, profileBasalUPerH = 0.8, insulinEndHours = 6.0, baselineSmbU = baselineU,
        eventualBgMgdl = 160.0, predBg30Mgdl = 155.0, predCurve = null, maxIobU = 6.0, smbIntervalMin = 3,
        headMode = MlHeadMode.RESIDUAL,
    )

    /** First tick posts the load (no model yet), the load runs, then the tick under test. */
    private fun TestScope.loadThenAnswer(s: Setup, request: MlSmbRequest = request(clock)): MlResidualPath.Answer {
        val first = s.path.answer(request(clock - 5 * MINUTE), clock - 5 * MINUTE)
        assertNull(first.adjustment) // one tick of delay: the files are read off the tick
        runCurrent()
        return s.path.answer(request, clock)
    }

    // ---- what turns the path off ----------------------------------------------------------------

    @Test
    fun switch_or_plugin_off_gives_null_and_never_runs_a_model() = runTest {
        val s = setup(switchOn = { false })
        twoActivated(s)
        val answer = loadThenAnswer(s)
        assertNull(answer.adjustment)
        assertEquals(MlSample.Phase.BASELINE, answer.decision.phase)
        assertEquals(MlResidualPath.OUTCOME_SWITCH_OFF, s.path.lastOutcome())
        assertEquals(0, s.kernel.predictions)
    }

    @Test
    fun no_model_gives_null() = runTest {
        val s = setup()
        val answer = loadThenAnswer(s)
        assertNull(answer.adjustment)
        assertEquals(MlSample.DecisionOrigin.BASELINE, answer.decision.decisionOrigin)
        assertEquals("no_model:NO_MODEL", s.path.lastOutcome())
    }

    @Test
    fun a_model_in_silent_evaluation_is_never_run_on_the_tick() = runTest {
        val s = setup()
        s.store.putRegistry(ready(empty(), "s1", T0, s.store))
        val answer = loadThenAnswer(s)
        assertNull(answer.adjustment)
        assertEquals(MlSample.Phase.BASELINE, answer.decision.phase)
        assertEquals("no_model:${MlResidualPath.NOT_ACTIVE}", s.path.lastOutcome())
        assertEquals(0, s.kernel.predictions)
    }

    @Test
    fun an_active_model_not_turned_on_here_never_changes_a_dose() = runTest {
        val s = setup()
        twoActivated(s, bind = false)
        val answer = loadThenAnswer(s)
        assertNull(answer.adjustment)
        assertEquals(MlSample.Phase.ACTIVE, answer.decision.phase)
        assertEquals(MlSample.DecisionOrigin.BASELINE, answer.decision.decisionOrigin)
        assertEquals(MlResidualPath.OUTCOME_ACTIVE_BLOCKED + ModelSnapshot.BLOCK_NOT_BOUND, s.path.lastOutcome())
        assertEquals(0, s.kernel.predictions)
    }

    @Test
    fun no_kernel_means_no_model_is_loaded_and_null() = runTest {
        val s = setup(kernelOverride = UnavailableAimiMlKernel("synthetic: no library"))
        twoActivated(s)
        val answer = loadThenAnswer(s)
        assertNull(answer.adjustment)
        assertTrue(s.path.lastOutcome()!!.startsWith(MlResidualPath.OUTCOME_NO_MODEL))
    }

    @Test
    fun a_host_smb_of_zero_gives_null_so_the_model_never_creates_an_smb() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(0.5f) }
        val answer = loadThenAnswer(s, request(clock, baselineU = 0.0))
        assertNull(answer.adjustment)
        assertEquals(MlResidualPath.OUTCOME_BASELINE_ZERO, s.path.lastOutcome())
        assertEquals(0, s.kernel.predictions)
        assertEquals(0, s.holder.pendingVetoTicks())
    }

    // ---- the cap and the clamp ------------------------------------------------------------------

    @Test
    fun a_large_positive_output_is_clamped_to_the_cap_and_marks_the_tick() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(0.5f) }
        val answer = loadThenAnswer(s)
        val adjustment = assertNotNull(answer.adjustment)
        // Host SMB 0.3 U: cap = min(0.05 ; 0.25 x 0.3) = 0.05 U, context covered.
        assertEquals(0.05, adjustment.adjustmentU, 1e-9)
        assertEquals(0.05, adjustment.capU, 1e-9)
        assertEquals("m2", adjustment.modelId)
        assertEquals(MlSample.Phase.ACTIVE, answer.decision.phase)
        assertEquals(MlSample.DecisionOrigin.ML, answer.decision.decisionOrigin)
        assertEquals(0.05, answer.decision.predictedActiveU!!, 1e-9)
        assertEquals(0.05, answer.decision.adjustmentCapU!!, 1e-9)
        assertEquals("m2", answer.decision.activeModelId)
        assertEquals(MlResidualPath.OUTCOME_ACTIVE, s.path.lastOutcome())
        assertEquals(1, s.holder.pendingVetoTicks())
    }

    @Test
    fun a_large_negative_output_is_clamped_to_minus_the_cap() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(-0.5f) }
        assertEquals(-0.05, assertNotNull(loadThenAnswer(s).adjustment).adjustmentU, 1e-9)
    }

    @Test
    fun a_small_host_smb_gives_a_quarter_of_it_as_cap() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(0.5f) }
        val adjustment = assertNotNull(loadThenAnswer(s, request(clock, baselineU = 0.1)).adjustment)
        assertEquals(0.025, adjustment.capU, 1e-9)
        assertEquals(0.025, adjustment.adjustmentU, 1e-9)
    }

    @Test
    fun an_output_inside_the_cap_is_used_as_it_is() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(0.01f) }
        assertEquals(0.01, assertNotNull(loadThenAnswer(s).adjustment).adjustmentU, 1e-6)
    }

    @Test
    fun a_context_with_some_data_halves_the_cap() = runTest {
        val s = setup()
        twoActivated(s)
        s.coverage.level = CoverageLevel.POOR
        s.kernel.residual = { KernelResult.Ok(0.5f) }
        val adjustment = assertNotNull(loadThenAnswer(s).adjustment)
        assertEquals(0.025, adjustment.capU, 1e-9)
        assertEquals(0.025, adjustment.adjustmentU, 1e-9)
    }

    @Test
    fun a_context_without_enough_data_gives_null_without_running_the_model() = runTest {
        val s = setup()
        twoActivated(s)
        s.coverage.level = CoverageLevel.ABSENT
        val answer = loadThenAnswer(s)
        assertNull(answer.adjustment)
        assertEquals(MlSample.Phase.ACTIVE, answer.decision.phase)
        assertEquals(MlSample.DecisionOrigin.BASELINE, answer.decision.decisionOrigin)
        assertEquals("${MlResidualPath.OUTCOME_CONTEXT_OFF}OTHER", s.path.lastOutcome())
        assertEquals(0, s.kernel.predictions)
    }

    @Test
    fun an_unknown_level_or_an_unknown_context_gives_null() = runTest {
        val s = setup()
        twoActivated(s)
        s.coverage.level = null
        assertNull(loadThenAnswer(s).adjustment)
        assertEquals("${MlResidualPath.OUTCOME_CONTEXT_OFF}OTHER", s.path.lastOutcome())
        s.coverage.level = CoverageLevel.COVERED
        s.facts.context = null
        clock += MINUTE
        assertNull(s.path.answer(request(clock), clock).adjustment)
        assertEquals(MlResidualPath.OUTCOME_CONTEXT_UNKNOWN, s.path.lastOutcome())
        assertEquals(0, s.kernel.predictions)
    }

    @Test
    fun a_missing_required_feature_gives_null() = runTest {
        val s = setup()
        twoActivated(s)
        s.facts.tdd = null
        assertNull(loadThenAnswer(s).adjustment)
        assertTrue(s.path.lastOutcome()!!.startsWith("${MlResidualPath.OUTCOME_FALLBACK}REQUIRED_FEATURE_MISSING"))
        assertEquals(0, s.kernel.predictions)
    }

    @Test
    fun a_kernel_failure_gives_null_and_keeps_the_model() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Failed(KernelFailure.INTERNAL, "synthetic") }
        assertNull(loadThenAnswer(s).adjustment)
        assertEquals("${MlResidualPath.OUTCOME_KERNEL}INTERNAL", s.path.lastOutcome())
        runCurrent()
        assertEquals("m2", s.store.registry().active?.modelId)
    }

    @Test
    fun a_value_that_is_not_finite_stops_the_model_and_restores_the_previous_one() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(Float.NaN) }
        assertNull(loadThenAnswer(s).adjustment)
        assertEquals(MlResidualPath.OUTCOME_NON_FINITE, s.path.lastOutcome())
        runCurrent()
        val registry = s.store.registry()
        assertEquals(ModelState.QUARANTINED, registry.byId("m2")?.state)
        assertEquals("m1", registry.active?.modelId)
    }

    // ---- live hypo veto --------------------------------------------------------------------------

    /** m2 gives [output] on one tick with a host SMB of [baselineU]. Returns the tick time. */
    private fun TestScope.oneActiveTick(s: Setup, output: Float, baselineU: Double = 0.3): Long {
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(output) }
        assertNotNull(loadThenAnswer(s, request(clock, baselineU)).adjustment)
        assertEquals(1, s.holder.pendingVetoTicks())
        return clock
    }

    /** Moves the clock to [timeMs] with the model off for the tick (host SMB 0), and lets the worker run. */
    private fun TestScope.checkAt(s: Setup, timeMs: Long) {
        clock = timeMs
        s.path.answer(request(clock, baselineU = 0.0), clock)
        runCurrent()
    }

    @Test
    fun a_low_after_an_increase_stops_the_model_and_restores_the_previous_one() = runTest {
        val s = setup()
        val tick = oneActiveTick(s, 0.5f)
        s.history.glucose = listOf(GlucoseEntry(tick + 30 * MINUTE, 65.0))
        checkAt(s, tick + 61 * MINUTE)

        val registry = s.store.registry()
        val m2 = assertNotNull(registry.byId("m2"))
        assertEquals(ModelState.RETIRED, m2.state)
        assertEquals(DecisionCode.BASELINE_ONLY_AUDIT, m2.decisionCode)
        assertEquals(DecisionBy.VETO, m2.decisionBy)
        assertNotNull(m2.safetyStoppedAtMs)
        assertEquals("m1", registry.active?.modelId)
        assertEquals(DecisionCode.ROLLBACK_AUTO, registry.active?.decisionCode)
        assertEquals(BoundModel("m1", Sha256.fingerprint(bytesOf("m1"))), s.binding.record)
        assertEquals(0, s.holder.pendingVetoTicks())
    }

    @Test
    fun an_increase_of_two_hundredths_of_a_unit_is_no_veto() = runTest {
        val s = setup()
        // Host SMB 0.08 U: cap = 0.02 U, so a(t) = 0.02 U, not above the 0.02 U of the rule.
        val tick = oneActiveTick(s, 0.5f, baselineU = 0.08)
        s.history.glucose = listOf(GlucoseEntry(tick + 30 * MINUTE, 60.0))
        checkAt(s, tick + 61 * MINUTE)
        assertEquals("m2", s.store.registry().active?.modelId)
    }

    @Test
    fun a_low_after_a_decrease_is_no_veto() = runTest {
        val s = setup()
        val tick = oneActiveTick(s, -0.5f)
        s.history.glucose = listOf(GlucoseEntry(tick + 30 * MINUTE, 60.0))
        checkAt(s, tick + 61 * MINUTE)
        assertEquals("m2", s.store.registry().active?.modelId)
    }

    @Test
    fun the_live_veto_still_runs_after_the_switch_is_turned_off() = runTest {
        var on = true
        val s = setup(switchOn = { on })
        val tick = oneActiveTick(s, 0.5f)
        on = false
        s.history.glucose = listOf(GlucoseEntry(tick + 30 * MINUTE, 65.0))
        checkAt(s, tick + 61 * MINUTE)
        assertEquals(DecisionCode.BASELINE_ONLY_AUDIT, s.store.registry().byId("m2")?.decisionCode)
    }

    // ---- gestures --------------------------------------------------------------------------------

    @Test
    fun the_user_turns_a_ready_model_on_and_off() = runTest {
        val s = setup()
        s.store.putRegistry(ready(empty(), "r1", T0, s.store))

        assertEquals(ModelGestureResult.DONE, s.holder.turnOnByUser("r1"))
        assertEquals("r1", s.store.registry().active?.modelId)
        assertEquals(DecisionBy.USER, s.store.registry().active?.decisionBy)
        assertEquals(BoundModel("r1", Sha256.fingerprint(bytesOf("r1"))), s.binding.record)

        assertEquals(ModelGestureResult.DONE, s.holder.turnOffByUser())
        val r1 = assertNotNull(s.store.registry().byId("r1"))
        assertEquals(ModelState.RETIRED, r1.state)
        assertEquals(DecisionCode.BASELINE_ONLY_MANUAL, r1.decisionCode)
        assertNull(s.binding.record)
    }

    @Test
    fun a_model_in_silent_evaluation_cannot_be_turned_on() = runTest {
        val s = setup()
        s.store.putRegistry(add(empty(), "s1", T0, s.store))
        assertEquals(ModelGestureResult.LIST_CHANGED, s.holder.turnOnByUser("s1"))
        assertNull(s.store.registry().active)
        assertNull(s.binding.record)
    }

    @Test
    fun a_model_turned_on_by_the_user_adjusts_the_next_ticks() = runTest {
        val s = setup()
        s.store.putRegistry(ready(empty(), "r1", T0, s.store))
        s.kernel.residual = { KernelResult.Ok(0.03f) }
        assertEquals(ModelGestureResult.DONE, s.holder.turnOnByUser("r1"))
        val adjustment = assertNotNull(loadThenAnswer(s).adjustment)
        assertEquals("r1", adjustment.modelId)
        assertEquals(0.03, adjustment.adjustmentU, 1e-6)
    }
}
