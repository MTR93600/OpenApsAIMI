// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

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
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelFileStore
import app.aaps.plugins.aimilearning.registry.Sha256
import app.aaps.plugins.aimilearning.registry.StoreRead
import app.aaps.plugins.aimilearning.regime.RegimeEvent
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import app.aaps.plugins.aimilearning.training.TrainingOutcome
import app.aaps.plugins.ml.MlHistorySource
import app.aaps.plugins.ml.MlRegimeEventSource
import app.aaps.plugins.ml.kernel.AimiMlKernel
import app.aaps.plugins.ml.kernel.KernelAbi
import app.aaps.plugins.ml.kernel.KernelFailure
import app.aaps.plugins.ml.kernel.KernelResult
import app.aaps.plugins.ml.kernel.ModelInfo
import app.aaps.plugins.ml.kernel.TrainRunId
import app.aaps.plugins.ml.kernel.TrainRunOutput
import app.aaps.plugins.ml.kernel.TrainStatus
import app.aaps.plugins.ml.training.MlTrainingState
import app.aaps.plugins.ml.value.ActiveModelBinding
import app.aaps.plugins.ml.value.BoundModel

/** Fakes for the tests of the OpenAPS SMB (RESIDUAL) training and shadow evaluation. Synthetic only. */
internal object ResidualFixtures {

    const val MINUTE = 60_000L
    const val HOUR = 60L * MINUTE
    const val DAY = 24L * HOUR
    const val T0 = 1_800_000_000_000L
    const val HOST = HostModelKind.HOST_OPENAPS_SMB

    /**
     * A synthetic OpenAPS SMB sample that passes every RESIDUAL corpus filter. The label is
     * `(outcome - prediction) / ISF` = `(150 + [labelMgdl] - 150) / 50`.
     */
    fun smbSample(timestamp: Long, labelMgdl: Double = 5.0, host: String = HOST) = MlSample(
        timestamp = timestamp,
        utcOffset = 0L,
        hostId = host,
        provenance = MlSample.Provenance.NATIVE,
        phase = MlSample.Phase.BASELINE,
        decisionOrigin = MlSample.DecisionOrigin.BASELINE,
        createdAtMs = timestamp,
        resolvedAtMs = timestamp,
        bgMgdl = 150.0,
        deltaMgdl5m = 2.0,
        shortAvgDeltaMgdl5m = 1.5,
        longAvgDeltaMgdl5m = 1.0,
        iobU = 1.5,
        cobG = 0.0,
        targetBgMgdl = 100.0,
        sensUsedMgdlPerU = 50.0,
        sensitivityRatio = 1.0,
        tdd7dPerHour = 1.6,
        tdd2dPerHour = 1.7,
        tddDailyPerHour = 1.8,
        tdd24hPerHour = 1.9,
        hourOfDay = 13,
        isWeekend = 0,
        lastCarbAgeMin = 200,
        profileIsfMgdlPerU = 50.0,
        profileIcGPerU = 10.0,
        profileBasalUPerH = 0.8,
        insulinEndHours = 6.0,
        predBg30Mgdl = 150.0,
        baselineSmbU = 0.3,
        baselineFormulaVersion = 1,
        labelKind = MlSample.LabelKind.PRE_CAP,
        outcomeBg30Mgdl = 150.0 + labelMgdl,
        headMode = MlHeadMode.RESIDUAL,
    )

    fun rows(count: Int, endMs: Long, labelMgdl: (Int) -> Double = { 5.0 }): List<MlSampleRow> =
        List(count) { i -> MlSampleRow(rowId = i + 1L, sample = smbSample(endMs - (count - i) * 5 * MINUTE, labelMgdl(i))) }
}

internal class MemoryFileStore : ModelFileStore {

    val files = mutableMapOf<String, ByteArray>()

    override fun read(path: String): StoreRead<ByteArray> = files[path]?.let { StoreRead.Found(it.copyOf()) } ?: StoreRead.Missing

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

/** Pages like the database: (timestamp, row id) order, keyset after `after`. */
internal class PagingSamples(var rows: List<MlSampleRow> = emptyList()) : MlSampleStore {

    private fun inWindow(fromMs: Long, toMs: Long): List<MlSampleRow> =
        rows.filter { it.sample.timestamp in fromMs..toMs }.sortedWith(compareBy<MlSampleRow>({ it.sample.timestamp }, { it.rowId }))

    override suspend fun loadRegimeRows(fromMs: Long, toMs: Long): List<MlSampleRegimeRow> =
        inWindow(fromMs, toMs).map {
            MlSampleRegimeRow(it.rowId, it.sample.timestamp, it.sample.hostId, it.sample.baselineFormulaVersion, it.sample.provenance)
        }

