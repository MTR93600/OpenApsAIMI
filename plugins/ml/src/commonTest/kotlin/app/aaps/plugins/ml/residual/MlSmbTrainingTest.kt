// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.plugins.aimilearning.corpus.residual.ResidualCorpusBuilder
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelPaths
import app.aaps.plugins.aimilearning.registry.ModelState
import app.aaps.plugins.aimilearning.registry.RegistryFiles
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RefusalReason
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import app.aaps.plugins.aimilearning.training.TrainingOutcome
import app.aaps.plugins.aimilearning.training.TrainingOutcomeKind
import app.aaps.plugins.ml.hostRegimeIds
import app.aaps.plugins.ml.residual.ResidualFixtures.DAY
import app.aaps.plugins.ml.residual.ResidualFixtures.ENOUGH_ROWS
import app.aaps.plugins.ml.residual.ResidualFixtures.HOST
import app.aaps.plugins.ml.residual.ResidualFixtures.HOUR
import app.aaps.plugins.ml.residual.ResidualFixtures.T0
import app.aaps.plugins.ml.toResidualCorpusSample
import app.aaps.plugins.ml.toSmbTickValues
import app.aaps.plugins.ml.training.MlTrainingCheck
import app.aaps.plugins.ml.training.MlTrainingHost
import app.aaps.plugins.ml.training.MlTrainingWorker
import app.aaps.plugins.ml.training.readResidualCorpus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The OpenAPS SMB (RESIDUAL) training: corpus, reference and registry. Synthetic samples only. */
class MlSmbTrainingTest {

    private val store = MemoryFileStore()
    private val kernel = ResidualKernel()
    private val state = MemoryTrainingState()

    private fun TestScope.worker(samples: PagingSamples) = MlTrainingWorker(
        samples = samples,
        regimeEvents = NoRegimeEvents(),
        store = { store },
        kernel = { kernel },
        state = state,
        isPluginEnabled = { true },
        onRegistryChanged = {},
        commitRegistry = { outcome, readSha256 -> RegistryFiles.commit(store, outcome, readSha256) },
        scope = backgroundScope,
        now = { T0 + testScheduler.currentTime },
        newMasterSeed = { 20_261_122L },
        log = {},
        logError = {},
        pollEveryMs = 1_000L,
        host = MlTrainingHost.OPENAPS_SMB,
    )

    private fun ran(check: MlTrainingCheck): TrainingOutcome = assertIs<MlTrainingCheck.Ran>(check).outcome

    @Test
    fun the_smb_host_takes_residual_models_with_baseline_version_1() {
        assertEquals(HostModelKind.HOST_OPENAPS_SMB, MlTrainingHost.OPENAPS_SMB.hostId)
        assertEquals(HeadMode.RESIDUAL, MlTrainingHost.OPENAPS_SMB.headMode)
        // Same value as SmbMlTick.HOST_BASELINE_VERSION in :plugins:aps (not visible from here).
        assertEquals(1, TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION)
        assertEquals(TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION, MlTrainingHost.OPENAPS_SMB.baselineFormulaVersion)
        assertEquals(TrainRunConstants.AIMI_VALUE_BASELINE_VERSION, MlTrainingHost.AIMI.baselineFormulaVersion)
    }

    @Test
    fun the_stored_row_maps_every_feature_to_its_own_column() {
        val sample = ResidualFixtures.smbSample(T0)
        val tick = sample.toSmbTickValues()
        assertEquals(sample.bgMgdl, tick.bgMgdl)
        assertEquals(sample.tdd7dPerHour, tick.tdd7dPerHour)
        assertEquals(sample.tdd24hPerHour, tick.tdd24hPerHour)
        assertEquals(sample.lastCarbAgeMin, tick.lastCarbAgeMin)
        assertEquals(false, tick.isWeekend)
        assertEquals(sample.insulinEndHours, tick.insulinEndHours)
        val corpusSample = MlSampleRow(7L, sample.copy(predictedActiveU = 0.04)).toResidualCorpusSample(regimeId = 3)
        assertEquals(0.04, corpusSample.appliedAdjustmentU)
        assertEquals(3, corpusSample.regimeId)
        assertEquals(1, corpusSample.baselineFormulaVersion)
    }

