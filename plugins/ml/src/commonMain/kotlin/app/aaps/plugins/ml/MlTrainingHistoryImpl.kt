package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHistory
import app.aaps.core.interfaces.aps.ml.MlModelRecord
import app.aaps.core.interfaces.aps.ml.MlTrainingHistory
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.RegistryFiles
import app.aaps.plugins.ml.serving.MlModelFolder
import app.aaps.plugins.ml.serving.platformModelFileStore
import app.aaps.plugins.ml.training.TrainingRunJournal
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.withContext

/** Reads the run journal and the model registries of both hosts for the AIMI report. */
@ContributesBinding(AppScope::class)
@Inject
class MlTrainingHistoryImpl(private val modelFolder: MlModelFolder) : MlTrainingHistory {

    override suspend fun read(): MlHistory = withContext(aapsIoDispatcher) {
        runCatching { readFrom(platformModelFileStore(modelFolder.location())) }.getOrDefault(MlHistory.EMPTY)
    }

    internal fun readFrom(store: ModelFileStore): MlHistory {
        val hosts = listOf(HostModelKind.HOST_AIMI, HostModelKind.HOST_OPENAPS_SMB)
        val runs = hosts.flatMap { TrainingRunJournal.read(store, it) }.sortedBy { it.atMs }
        val models = hosts.flatMap { host ->
            RegistryFiles.load(store, host)?.models.orEmpty().map { m ->
                MlModelRecord(
                    hostId = host,
                    modelId = m.modelId,
                    state = m.state.name,
                    decisionCode = m.decisionCode.name,
                    createdAtMs = m.createdAtMs,
                    readyAtMs = m.readyAtMs,
                    activatedAtMs = m.activatedAtMs,
                    retiredAtMs = m.retiredAtMs
                )
            }
        }
        return MlHistory(runs = runs, models = models, runsKnownFromMs = runs.firstOrNull()?.atMs)
    }
}
