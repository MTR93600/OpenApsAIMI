// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

/**
 * The kernel when there is no native library: on the desktop, in a build made without Rust, or when
 * the library did not load. Every call fails with [failure]. It never gives a number, so the host
 * keeps its own baseline (for AIMI, the UAM model value).
 */
internal class UnavailableAimiMlKernel(
    private val reason: String,
    private val failure: KernelFailure = KernelFailure.LIBRARY_NOT_AVAILABLE,
) : AimiMlKernel {

    override val isAvailable: Boolean = false

    private fun no(): KernelResult.Failed = KernelResult.Failed(failure, reason)

    override fun predictValue(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> = no()
    override fun predictResidual(modelBytes: ByteArray, hostId: String, features: FloatArray): KernelResult<Float> = no()
    override fun readModelInfo(modelBytes: ByteArray, hostId: String): KernelResult<ModelInfo> = no()
    override fun trainStart(corpus: ByteArray, config: ByteArray): KernelResult<TrainRunId> = no()
    override fun trainStatus(runId: TrainRunId): KernelResult<TrainStatus> = no()
    override fun trainCollect(runId: TrainRunId): KernelResult<TrainRunOutput> = no()
    override fun trainCancel(runId: TrainRunId): KernelResult<Unit> = no()
}
