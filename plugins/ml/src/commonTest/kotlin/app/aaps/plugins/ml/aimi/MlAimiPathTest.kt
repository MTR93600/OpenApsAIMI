// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.aimi

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.aps.ml.MlValueState
import app.aaps.plugins.aimilearning.enrich.SampleContext
import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.progress.CoverageLevel
import app.aaps.plugins.aimilearning.registry.DecisionBy
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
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
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.tdd.TddFeatures
import app.aaps.plugins.ml.MlTickDecision
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.residual.GlucoseHistory
import app.aaps.plugins.ml.residual.MemoryBinding
import app.aaps.plugins.ml.residual.MemoryFileStore
import app.aaps.plugins.ml.residual.MlCoverageFacts
import app.aaps.plugins.ml.residual.MlResidualModelHolder
import app.aaps.plugins.ml.residual.ResidualHost
import app.aaps.plugins.ml.residual.ResidualKernel
import app.aaps.plugins.ml.serving.BoundModel
import app.aaps.plugins.ml.serving.MlSmbTickFacts
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The AIMI serving path of spec 7 D7-18 ([MlAimiPath]) with the real AIMI holder, a fake kernel and
 * a store in memory: the dose is the UAM model value corrected by the capped output of the RESIDUAL
 * model, `clamp(B + clamp(r ; -cap ; cap) ; 0 ; maxSMB)`. Synthetic models and ticks only.
 */
class MlAimiPathTest {

