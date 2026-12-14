package app.aaps.plugins.aps.openAPSAIMI.smb

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Spec 7 D7-19: the `neuralnetwork5` step with and without the direct trial. Synthetic values only. */
class SmbMlRefineStepTest {

    @Test
    fun `without a trial the refined value is the dose and the reference`() {
        val seen = mutableListOf<Float>()
        val step = SmbInstructionExecutor.mlRefineStep(0.5f, null) { seen += it; it * 1.2f }
        assertEquals(listOf(0.5f), seen)
        assertEquals(0.6f, step.doseU, 1e-6f)
        assertEquals(0.6f, step.referenceU, 1e-6f)
    }

    @Test
    fun `with a trial the dose stays the trial value and the reference is TFLite refined`() {
        val seen = mutableListOf<Float>()
        // trial value 0.9 (TFLite 0.4 + r), TFLite 0.4 refined to 0.48.
        val step = SmbInstructionExecutor.mlRefineStep(0.9f, 0.4f) { seen += it; it * 1.2f }
        assertEquals(listOf(0.4f), seen)
        assertEquals(0.9f, step.doseU, 1e-6f)
        assertEquals(0.48f, step.referenceU, 1e-6f)
    }

    @Test
    fun `a refinement that is not a number gives the input as reference`() {
        val trial = SmbInstructionExecutor.mlRefineStep(0.9f, 0.4f) { Float.NaN }
        assertEquals(0.9f, trial.doseU, 1e-6f)
        assertEquals(0.4f, trial.referenceU, 1e-6f)
        val usual = SmbInstructionExecutor.mlRefineStep(0.5f, null) { Float.NaN }
        assertEquals(0.5f, usual.referenceU, 1e-6f)
        assertEquals(true, usual.doseU.isNaN()) // unchanged: the old code also took the refined value as it was
    }
}