    override suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow> =
        inWindow(fromMs, toMs).filter { row ->
            row.sample.hostId == hostId && (after == null || row.sample.timestamp > after.sample.timestamp ||
                (row.sample.timestamp == after.sample.timestamp && row.rowId > after.rowId))
        }.take(limit)

    override suspend fun insertSamples(samples: List<MlSample>): Int = throw UnsupportedOperationException("not used here")
    override suspend fun insertPendingSamples(samples: List<MlSample>): List<Long?> = throw UnsupportedOperationException("not used here")
    override suspend fun completeSamples(completions: List<MlSampleCompletion>): Int = throw UnsupportedOperationException("not used here")
    override suspend fun loadPendingSamples(after: MlSampleRow?, limit: Int): List<MlSampleRow> = throw UnsupportedOperationException("not used here")
    override suspend fun oldestPendingMs(hostId: String): Long? = throw UnsupportedOperationException("not used here")
    override suspend fun countSamples(hostId: String): Int = throw UnsupportedOperationException("not used here")
    override suspend fun hostStats(hostId: String, recentSinceMs: Long): MlHostSampleStats = throw UnsupportedOperationException("not used here")
}

/** The private record of the model turned on here, in memory. */
internal class MemoryBinding(var record: BoundModel? = null) : ActiveModelBinding {

    override fun read(): BoundModel? = record

    override fun write(model: BoundModel?) {
        record = model
    }
}

internal class NoRegimeEvents : MlRegimeEventSource {

    override suspend fun load(fromMs: Long, toMs: Long): List<RegimeEvent> = emptyList()
}

internal class MemoryTrainingState : MlTrainingState {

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

internal class GlucoseHistory(var glucose: List<GlucoseEntry> = emptyList()) : MlHistorySource {

    override suspend fun load(window: HistoryWindow): TreatmentHistory =
        TreatmentHistory(glucose = glucose.filter { it.timestamp >= window.recentFromMs && it.timestamp <= window.toMs })
}

/**
 * A kernel that "trains" synthetic bytes in one status read and reads them back as a RESIDUAL model
 * of the host it is asked for ([headMode] can be changed to test a refusal). [residual] is the raw
 * output of every prediction.
 */
internal class ResidualKernel(private val available: Boolean = true) : AimiMlKernel {

    override val isAvailable: Boolean get() = available
    var headMode = HeadMode.RESIDUAL
    var residual: (FloatArray) -> KernelResult<Float> = { KernelResult.Ok(0.0f) }
    var predictions = 0
    var lastConfig: ByteArray? = null
    var lastCorpus: ByteArray? = null
    private var modelVersion = 0L
    val runId = TrainRunId(ByteArray(KernelAbi.RUN_ID_LEN) { (it * 29 + 3).toByte() })
    val model = "synthetic-residual-model".encodeToByteArray()

    override fun trainStart(corpus: ByteArray, config: ByteArray): KernelResult<TrainRunId> {
        lastCorpus = corpus
        lastConfig = config
        // teacher_model_version, u64 at offset 24.
        modelVersion = (0 until 8).fold(0L) { acc, i -> acc or ((config[24 + i].toLong() and 0xFF) shl (8 * i)) }
        return KernelResult.Ok(runId)
    }

    override fun trainStatus(runId: TrainRunId): KernelResult<TrainStatus> =
        KernelResult.Ok(TrainStatus(running = false, step = 10, outcomeCode = 1, epochsDone = 5, bestEpoch = 4, maxEpochs = 300))

    override fun trainCollect(runId: TrainRunId): KernelResult<TrainRunOutput> =
        KernelResult.Ok(TrainRunOutput(model, "{\"synthetic\":true}".encodeToByteArray(), null, ""))

    override fun trainCancel(runId: TrainRunId): KernelResult<Unit> = KernelResult.Ok(Unit)

    override fun readModelInfo(modelBytes: ByteArray, hostId: String): KernelResult<ModelInfo> = KernelResult.Ok(
        ModelInfo(
            hostId = hostId,
            headMode = headMode,
            schemaId = SmbFeatureSchemaV1.SCHEMA_ID,
            featureCount = SmbFeatureSchemaV1.FEATURE_COUNT,
            modelVersion = if (modelVersion == 0L) 1L else modelVersion,
            formatVersion = 1,
            trainingRunId = runId.hex(),
            datasetFingerprint = Sha256.fingerprint(lastCorpus ?: ByteArray(0)),
            artifactSha256 = Sha256.fingerprint(modelBytes),
            artifactSizeBytes = modelBytes.size.toLong(),
            blockMask = 0,
            stepsMissingPermille = 0,
        )
    )

    override fun predictResidual(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> {
        predictions++
        return residual(features)
    }

    override fun predictValue(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> =
        KernelResult.Failed(KernelFailure.NOT_IMPLEMENTED, "not used here")
}
