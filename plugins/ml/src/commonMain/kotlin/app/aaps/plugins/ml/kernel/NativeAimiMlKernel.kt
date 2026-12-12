// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.Sha256

/**
 * [AimiMlKernel] on top of the raw C functions of one platform ([AimiMlNative]). All the rules of
 * the binding live here, once for Android and iOS:
 *
 * - code 0 is OK, any other code is a [KernelFailure] (an unknown code too);
 * - a predicted value is given only when the code is 0 AND the value is finite;
 * - the error text is read right after the failed call, on the same thread (the kernel keeps it per
 *   thread);
 * - collect is done in two calls: a size query, then a copy into arrays of the exact size. The
 *   copy counts only when the code comes with a journal and the journal was really written;
 *   else the result is [KernelResult.Failed], never [KernelResult.Ok] with an empty journal.
 *
 * The native object is only called by the thread that calls this class. The kernel itself is
 * thread safe (no shared state, except the single training slot that it guards itself).
 */
internal class NativeAimiMlKernel(private val native: AimiMlNative) : AimiMlKernel {

    override val isAvailable: Boolean = true

    override fun predictValue(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> =
        predict(modelBytes, hostId, features, native::predictValue)

    override fun predictResidual(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> =
        predict(modelBytes, hostId, features, native::predictResidual)

    private fun predict(
        modelBytes: ByteArray,
        hostId: String,
        features: FloatArray,
        call: (ByteArray, ByteArray, FloatArray, FloatArray) -> Int,
    ): KernelResult<Float> {
        val host = hostBytes(hostId) ?: return KernelResult.Failed(KernelFailure.INVALID_ARGUMENT, "host id is not 1 to 16 ASCII characters")
        val out = floatArrayOf(Float.NaN)
        val code = call(modelBytes, host, features, out)
        if (code != KernelAbi.OK) return failed(code)
        val value = out[0]
        // The C side already refuses a non-finite output. This is the second lock: no NaN ever
        // leaves this binding as a value.
        if (!value.isFinite()) return KernelResult.Failed(KernelFailure.NUMERIC_FAILURE, "kernel returned a non-finite value")
        return KernelResult.Ok(value)
    }

    override fun readModelInfo(modelBytes: ByteArray, hostId: String): KernelResult<ModelInfo> {
        val mode = HostModelKind.headModeOf(hostId)
            ?: return KernelResult.Failed(KernelFailure.INVALID_ARGUMENT, "host $hostId has no model kind")
        val fields = ModelFileHeader.read(modelBytes)
            ?: return KernelResult.Failed(KernelFailure.INVALID_ARGUMENT, "model file fields not found")
        val schemaId = ModelFileHeader.schemaIdOf(fields.featureCount)
            ?: return KernelResult.Failed(KernelFailure.INVALID_ARGUMENT, "unknown feature count ${fields.featureCount}")
        if (schemaId != HostModelKind.schemaIdOf(hostId)) {
            return KernelResult.Failed(KernelFailure.INVALID_ARGUMENT, "schema $schemaId is not the schema of host $hostId")
        }
        val headMode = ModelFileHeader.headModeOf(fields.headModeCode)
        if (headMode != mode) return KernelResult.Failed(KernelFailure.INVALID_ARGUMENT, "head mode is not the mode of host $hostId")
        // The kernel validates the whole file (CRC, every section, host, head mode, block fields).
        // Zero inputs are finite, so only the file can make this call fail. The output is not used.
        val zeros = FloatArray(fields.featureCount)
        val check = when (mode) {
            HeadMode.VALUE -> predictValue(modelBytes, hostId, zeros)
            HeadMode.RESIDUAL -> predictResidual(modelBytes, hostId, zeros)
        }
        if (check is KernelResult.Failed) return check
        return KernelResult.Ok(
            ModelInfo(
                hostId = fields.hostId,
                headMode = mode,
                schemaId = schemaId,
                featureCount = fields.featureCount,
                modelVersion = fields.teacherModelVersion,
                formatVersion = fields.formatVersion,
                trainingRunId = fields.trainingJournalId.toHex(),
                datasetFingerprint = Sha256.PREFIX + fields.datasetFingerprint.toHex(),
                artifactSha256 = Sha256.fingerprint(modelBytes),
                artifactSizeBytes = modelBytes.size.toLong(),
                blockMask = fields.blockMask,
                stepsMissingPermille = fields.stepsMissingPermille,
            )
        )
    }

    override fun trainStart(corpus: ByteArray, config: ByteArray): KernelResult<TrainRunId> {
        val id = ByteArray(KernelAbi.RUN_ID_LEN)
        val code = native.trainStart(corpus, config, id)
        return if (code == KernelAbi.OK) KernelResult.Ok(TrainRunId(id)) else failed(code)
    }

    override fun trainStatus(runId: TrainRunId): KernelResult<TrainStatus> {
        val s = ByteArray(KernelAbi.STATUS_LEN)
        val code = native.trainStatus(runId.bytes(), s)
        if (code != KernelAbi.OK) return failed(code)
        return KernelResult.Ok(
            TrainStatus(
                running = s[0].toInt() == STATE_RUNNING,
                step = s[1].toInt() and 0xFF,
                outcomeCode = s[2].toInt() and 0xFF,
                epochsDone = u32(s, 4),
                bestEpoch = u32(s, 8),
                maxEpochs = u32(s, 12),
            )
        )
    }

    override fun trainCollect(runId: TrainRunId): KernelResult<TrainRunOutput> {
        val id = runId.bytes()
        // 1. Size query: both capacities 0. The run is kept.
        val sizes = intArrayOf(0, 0)
        val query = native.trainCollect(id, null, null, sizes)
        if (query != KernelAbi.OK) return failed(query)
        val modelSize = sizes[0]
        val journalSize = sizes[1]
        if (modelSize < 0 || journalSize < 0) return KernelResult.Failed(KernelFailure.INTERNAL, "negative collect size")
        // The journal is JSON and never empty. With an empty one, a copy could not be told apart
        // from "nothing written", so the run is not taken.
        if (journalSize == 0) return KernelResult.Failed(KernelFailure.INTERNAL, "kernel reported an empty journal")
        // 2. Copy into arrays of the exact size.
        val model = ByteArray(modelSize)
        val journal = ByteArray(journalSize)
        val lengths = intArrayOf(modelSize, journalSize)
        val code = native.trainCollect(id, model, journal, lengths)
        // The copy happened only when all of these hold. On every path where nothing is copied the
        // C side sets both lengths to 0, and a glue failure does the same; a JSON journal never
        // starts with a zero byte, so an untouched buffer is caught too.
        val copied = code in JOURNAL_CODES && lengths[0] == modelSize && lengths[1] == journalSize && journal[0] != ZERO
        if (!copied) {
            if (code == KernelAbi.OK) return KernelResult.Failed(KernelFailure.INTERNAL, "kernel said OK but copied no journal")
            return failed(code)
        }
        val message = if (code == KernelAbi.OK) "" else native.lastError()
        val failure = if (code == KernelAbi.OK) null else KernelFailure.ofCode(code)
        // A model is given only for OK, and only when it has the size the kernel said.
        val modelBytes = if (failure == null && modelSize > 0) model else null
        if (failure == null && modelBytes == null) {
            return KernelResult.Ok(TrainRunOutput(null, journal, KernelFailure.INTERNAL, "run ended OK without a model"))
        }
        return KernelResult.Ok(TrainRunOutput(modelBytes, journal, failure, message))
    }

    override fun trainCancel(runId: TrainRunId): KernelResult<Unit> {
        val code = native.trainCancel(runId.bytes())
        return if (code == KernelAbi.OK) KernelResult.Ok(Unit) else failed(code)
    }

    private fun failed(code: Int): KernelResult.Failed {
        val failure = KernelFailure.ofCode(code)
        val text = native.lastError()
        val message = if (failure == KernelFailure.UNKNOWN_CODE) "unknown kernel code $code: $text" else text
        return KernelResult.Failed(failure, message)
    }

    companion object {

        private const val STATE_RUNNING = 1

        private const val ZERO: Byte = 0

        /**
         * The codes of `aimi_ml_train_collect` that come with a journal (the outcome codes). Any other
         * code means that nothing was copied.
         */
        private val JOURNAL_CODES = setOf(
            KernelAbi.OK,
            KernelFailure.INVALID_ARGUMENT.code,
            KernelFailure.INSUFFICIENT_DATA.code,
            KernelFailure.NUMERIC_FAILURE.code,
            KernelFailure.BUDGET_EXCEEDED.code,
            KernelFailure.INTERNAL.code,
            KernelFailure.MODEL_REFUSED.code,
        )

        /** The ASCII bytes of a host id, or null when it is empty, too long or not printable ASCII. */
        fun hostBytes(hostId: String): ByteArray? {
            if (hostId.isEmpty() || hostId.length > KernelAbi.HOST_ID_MAX_LEN) return null
            if (hostId.any { it.code !in 0x21..0x7E }) return null
            return ByteArray(hostId.length) { hostId[it].code.toByte() }
        }

        private fun u32(b: ByteArray, o: Int): Long =
            (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
                ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)
    }
}
