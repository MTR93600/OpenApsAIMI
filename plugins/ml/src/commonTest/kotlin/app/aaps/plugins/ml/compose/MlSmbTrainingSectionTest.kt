// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.NewChallenger
import app.aaps.plugins.aimilearning.registry.RegistryMachine
import app.aaps.plugins.aimilearning.registry.RegistryOutcome
import app.aaps.plugins.aimilearning.registry.ResidualTrainingReference
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import app.aaps.plugins.aimilearning.training.TrainingOutcome
import app.aaps.plugins.aimilearning.training.TrainingOutcomeKind
import app.aaps.plugins.aimilearning.training.TrainingOutcomeText
import app.aaps.plugins.aimilearning.training.TrainingRules
import app.aaps.plugins.ml.residual.MlSmbTrainingStatus
import app.aaps.plugins.ml.serving.RegistryStatus
import app.aaps.plugins.ml.training.MlTrainingRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** The training part of the OpenAPS SMB host card. Synthetic values only. */
class MlSmbTrainingSectionTest {

    private val t0 = 1_800_000_000_000L
    private val day = 24L * 60L * 60L * 1000L

    private fun residualRegistry(shadowStart: Long): ModelRegistry {
        val bytes = "synthetic-residual".encodeToByteArray()
        val challenger = NewChallenger(
            modelId = "s1",
            schemaId = SmbFeatureSchemaV1.SCHEMA_ID,
            headMode = HeadMode.RESIDUAL,
            modelVersion = 1,
            formatVersion = 1,
            trainingRunId = "run-s1",
            datasetFingerprint = Sha256.fingerprint("corpus-s1".encodeToByteArray()),
            artifactSha256 = Sha256.fingerprint(bytes),
            artifactSizeBytes = bytes.size.toLong(),
            blockMask = 0,
            stepsMissingPermille = 0,
            trainingReference = ResidualTrainingReference(0.0, 0.0),
        )
        val empty = assertNotNull(ModelRegistry.empty(HostModelKind.HOST_OPENAPS_SMB))
        return assertIs<RegistryOutcome.Applied>(RegistryMachine.addChallenger(empty, challenger, shadowStart)).registry
    }

    private fun status(registry: RegistryStatus, record: MlTrainingRecord, pluginOn: Boolean = true, kernel: Boolean = true) =
        MlSmbTrainingStatus(kernelAvailable = kernel, pluginOn = pluginOn, registry = registry, record = record)

    @Test
    fun a_young_residual_challenger_holds_the_next_training() {
        val registry = residualRegistry(t0)
        val record = MlTrainingRecord(lastStartMs = t0, outcomeText = "")
        val section = status(RegistryStatus.Known(registry, activeBound = false, activeServed = false), record).toTrainingSection(t0 + 2 * day)
        assertEquals(MlTrainingNext.HeldUntil(t0 + TrainingRules.MAX_SHADOW_HOLD_MS), section.next)
    }

    @Test
    fun an_empty_smb_registry_and_an_old_run_can_start_now() {
        val empty = assertNotNull(ModelRegistry.empty(HostModelKind.HOST_OPENAPS_SMB))
        val section = status(RegistryStatus.Known(empty, activeBound = false, activeServed = false), MlTrainingRecord(0L, "")).toTrainingSection(t0)
        assertEquals(MlLastTraining.Never, section.lastRun)
        assertEquals(MlTrainingNext.CanStartNow, section.next)
    }

    @Test
    fun not_enough_smb_rows_shows_rows_used_and_needed() {
        val text = TrainingOutcomeText.encode(TrainingOutcome(atMs = t0, kind = TrainingOutcomeKind.NOT_ENOUGH_DATA, corpusRows = 120))
        val section = status(RegistryStatus.NotReadable, MlTrainingRecord(t0, text)).toTrainingSection(t0 + 2 * day)
        val done = assertIs<MlLastTraining.Done>(section.lastRun)
        assertEquals(120, done.samples)
        assertEquals(TrainRunConstants.MIN_LABELLED_ROWS, done.samplesNeeded)
        assertEquals(MlTrainingNext.ListNotReadable, section.next)
    }

    @Test
    fun the_plugin_off_or_no_kernel_stops_the_smb_training() {
        val record = MlTrainingRecord(0L, "")
        assertEquals(MlTrainingNext.PluginOff, status(RegistryStatus.NotReadable, record, pluginOn = false).toTrainingSection(t0).next)
        assertEquals(MlTrainingNext.NoEngine, status(RegistryStatus.NotReadable, record, kernel = false).toTrainingSection(t0).next)
    }
}