    private val minute = 60_000L
    private val day = 24L * 60L * minute
    private val t0 = 1_800_000_000_000L
    private var clock = t0 + 60 * day
    private val host = HostModelKind.HOST_AIMI
    private val reference = ResidualTrainingReference(medianLabelU = 0.0, meanLabelU = 0.0)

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
        val path: MlAimiPath,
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
        trialId: () -> String? = { null },
        onDirect: (Long, Double) -> Unit = { _, _ -> },
    ): Setup {
        val kernel = ResidualKernel()
        val store = MemoryFileStore()
        val facts = FakeFacts()
        val coverage = FakeCoverage()
        val binding = MemoryBinding()
        val history = GlucoseHistory()
        val holder = MlResidualModelHolder(
            host = ResidualHost.AIMI, store = { store }, kernel = { kernel }, binding = binding, history = history,
            scope = backgroundScope, now = { clock }, log = {}, logError = {},
        )
        val path = MlAimiPath(
            holder, facts, coverage, isInferenceOn = switchOn, timeZone = { TimeZone.UTC }, log = {},
            trialModelId = trialId, onDirect = onDirect,
        )
        return Setup(path, holder, kernel, store, facts, coverage, binding, history)
    }

    // ---- registry fixtures --------------------------------------------------------------------

    private fun bytesOf(id: String) = "synthetic-aimi-$id".encodeToByteArray()

    private fun challenger(id: String) = NewChallenger(
        modelId = id,
        schemaId = AimiUamFeatureSchemaV1.SCHEMA_ID,
        headMode = HeadMode.RESIDUAL,
        modelVersion = 1,
        formatVersion = 1,
        trainingRunId = "run-$id",
        datasetFingerprint = Sha256.fingerprint("corpus-$id".encodeToByteArray()),
        artifactSha256 = Sha256.fingerprint(bytesOf(id)),
        artifactSizeBytes = bytesOf(id).size.toLong(),
        blockMask = 0,
        stepsMissingPermille = 0,
        trainingReference = reference,
    )

    private fun applied(o: RegistryOutcome) = (o as RegistryOutcome.Applied).registry

    private fun empty() = assertNotNull(ModelRegistry.empty(host))

    private fun add(r: ModelRegistry, id: String, now: Long, store: MemoryFileStore): ModelRegistry {
        store.files[assertNotNull(ModelPaths.modelFile(host, id))] = bytesOf(id)
        return applied(RegistryMachine.addChallenger(r, challenger(id), now))
    }

    private fun goodEvidence(start: Long) = ResidualShadowEvidence(
        fromMs = start, toMs = start + 14 * day, predictions = 4_000, modelMaeU = 0.10, constantMaeU = 0.20,
        modelRmseU = 0.12, constantRmseU = 0.25,
        hypo = HypoVetoSummary(hypoSetTicks = 12, vetoEvents = 0, maxExcessU = 0.01, worstTickMs = start + day),
        recordedAtMs = start + 14 * day,
    )

    private fun activate(r: ModelRegistry, id: String, start: Long, store: MemoryFileStore): ModelRegistry {
        var reg = add(r, id, start, store)
        val end = start + 14 * day
        reg = applied(RegistryMachine.recordResidualShadowEvidence(reg, id, goodEvidence(start), end))
        reg = applied(RegistryMachine.promoteToReady(reg, id, end))
        return applied(RegistryMachine.activateByUser(reg, id, Sha256.fingerprint(bytesOf(id)), bytesOf(id).size.toLong(), end))
    }

    private fun MemoryFileStore.putRegistry(r: ModelRegistry) {
        files[assertNotNull(ModelPaths.registryFile(host))] = ModelRegistryJson.encode(r).encodeToByteArray()
    }

    private fun MemoryFileStore.registry(): ModelRegistry = assertNotNull(RegistryFiles.load(this, host))

    /** m1 turned on, then m2 turned on: m2 ACTIVE and turned on on this phone, m1 RETIRED. */
    private fun twoActivated(s: Setup) {
        val r1 = activate(empty(), "m1", t0, s.store)
        s.store.putRegistry(activate(r1, "m2", t0 + 30 * day, s.store))
        s.binding.record = BoundModel("m2", Sha256.fingerprint(bytesOf("m2")))
    }

    /** Only the challenger s1, in SHADOW. */
    private fun shadowOnly(s: Setup) {
        s.store.putRegistry(add(empty(), "s1", t0 + 50 * day, s.store))
    }

    private fun request(timestamp: Long, uamModelU: Double = 0.6, maxSmb: Double? = 1.0, hostId: String = host) = MlSmbRequest(
        hostId = hostId, hostBaselineVersion = 3, timestamp = timestamp, bgMgdl = 150.0, bgTimestamp = timestamp,
        deltaMgdl5m = 2.0, shortAvgDeltaMgdl5m = 1.5, longAvgDeltaMgdl5m = 1.0, iobU = 1.2, cobG = 0.0,
        targetBgMgdl = 100.0, sensUsedMgdlPerU = 45.0, sensitivityRatio = 1.0, profileIsfMgdlPerU = 50.0,
        profileIcGPerU = 10.0, profileBasalUPerH = 0.8, insulinEndHours = 5.0, baselineSmbU = uamModelU,
        eventualBgMgdl = 160.0, predBg30Mgdl = 155.0, predCurve = null, maxIobU = 6.0, smbIntervalMin = 3,
        stepsAvailable = false, mealSignalAgeMin = 120, headMode = MlHeadMode.VALUE, maxSmbU = maxSmb,
    )

    /** First tick posts the load (no model yet), the load runs, then the tick under test. */
    private fun TestScope.loadThenAnswer(s: Setup, request: MlSmbRequest = request(clock)): MlAimiPath.Answer {
        assertNull(s.path.answer(request(clock - 5 * minute), clock - 5 * minute).value)
        runCurrent()
        return s.path.answer(request, clock)
    }

    // ---- direct trial (spec 7 D7-19) ----------------------------------------------------------

    @Test
    fun the_direct_formula_has_no_stage_0_cap() {
        assertEquals(1.4, MlAimiPath.composeDirect(0.6, 0.8, 2.0), 1e-12)
        assertEquals(0.1, MlAimiPath.composeDirect(0.6, -0.5, 2.0), 1e-12)
        assertEquals(0.0, MlAimiPath.composeDirect(0.6, -1.0, 2.0), 1e-12)
        assertEquals(1.0, MlAimiPath.composeDirect(0.6, 0.8, 1.0), 1e-12)
        assertEquals(0.3, MlAimiPath.composeDirect(-0.2, 0.3, 1.0), 1e-12)
    }

    /**
     * The field that makes a direct trial findable in the sample table.
     *
     * Without it a trial row and an ordinary ACTIVE row are identical - same phase, same decision
     * origin, a value and a model id - so no measurement of a trial was possible, and a row that
     * contradicts the code could not be told from one that does not.
     */
    @Test
    fun the_decision_carries_the_outcome_code_of_the_tick() = runTest {
        val s = setup(trialId = { "s1" }, onDirect = { _, _ -> })
        shadowOnly(s)
        s.kernel.residual = { KernelResult.Ok(0.3f) }

        // First tick: no answer yet, and the decision still says why rather than leaving it blank.
        val first = clock - 5 * minute
        val firstOutcome = s.path.answer(request(first), first).decision.tickOutcome
        assertNotNull(firstOutcome, "a run with no answer still carries its reason")
        assertNotEquals(MlAimiPath.OUTCOME_TRIAL, firstOutcome)
        runCurrent()

        // Second tick: the trial answers, and the row can now be found as a trial.
        assertEquals(MlAimiPath.OUTCOME_TRIAL, s.path.answer(request(clock), clock).decision.tickOutcome)

        // A run the host asked for nothing on: the reason is recorded, not left to be guessed.
        val zero = clock + 5 * minute
        assertEquals(MlAimiPath.OUTCOME_BASELINE_ZERO, s.path.answer(request(zero, uamModelU = 0.0), zero).decision.tickOutcome)
    }

    /**
     * The evidence the status screen reads. Without it the screen worked out whether a model was in
     * production from settings, and announced a trial that was setting nothing - so this has to be
     * written by the tick itself, on the tick, or the screen goes back to guessing.
     */
    @Test
    fun the_path_records_which_model_answered_and_on_which_run() = runTest {
        val s = setup(trialId = { "s1" }, onDirect = { _, _ -> })
        shadowOnly(s)
        s.kernel.residual = { KernelResult.Ok(0.3f) }

        assertNull(s.path.lastAnswer(), "nothing has run yet")
        assertNull(s.path.lastTickMs(), "nothing has run yet")

        // First tick: the trial model is not loaded, so the usual path answers and the trial does not.
        val first = clock - 5 * minute
        assertNull(s.path.answer(request(first), first).value)
        assertEquals(first, s.path.lastTickMs(), "the run is recorded even when no model answers")
        assertNull(s.path.lastAnswer(), "no model gave the value on that run")
        runCurrent()

        // Second tick: the model is loaded and answers. Both stamps now agree, which is what the
        // screen reads as "in production".
        assertNotNull(s.path.answer(request(clock), clock).value)
        val answer = assertNotNull(s.path.lastAnswer())
        assertEquals("s1", answer.modelId)
        assertEquals(MlAimiPath.OUTCOME_TRIAL, answer.outcome)
        assertEquals(clock, answer.atMs)
        assertEquals(clock, s.path.lastTickMs())
    }

    /**
     * A run the switch refused still moves the tick stamp, so an older answer stops counting. That
     * is what stops the screen from showing a trial as in production after it has gone quiet.
     */
    @Test
    fun a_run_that_gives_no_answer_leaves_the_old_answer_behind_the_tick() = runTest {
        var on = true
        val s = setup(switchOn = { on }, trialId = { "s1" }, onDirect = { _, _ -> })
        shadowOnly(s)
        s.kernel.residual = { KernelResult.Ok(0.3f) }
        val first = clock - 5 * minute
        s.path.answer(request(first), first)
        runCurrent()
        assertNotNull(s.path.answer(request(clock), clock).value)
        assertEquals(s.path.lastTickMs(), s.path.lastAnswer()!!.atMs, "in production")

        on = false
        val later = clock + 5 * minute
        assertNull(s.path.answer(request(later), later).value)
        assertEquals(later, s.path.lastTickMs())
        assertEquals(clock, s.path.lastAnswer()!!.atMs, "the old answer is kept, but it is now behind the tick")
    }

    @Test
    fun the_trial_model_answers_directly_without_the_cap_even_in_shadow() = runTest {
        val direct = mutableListOf<Pair<Long, Double>>()
        val s = setup(trialId = { "s1" }, onDirect = { ms, u -> direct += ms to u })
        shadowOnly(s)
        s.kernel.residual = { KernelResult.Ok(0.3f) }
        // The first tick posts the load and the trial model is not loaded yet: the usual path answers.
        assertNull(s.path.answer(request(clock - 5 * minute), clock - 5 * minute).value)
        runCurrent()
        val answer = s.path.answer(request(clock), clock)
        val value = assertNotNull(answer.value)
        assertEquals(0.9, value.valueU, 1e-6) // 0.6 + 0.3, no 0.05 U cap
        assertEquals(MlValueState.ACTIVE, value.state)
        assertTrue(value.direct)
        assertEquals("s1", value.modelId)
        assertEquals(MlSample.DecisionOrigin.ML, answer.decision.decisionOrigin)
        assertEquals("s1", answer.decision.activeModelId)
        assertNull(answer.decision.adjustmentCapU)
        assertEquals(MlAimiPath.OUTCOME_TRIAL, s.path.lastOutcome())
        assertEquals(listOf(clock to 0.9), direct.map { it.first to (round(it.second * 1e6) / 1e6) })
    }

    /**
     * Spec 7 D7-18: with a host value of 0 the model never creates an SMB. D7-19 did not repeat the
     * rule, so the trial could return clamp(0 + r ; 0 ; maxSMB) and give insulin on a tick where
     * AIMI asked for none.
     */
    @Test
    fun the_trial_gives_no_answer_when_the_host_asks_for_no_smb() = runTest {
        val direct = mutableListOf<Pair<Long, Double>>()
        val s = setup(trialId = { "s1" }, onDirect = { ms, u -> direct += ms to u })
        shadowOnly(s)
        s.kernel.residual = { KernelResult.Ok(0.3f) }
        assertNull(s.path.answer(request(clock - 5 * minute), clock - 5 * minute).value)
        runCurrent()

        val answer = s.path.answer(request(clock, uamModelU = 0.0), clock)

        assertNull(answer.value)
        assertEquals(MlAimiPath.OUTCOME_BASELINE_ZERO, s.path.lastOutcome())
        assertTrue(direct.isEmpty())
    }

    /** As on the ACTIVE path (D7-14): a model that answers with no number is stopped, not retried. */
    @Test
    fun a_trial_model_that_answers_with_no_number_is_quarantined() = runTest {
        val s = setup(trialId = { "s1" })
        shadowOnly(s)
        s.kernel.residual = { KernelResult.Ok(Float.NaN) }
        assertNull(s.path.answer(request(clock - 5 * minute), clock - 5 * minute).value)
        runCurrent()

        val answer = s.path.answer(request(clock), clock)

        assertNull(answer.value)
        assertEquals(MlAimiPath.OUTCOME_NON_FINITE, s.path.lastOutcome())
        runCurrent()
        assertTrue(s.holder.snapshot().models["s1"] == null, "the model is no longer served")
    }

    @Test
    fun without_a_trial_the_shadow_model_is_only_recorded() = runTest {
        val s = setup()
        shadowOnly(s)
        s.kernel.residual = { KernelResult.Ok(0.3f) }
        val answer = loadThenAnswer(s)
        val value = assertNotNull(answer.value)
        assertEquals(MlValueState.SHADOW, value.state)
        assertFalse(value.direct)
        assertEquals(0.65, value.valueU, 1e-6) // capped as before
    }

    // ---- composition --------------------------------------------------------------------------

    @Test
    fun the_formula_bounds_the_correction_then_the_dose() {
        assertEquals(0.65, MlAimiPath.compose(0.6, 1.0, 0.05, 1.0), 1e-12)
        assertEquals(0.55, MlAimiPath.compose(0.6, -1.0, 0.05, 1.0), 1e-12)
        assertEquals(0.62, MlAimiPath.compose(0.6, 0.02, 0.05, 1.0), 1e-12)
        assertEquals(1.0, MlAimiPath.compose(0.98, 1.0, 0.05, 1.0), 1e-12)
        assertEquals(0.0, MlAimiPath.compose(0.01, -1.0, 0.05, 1.0), 1e-12)
    }

    @Test
    fun an_active_model_adds_at_most_the_cap_to_the_uam_model_value() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(1.0f) }
        val answer = loadThenAnswer(s)
        val value = assertNotNull(answer.value)
        // B = 0.6 U, cap = min(0.05 ; 25 % of 0.6) x 1 = 0.05 U.
        assertEquals(0.65, value.valueU, 1e-9)
        assertEquals(MlValueState.ACTIVE, value.state)
        assertEquals("m2", value.modelId)
        assertEquals(MlSample.DecisionOrigin.ML, answer.decision.decisionOrigin)
        assertEquals(MlSample.Phase.ACTIVE, answer.decision.phase)
        assertEquals(0.65, answer.decision.pluginValueU!!, 1e-9)
        assertEquals(0.05, answer.decision.adjustmentCapU!!, 1e-9)
        assertEquals(MlAimiPath.OUTCOME_ACTIVE, s.path.lastOutcome())
    }

    @Test
    fun a_negative_output_removes_insulin_within_the_cap() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(-1.0f) }
        assertEquals(0.55, assertNotNull(loadThenAnswer(s).value).valueU, 1e-9)
    }

    @Test
    fun the_uam_model_value_is_bounded_to_max_smb_before_the_correction() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(-1.0f) }
        // UAM model 1.5 U above maxSMB 1.0 U: B = 1.0, cap 0.05, value 0.95.
        assertEquals(0.95, assertNotNull(loadThenAnswer(s, request(clock, uamModelU = 1.5)).value).valueU, 1e-9)
    }

    @Test
    fun the_dose_never_goes_above_max_smb() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(1.0f) }
        assertEquals(1.0, assertNotNull(loadThenAnswer(s, request(clock, uamModelU = 0.98)).value).valueU, 1e-9)
    }

    @Test
    fun a_poor_context_halves_the_cap() = runTest {
        val s = setup()
        twoActivated(s)
        s.coverage.level = CoverageLevel.POOR
        s.kernel.residual = { KernelResult.Ok(1.0f) }
        assertEquals(0.625, assertNotNull(loadThenAnswer(s).value).valueU, 1e-9)
    }

    // ---- what gives no answer -------------------------------------------------------------------

    @Test
    fun a_uam_model_value_of_zero_gives_no_answer_and_never_calls_the_kernel() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(1.0f) }
        assertNull(loadThenAnswer(s, request(clock, uamModelU = 0.0)).value)
        assertEquals(MlAimiPath.OUTCOME_BASELINE_ZERO, s.path.lastOutcome())
        clock += minute
        assertNull(s.path.answer(request(clock, uamModelU = Double.NaN), clock).value)
        assertEquals(MlAimiPath.OUTCOME_BASELINE_ZERO, s.path.lastOutcome())
        assertEquals(0, s.kernel.predictions)
    }

    @Test
    fun an_unknown_max_smb_gives_no_answer() = runTest {
        val s = setup()
        twoActivated(s)
        assertNull(loadThenAnswer(s, request(clock, maxSmb = null)).value)
        assertEquals(MlAimiPath.OUTCOME_MAX_SMB_UNKNOWN, s.path.lastOutcome())
        assertEquals(0, s.kernel.predictions)
    }

    @Test
    fun an_absent_context_or_an_unknown_one_gives_no_answer() = runTest {
        val s = setup()
        twoActivated(s)
        s.coverage.level = CoverageLevel.ABSENT
        assertNull(loadThenAnswer(s).value)
        assertEquals("${MlAimiPath.OUTCOME_CONTEXT_OFF}OTHER", s.path.lastOutcome())
        s.coverage.level = CoverageLevel.COVERED
        s.facts.context = null
        clock += minute
        assertNull(s.path.answer(request(clock), clock).value)
        assertEquals(MlAimiPath.OUTCOME_CONTEXT_UNKNOWN, s.path.lastOutcome())
        assertEquals(0, s.kernel.predictions)
    }

    @Test
    fun a_missing_required_feature_gives_no_answer() = runTest {
        val s = setup()
        twoActivated(s)
        s.facts.tdd = null
        assertNull(loadThenAnswer(s).value)
        assertTrue(s.path.lastOutcome()!!.startsWith("${MlAimiPath.OUTCOME_FALLBACK}REQUIRED_FEATURE_MISSING"))
    }

    @Test
    fun switch_off_or_another_host_never_runs_a_model() = runTest {
        val s = setup(switchOn = { false })
        twoActivated(s)
        assertNull(loadThenAnswer(s).value)
        assertEquals(MlAimiPath.OUTCOME_SWITCH_OFF, s.path.lastOutcome())
        val other = setup()
        twoActivated(other)
        assertNull(other.path.answer(request(clock, hostId = HostModelKind.HOST_OPENAPS_SMB), clock).value)
        // The decision now carries WHY the path gave nothing, so the stored row says it too.
        val otherHost = other.path.answer(request(clock, hostId = HostModelKind.HOST_OPENAPS_SMB), clock).decision
        assertEquals(MlTickDecision.BASELINE.copy(tickOutcome = MlAimiPath.OUTCOME_NOT_VALUE_HOST), otherHost)
        assertEquals(0, s.kernel.predictions + other.kernel.predictions)
    }

    @Test
    fun no_registry_gives_no_answer() = runTest {
        val s = setup()
        assertNull(loadThenAnswer(s).value)
        assertTrue(s.path.lastOutcome()!!.startsWith(MlAimiPath.OUTCOME_NO_MODEL))
    }

    // ---- shadow --------------------------------------------------------------------------------

    @Test
    fun a_shadow_model_answers_in_state_shadow_and_is_only_recorded() = runTest {
        val s = setup()
        shadowOnly(s)
        s.kernel.residual = { KernelResult.Ok(-1.0f) }
        val answer = loadThenAnswer(s)
        val value = assertNotNull(answer.value)
        assertEquals(MlValueState.SHADOW, value.state)
        assertEquals(0.55, value.valueU, 1e-9)
        assertEquals(MlSample.DecisionOrigin.SHADOW_BASELINE, answer.decision.decisionOrigin)
        assertEquals(0.55, answer.decision.predictedShadowU!!, 1e-9)
        assertEquals("s1", answer.decision.shadowModelId)
        assertNull(answer.decision.predictedActiveU)
        assertEquals(MlAimiPath.OUTCOME_SHADOW, s.path.lastOutcome())
    }

    // ---- safety ---------------------------------------------------------------------------------

    @Test
    fun a_value_that_is_not_finite_stops_the_active_model_and_restores_the_previous_one() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(Float.NaN) }
        assertNull(loadThenAnswer(s).value)
        assertEquals(MlAimiPath.OUTCOME_NON_FINITE, s.path.lastOutcome())
        runCurrent()
        val registry = s.store.registry()
        assertEquals(ModelState.QUARANTINED, registry.byId("m2")?.state)
        assertEquals("m1", registry.active?.modelId)
    }

    @Test
    fun a_low_after_an_added_dose_stops_the_model() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(1.0f) }
        assertNotNull(loadThenAnswer(s).value)
        assertEquals(1, s.holder.pendingVetoTicks())
        val tick = clock
        s.history.glucose = listOf(GlucoseEntry(tick + 30 * minute, 65.0))
        clock = tick + 61 * minute
        s.path.answer(request(clock, uamModelU = 0.0), clock)
        runCurrent()
        val m2 = assertNotNull(s.store.registry().byId("m2"))
        assertEquals(ModelState.RETIRED, m2.state)
        assertEquals(DecisionBy.VETO, m2.decisionBy)
        assertEquals("m1", s.store.registry().active?.modelId)
    }

    @Test
    fun a_low_after_a_removed_dose_is_no_veto() = runTest {
        val s = setup()
        twoActivated(s)
        s.kernel.residual = { KernelResult.Ok(-1.0f) }
        assertNotNull(loadThenAnswer(s).value)
        val tick = clock
        s.history.glucose = listOf(GlucoseEntry(tick + 30 * minute, 60.0))
        clock = tick + 61 * minute
        s.path.answer(request(clock, uamModelU = 0.0), clock)
        runCurrent()
        assertEquals("m2", s.store.registry().active?.modelId)
    }
}