    @Test
    fun the_paged_residual_corpus_is_the_corpus_built_at_once_and_gives_the_label_median_and_mean() = runTest {
        // Labels in mg/dL 0, 5, 10, 15 ... divided by ISF 50: 0.0, 0.1, 0.2, 0.3 U ...
        val rows = ResidualFixtures.rows(9, endMs = T0) { (it % 4) * 5.0 }
        val samples = PagingSamples(rows)
        val paged = readResidualCorpus(samples, NoRegimeEvents(), HOST, T0 - DAY, T0, pageRows = 2)
        val regimes = hostRegimeIds(samples.loadRegimeRows(T0 - DAY, T0), emptyList(), HOST)
        val whole = ResidualCorpusBuilder.build(rows.map { it.toResidualCorpusSample(assertNotNull(regimes.regimeOf(it.rowId))) }).encode(HOST)
        assertContentEquals(whole, paged.bytes)
        assertEquals(9, paged.labelledRows)
        val reference = assertNotNull(paged.residualReference)
        // Labels: 0.0 0.1 0.2 0.3 0.0 0.1 0.2 0.3 0.0 -> sorted median 0.1, mean 1.2 / 9.
        assertEquals(0.1, reference.medianLabelU, 1e-9)
        assertEquals(1.2 / 9.0, reference.meanLabelU, 1e-9)
    }

    @Test
    fun success_adds_a_residual_shadow_challenger_with_its_reference_to_the_smb_registry_only() = runTest {
        val rows = ResidualFixtures.rows(ENOUGH_ROWS, endMs = T0 - HOUR)
        val outcome = ran(worker(PagingSamples(rows)).runIfDue())

        assertEquals(TrainingOutcomeKind.MODEL_ADDED, outcome.kind, outcome.detail)
        val registry = assertNotNull(RegistryFiles.load(store, HOST))
        val challenger = assertNotNull(registry.challenger)
        assertEquals(ModelState.SHADOW, challenger.state)
        assertEquals(HeadMode.RESIDUAL, challenger.headMode)
        val reference = assertNotNull(challenger.trainingReference)
        assertEquals(0.1, reference.medianLabelU, 1e-9)
        assertEquals(0.1, reference.meanLabelU, 1e-9)
        assertNotNull(store.files[assertNotNull(ModelPaths.modelFile(HOST, challenger.modelId))])
        // Nothing is written for the AIMI host.
        assertTrue(store.files.keys.none { it.startsWith("${HostModelKind.HOST_AIMI}/") })
        // The run configuration says baseline version 1 (u16 at offset 4).
        val config = assertNotNull(kernel.lastConfig)
        assertEquals(1, (config[4].toInt() and 0xFF) or ((config[5].toInt() and 0xFF) shl 8))
        // A new model has no shadow evidence yet, so it cannot be READY.
        val promote = RegistryMachine.promoteToReady(registry, challenger.modelId, T0 + 30 * DAY)
        assertEquals(RefusalReason.PROMOTION_BLOCKED, assertIs<RegistryOutcome.Refused>(promote).reason)
    }

    @Test
    fun a_model_with_the_value_head_is_not_accepted_for_the_smb_host() = runTest {
        kernel.headMode = HeadMode.VALUE
        val rows = ResidualFixtures.rows(ENOUGH_ROWS, endMs = T0 - HOUR)
        val outcome = ran(worker(PagingSamples(rows)).runIfDue())

        assertEquals(TrainingOutcomeKind.MODEL_NOT_ACCEPTED, outcome.kind)
        assertNull(RegistryFiles.load(store, HOST)?.challenger)
    }

    @Test
    fun too_few_rows_do_not_start_a_run() = runTest {
        val outcome = ran(worker(PagingSamples(ResidualFixtures.rows(50, endMs = T0 - HOUR))).runIfDue())

        assertEquals(TrainingOutcomeKind.NOT_ENOUGH_DATA, outcome.kind)
        assertEquals(50, outcome.corpusRows)
        assertNull(kernel.lastCorpus)
    }
}
